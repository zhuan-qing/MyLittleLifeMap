import { OUT, BASE, login, start, sleep } from './lib.mjs'

const b = await start({ width: 1280, height: 800 })
try {
  await login(b)
  await b.navigate(BASE + '/map', { wait: 2400 })

  // SPA 进省级（面板会 is-on）
  const t = await b.eval(`(() => {
    const el = document.querySelector('text[data-code="330000"]');
    const r = el.getBoundingClientRect();
    return { x: r.x + r.width/2, y: r.y + r.height/2 };
  })()`)
  await b.clickAt(t.x, t.y)
  await sleep(2600)

  const withPanel = await b.eval(`(() => {
    const p = document.querySelector('.panel');
    const cs = getComputedStyle(p);
    return {
      panelOn: p.className.includes('is-on'),
      panelTransform: cs.transform,
      scrollWidth: document.documentElement.scrollWidth,
      innerWidth: innerWidth,
      horizontalScrollbar: document.documentElement.scrollWidth > innerWidth,
      stageW: Math.round(document.querySelector('.stage').getBoundingClientRect().width),
    };
  })()`)
  const shotPanel = await b.screenshot(OUT + '/a1-04-province-panel-on.png')

  // 鼠标移到左边缘 → nav 探出（peek）
  await b.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: 2, y: 400, button: 'none' })
  await sleep(700)
  const peek = await b.eval(`(() => {
    const n = document.querySelector('#nav');
    const r = n.getBoundingClientRect();
    return {
      navState: document.body.dataset.nav,
      navX: Math.round(r.x),
      navW: Math.round(r.width),
      scrollWidth: document.documentElement.scrollWidth,
      horizontalScrollbar: document.documentElement.scrollWidth > innerWidth,
    };
  })()`)
  const shotPeek = await b.screenshot(OUT + '/a1-05-nav-peek.png')

  // 点击边缘钉住 → open（整栏展开）
  await b.clickAt(2, 400)
  await sleep(800)
  const open = await b.eval(`(() => {
    const n = document.querySelector('#nav');
    const r = n.getBoundingClientRect();
    return { navState: document.body.dataset.nav, navX: Math.round(r.x), navW: Math.round(r.width), scrollWidth: document.documentElement.scrollWidth, horizontalScrollbar: document.documentElement.scrollWidth > innerWidth };
  })()`)
  const shotOpen = await b.screenshot(OUT + '/a1-06-nav-open.png')

  // .backbtn 可见性（HUD 返回）
  const back = await b.eval(`(() => {
    const el = document.querySelector('.backbtn');
    if (!el) return null;
    const cs = getComputedStyle(el);
    return { display: cs.display, opacity: cs.opacity, rect: el.getBoundingClientRect().toJSON() };
  })()`)

  console.log(JSON.stringify({ withPanel, peek, open, back, shots: [shotPanel, shotPeek, shotOpen] }, null, 2))
} finally {
  await b.close()
}
