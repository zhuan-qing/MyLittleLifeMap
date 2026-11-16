import { readFile } from 'node:fs/promises'
import { launch, sleep } from './cdp.mjs'

export { sleep }

export const OUT = 'E:/code4Java/MyLittleLifeMap/MyLittleLifeMap-backend/docs/acceptance/2026-11-16-p6-t01'
export const BASE = 'http://localhost:5173'

export async function password() {
  const txt = await readFile('E:/code4Java/MyLittleLifeMap/MyLittleLifeMap-backend/.env', 'utf8')
  const m = txt.match(/^LIFEMAP_INIT_PASSWORD=(.*)$/m)
  if (!m) throw new Error('读不到 LIFEMAP_INIT_PASSWORD')
  return m[1].trim()
}

export async function login(b) {
  await b.navigate(BASE + '/login', { wait: 900 })
  await b.clearAndType('#pwd', await password())
  const pwdLen = await b.eval('document.querySelector("#pwd").value.length')
  await b.click('button.submit')
  await b.waitFor('location.pathname.startsWith("/map")', { timeout: 20000, label: '登录后进入 /map' })
  const token = await b.eval('localStorage.getItem("lm.token") ?? localStorage.getItem("token")')
  return { pwdLen, tokenLen: token ? token.length : 0, tokenHead: token ? token.slice(0, 12) + '…' : null }
}

/** 逐条结果落盘，给验收表用 */
export async function record(file, obj) {
  console.log(JSON.stringify(obj))
}

export async function metrics(b) {
  return b.eval(`(() => {
    const d = document.documentElement;
    const pick = (sel) => {
      const el = document.querySelector(sel);
      if (!el) return null;
      const r = el.getBoundingClientRect();
      return { x: Math.round(r.x), w: Math.round(r.width), h: Math.round(r.height) };
    };
    return {
      innerWidth: window.innerWidth,
      innerHeight: window.innerHeight,
      scrollWidth: d.scrollWidth,
      clientWidth: d.clientWidth,
      bodyScrollWidth: document.body.scrollWidth,
      horizontalScrollbar: d.scrollWidth > window.innerWidth,
      nav: pick('#nav'),
      stage: pick('.stage'),
      panel: pick('.panel'),
      navState: document.body.dataset.nav ?? null,
    };
  })()`)
}

export async function start(opts) {
  const b = await launch(opts)
  return b
}
