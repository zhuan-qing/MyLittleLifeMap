import { OUT, BASE, login, start, sleep } from './lib.mjs'

const b = await start({ width: 1280, height: 800 })
try {
  await login(b)
  await b.navigate(BASE + '/map', { wait: 2400 })
  await b.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: 2, y: 400, button: 'none' })
  await sleep(800)
  const peek = await b.eval(`(() => {
    const n = document.querySelector('#nav');
    const r = n.getBoundingClientRect();
    return { navState: document.body.dataset.nav, navX: Math.round(r.x), navW: Math.round(r.width), scrollWidth: document.documentElement.scrollWidth, h: document.documentElement.scrollWidth > innerWidth };
  })()`)
  const shot = await b.screenshot(OUT + '/a1-07-country-nav-peek.png')
  await b.clickAt(2, 400)
  await sleep(800)
  const open = await b.eval(`(() => {
    const n = document.querySelector('#nav');
    const r = n.getBoundingClientRect();
    return { navState: document.body.dataset.nav, navX: Math.round(r.x), navW: Math.round(r.width) };
  })()`)
  const shot2 = await b.screenshot(OUT + '/a1-08-country-nav-open.png')
  console.log(JSON.stringify({ peek, open, shots: [shot, shot2] }, null, 2))
} finally {
  await b.close()
}
