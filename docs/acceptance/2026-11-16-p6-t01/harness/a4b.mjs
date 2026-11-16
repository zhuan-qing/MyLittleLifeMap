import { OUT, BASE, login, start, sleep } from './lib.mjs'

const b = await start({ width: 1280, height: 800 })
const out = { step: 'A4b' }
const snap = () =>
  b.eval(`(() => {
    const pins = [...document.querySelectorAll('.pin')];
    return {
      url: location.pathname,
      pins: pins.length,
      ids: pins.map(p => p.dataset.id).filter(Boolean),
      clusters: [...document.querySelectorAll('.pin-cluster-t')].map(t => t.textContent.trim()),
      statblock: [...document.querySelectorAll('.statblock__row b')].map(e => e.innerText),
      litProvince: [...document.querySelectorAll('path[data-count]')].filter(p => Number(p.dataset.count) > 0).map(p => p.dataset.name + ':' + p.dataset.count),
    };
  })()`)

try {
  await login(b)
  await b.navigate(BASE + '/map', { wait: 2600 })
  out.country = await snap()
  out.shotCountry = await b.screenshot(OUT + '/a4-06-country-after-all.png')

  // SPA：点浙江标签
  const pos = await b.eval(`(() => {
    const t = document.querySelector('text[data-code="330000"]');
    if (!t) return null;
    const r = t.getBoundingClientRect();
    return { x: r.x + r.width/2, y: r.y + r.height/2 };
  })()`)
  out.clickProv = pos
  if (pos) await b.clickAt(pos.x, pos.y)
  await sleep(2800)
  out.provinceSpa = await snap()
  out.shotProvinceSpa = await b.screenshot(OUT + '/a4-07-province-spa.png')

  // 硬刷新省级
  await b.navigate(BASE + '/map/330000', { wait: 2800 })
  out.provinceReload = await snap()

  // 硬刷新市级
  await b.navigate(BASE + '/map/330000/' + encodeURIComponent('杭州市'), { wait: 2800 })
  out.cityReload = await snap()
  out.shotCityReload = await b.screenshot(OUT + '/a4-08-city-reload.png')

  console.log(JSON.stringify(out, null, 2))
} finally {
  await b.close()
}
