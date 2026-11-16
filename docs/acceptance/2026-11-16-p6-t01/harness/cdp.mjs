/**
 * P6-T01 验收用的最小 CDP 驱动（用完即弃，不进仓库）。
 * 只用 Node 22 内置 WebSocket + fetch，不装 puppeteer。
 */
import { spawn } from 'node:child_process'
import { mkdir, writeFile, rm } from 'node:fs/promises'
import path from 'node:path'

const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const PORT = Number(process.env.CDP_PORT || 9333)
const PROFILE = path.join(process.env.TEMP || '/tmp', 'lm-cdp-profile')

export async function launch({ width = 1280, height = 800 } = {}) {
  await rm(PROFILE, { recursive: true, force: true }).catch(() => {})
  const child = spawn(
    CHROME,
    [
      '--headless=new',
      '--disable-gpu',
      '--no-sandbox',
      '--no-first-run',
      '--no-default-browser-check',
      '--hide-scrollbars=false',
      '--force-device-scale-factor=1',
      '--window-size=' + width + ',' + height,
      '--user-data-dir=' + PROFILE,
      '--remote-debugging-port=' + PORT,
      'about:blank',
    ],
    { stdio: 'ignore', detached: false },
  )

  let info = null
  for (let i = 0; i < 100; i++) {
    try {
      const r = await fetch(`http://127.0.0.1:${PORT}/json/version`)
      if (r.ok) {
        info = await r.json()
        break
      }
    } catch {}
    await sleep(150)
  }
  if (!info) throw new Error('chrome 未在 15s 内起来')

  const targets = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json()
  const page = targets.find((t) => t.type === 'page')
  if (!page) throw new Error('没有 page target')

  const ws = new WebSocket(page.webSocketDebuggerUrl)
  await new Promise((res, rej) => {
    ws.onopen = res
    ws.onerror = rej
  })

  let id = 0
  const pending = new Map()
  const listeners = new Map()
  ws.onmessage = (ev) => {
    const msg = JSON.parse(ev.data)
    if (msg.id && pending.has(msg.id)) {
      const { res, rej } = pending.get(msg.id)
      pending.delete(msg.id)
      if (msg.error) rej(new Error(msg.method + ' ' + JSON.stringify(msg.error)))
      else res(msg.result)
    } else if (msg.method) {
      const arr = listeners.get(msg.method) || []
      for (const fn of arr.slice()) fn(msg.params)
    }
  }

  const send = (method, params = {}, sessionId) =>
    new Promise((res, rej) => {
      const mid = ++id
      pending.set(mid, { res, rej })
      ws.send(JSON.stringify({ id: mid, method, params, ...(sessionId ? { sessionId } : {}) }))
    })

  const once = (method, timeout = 15000) =>
    new Promise((res, rej) => {
      const t = setTimeout(() => rej(new Error('等待事件超时: ' + method)), timeout)
      const fn = (p) => {
        clearTimeout(t)
        const arr = listeners.get(method) || []
        listeners.set(method, arr.filter((x) => x !== fn))
        res(p)
      }
      const arr = listeners.get(method) || []
      arr.push(fn)
      listeners.set(method, arr)
    })

  const api = {
    send,
    once,
    chromeVersion: info['Browser'],
    async enable() {
      await send('Page.enable')
      await send('Runtime.enable')
      await send('Network.enable')
      await send('DOM.enable')
      await send('Emulation.setDeviceMetricsOverride', {
        width,
        height,
        deviceScaleFactor: 1,
        mobile: false,
      })
    },
    async navigate(url, { wait = 800 } = {}) {
      const loaded = once('Page.loadEventFired').catch(() => {})
      await send('Page.navigate', { url })
      await loaded
      await sleep(wait)
    },
    async eval(expression, opts = {}) {
      const r = await send('Runtime.evaluate', {
        expression,
        awaitPromise: true,
        returnByValue: true,
        ...opts,
      })
      if (r.exceptionDetails) {
        throw new Error('eval 异常: ' + JSON.stringify(r.exceptionDetails.exception?.description || r.exceptionDetails))
      }
      return r.result.value
    },
    async waitFor(expression, { timeout = 15000, interval = 120, label = expression } = {}) {
      const t0 = Date.now()
      for (;;) {
        let v = false
        try {
          v = await api.eval(expression)
        } catch {}
        if (v) return v
        if (Date.now() - t0 > timeout) throw new Error('等待超时: ' + label)
        await sleep(interval)
      }
    },
    async rect(selector) {
      const r = await api.eval(`(() => {
        const el = document.querySelector(${JSON.stringify(selector)});
        if (!el) return null;
        const b = el.getBoundingClientRect();
        return { x: b.x, y: b.y, w: b.width, h: b.height, cx: b.x + b.width/2, cy: b.y + b.height/2 };
      })()`)
      if (!r) throw new Error('找不到元素: ' + selector)
      return r
    },
    async click(selector, { button = 'left', offset = { x: 0, y: 0 } } = {}) {
      const r = typeof selector === 'string' ? await api.rect(selector) : selector
      const x = r.cx + offset.x
      const y = r.cy + offset.y
      await api.clickAt(x, y, button)
      return { x, y }
    },
    async clickAt(x, y, button = 'left', clickCount = 1) {
      const common = { x, y, button, clickCount, buttons: button === 'left' ? 1 : 2 }
      await send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none' })
      await send('Input.dispatchMouseEvent', { type: 'mousePressed', ...common })
      await send('Input.dispatchMouseEvent', { type: 'mouseReleased', ...common })
      await sleep(60)
    },
    async focus(selector) {
      await api.eval(`document.querySelector(${JSON.stringify(selector)})?.focus()`)
    },
    async type(text) {
      await send('Input.insertText', { text })
      await sleep(80)
    },
    async clearAndType(selector, text) {
      const r = await api.eval(`(() => {
        const el = document.querySelector(${JSON.stringify(selector)});
        if (!el) return false;
        el.focus();
        const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
        Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, '');
        el.dispatchEvent(new Event('input', { bubbles: true }));
        return true;
      })()`)
      if (!r) throw new Error('找不到元素: ' + selector)
      await api.type(text)
    },
    async key(key, { code, keyCode, modifiers = 0 } = {}) {
      const map = {
        Escape: { code: 'Escape', keyCode: 27, text: undefined },
        Enter: { code: 'Enter', keyCode: 13, text: '\r' },
        ArrowLeft: { code: 'ArrowLeft', keyCode: 37 },
        ArrowRight: { code: 'ArrowRight', keyCode: 39 },
        ArrowUp: { code: 'ArrowUp', keyCode: 38 },
        ArrowDown: { code: 'ArrowDown', keyCode: 40 },
      }
      const m = map[key] || { code: key, keyCode: 0 }
      await send('Input.dispatchKeyEvent', {
        type: 'rawKeyDown',
        key,
        code: code || m.code,
        windowsVirtualKeyCode: keyCode || m.keyCode,
        modifiers,
      })
      if (m.text) {
        await send('Input.dispatchKeyEvent', {
          type: 'char',
          key,
          text: m.text,
          modifiers,
        })
      }
      await send('Input.dispatchKeyEvent', {
        type: 'keyUp',
        key,
        code: code || m.code,
        windowsVirtualKeyCode: keyCode || m.keyCode,
        modifiers,
      })
      await sleep(120)
    },
    async setFiles(selector, files) {
      const { root } = await send('DOM.getDocument', { depth: -1, pierce: true })
      const { nodeId } = await send('DOM.querySelector', { nodeId: root.nodeId, selector })
      if (!nodeId) throw new Error('找不到 file input: ' + selector)
      await send('DOM.setFileInputFiles', { nodeId, files })
      await sleep(200)
    },
    async screenshot(file, { fullPage = false } = {}) {
      const params = { format: 'png', captureBeyondViewport: fullPage }
      if (fullPage) {
        const m = await send('Page.getLayoutMetrics')
        const cs = m.cssContentSize
        params.clip = { x: 0, y: 0, width: Math.ceil(cs.width), height: Math.ceil(cs.height), scale: 1 }
      }
      const { data } = await send('Page.captureScreenshot', params)
      await mkdir(path.dirname(file), { recursive: true })
      await writeFile(file, Buffer.from(data, 'base64'))
      return file
    },
    async close() {
      try {
        ws.close()
      } catch {}
      try {
        child.kill()
      } catch {}
    },
  }

  await api.enable()
  return api
}

export function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms))
}
