import { OUT, BASE, login, start, sleep } from './lib.mjs'

const b = await start({ width: 1280, height: 800 })
const out = { step: 'A5' }

try {
  await login(b)

  // ---- 点亮视图（全国） ----
  await b.navigate(BASE + '/map', { wait: 3000 })
  out.country = await b.eval(`(() => {
    const lit = [...document.querySelectorAll('path[data-name]')]
      .map(p => ({ name: p.dataset.name, count: Number(p.dataset.count || 0), fill: p.getAttribute('fill') || p.style.fill, cls: p.getAttribute('class') }))
      .filter(x => x.count > 0);
    return {
      lit,
      statblock: [...document.querySelectorAll('.statblock__row b')].map(e => e.innerText),
      legend: document.querySelector('.legend')?.innerText.replace(/\\n/g, ' | ') ?? null,
    };
  })()`)
  out.shotCountry = await b.screenshot(OUT + '/a5-01-lightup-country.png')

  // ---- 省级：城市着色 ----
  await b.navigate(BASE + '/map/330000', { wait: 2800 })
  out.provinceCity = await b.eval(`(() => {
    const paths = [...document.querySelectorAll('path[data-count]')].map(p => ({
      name: p.dataset.name, count: Number(p.dataset.count || 0), fill: p.getAttribute('fill'),
    }));
    return { lit: paths.filter(p => p.count > 0), total: paths.length, panel: document.querySelector('.panel')?.innerText.slice(0, 160) };
  })()`)
  out.shotProvince = await b.screenshot(OUT + '/a5-02-lightup-province.png')

  // ---- 统计页 ----
  await b.navigate(BASE + '/stats', { wait: 2500 })
  out.stats = await b.eval(`(() => {
    const nums = [...document.querySelectorAll('b, strong')].map(e => e.innerText.trim()).filter(t => /^\\d+$/.test(t)).slice(0, 12);
    return { nums, body: document.body.innerText.slice(0, 900), url: location.pathname };
  })()`)
  out.shotStats = await b.screenshot(OUT + '/a5-03-stats.png')

  // ---- 列表总数（时间轴） ----
  await b.navigate(BASE + '/timeline', { wait: 2200 })
  out.list = await b.eval(`(() => ({
    chips: [...document.querySelectorAll('.chip')].map(c => c.innerText.trim()),
    rows: document.querySelectorAll('.trow').length,
    big: document.querySelector('.bigstat b')?.innerText,
  }))()`)
  out.shotTimeline = await b.screenshot(OUT + '/a5-04-timeline-total.png')

  // ---- 附：详情页小地图是否有面 ----
  await b.navigate(BASE + '/place/18', { wait: 2500 })
  out.detailMini = await b.eval(`(() => ({
    svgPaths: document.querySelectorAll('.minimap svg path').length,
    svgViewBox: document.querySelector('.minimap svg')?.getAttribute('viewBox') ?? null,
    boxSize: (() => { const r = document.querySelector('.minimap')?.getBoundingClientRect(); return r ? [Math.round(r.width), Math.round(r.height)] : null; })(),
  }))()`)
  out.shotDetail = await b.screenshot(OUT + '/a5-05-detail-minimap.png')

  console.log(JSON.stringify(out, null, 2))
} finally {
  await b.close()
}
