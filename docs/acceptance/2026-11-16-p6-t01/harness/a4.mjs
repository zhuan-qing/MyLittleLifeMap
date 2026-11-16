import { OUT, BASE, login, start, sleep } from './lib.mjs'

const b = await start({ width: 1280, height: 800 })
const out = { step: 'A4' }
const pinState = () =>
  b.eval(`(() => {
    const pins = [...document.querySelectorAll('.pin')];
    return {
      pinCount: pins.length,
      ids: pins.map(p => p.dataset.id ?? null).filter(Boolean),
      clusterTexts: [...document.querySelectorAll('.pin-cluster-t')].map(t => t.textContent.trim()),
      clusters: pins.filter(p => p.dataset.cluster).map(p => p.dataset.cluster),
    };
  })()`)

try {
  await login(b)

  // ---- 1) 新建一条，保存后立即回地图看标记 ----
  await b.navigate(BASE + '/place/new', { wait: 1600 })
  await b.waitFor('!!document.querySelector(".minimap svg path")', { timeout: 15000, label: '选点地图' })
  await b.focus('.rel input.input')
  await b.type('西湖验收-即时标记')
  await sleep(450)
  const box = await b.rect('.minimap')
  await b.clickAt(box.x + box.w * 0.35, box.y + box.h * 0.34)
  await sleep(1400)

  await b.eval(`document.querySelector('form button[type=submit]').scrollIntoView({ block: 'center' })`)
  await sleep(300)
  const tSave = Date.now()
  await b.click('form button[type=submit]')
  await b.waitFor('/^\\/place\\/\\d+$/.test(location.pathname)', { timeout: 60000, label: '保存跳详情' })
  const newId = await b.eval('location.pathname.split("/").pop()')
  out.newId = newId
  out.saveMs = Date.now() - tSave

  // 用 M 打开侧边栏，点「足迹地图」做 SPA 导航（不刷新）
  await b.key('m')
  await sleep(500)
  const navOpen = await b.eval('document.body.dataset.nav')
  const mapLink = await b.eval(`(() => {
    const a = [...document.querySelectorAll('#nav a')].find(x => (x.getAttribute('href') || '').startsWith('/map'));
    if (!a) return null;
    const r = a.getBoundingClientRect();
    return { href: a.getAttribute('href'), x: r.x + r.width/2, y: r.y + r.height/2 };
  })()`)
  out.navOpen = navOpen
  out.mapLink = mapLink
  if (mapLink) await b.clickAt(mapLink.x, mapLink.y)
  await sleep(2500)
  out.afterSave = { url: await b.eval('location.pathname'), ...(await pinState()) }
  out.shotAfterSave = await b.screenshot(OUT + '/a4-01-pin-after-save.png')

  // ---- 2) 刷新后仍在 ----
  await b.navigate(BASE + '/map', { wait: 2600 })
  out.afterReload = { url: await b.eval('location.pathname'), ...(await pinState()) }
  out.shotAfterReload = await b.screenshot(OUT + '/a4-02-pin-after-reload.png')

  // ---- 3) 年份筛选 ----
  await b.navigate(BASE + '/timeline', { wait: 2000 })
  await b.waitFor('document.querySelectorAll(".chip").length > 1', { timeout: 15000, label: '年份 chip' })
  const chips = await b.eval(`[...document.querySelectorAll('.chip')].map(c => c.innerText.trim())`)
  const bigstat = () =>
    b.eval(`(() => ({ big: document.querySelector('.bigstat b')?.innerText, rows: document.querySelectorAll('.trow').length }))()`)
  out.chips = chips
  out.all = await bigstat()

  await b.eval(`(() => {
    const c = [...document.querySelectorAll('.chip')].find(x => x.innerText.trim().startsWith('2025'));
    c.click();
  })()`)
  await sleep(500)
  out.y2025 = await bigstat()
  out.shot2025 = await b.screenshot(OUT + '/a4-03-year-2025.png')

  await b.eval(`(() => {
    const c = [...document.querySelectorAll('.chip')].find(x => x.innerText.trim().startsWith('2026'));
    c.click();
  })()`)
  await sleep(500)
  out.y2026 = await bigstat()
  out.shot2026 = await b.screenshot(OUT + '/a4-04-year-2026.png')

  await b.eval(`(() => {
    const c = [...document.querySelectorAll('.chip')].find(x => x.innerText.trim().startsWith('全部'));
    c.click();
  })()`)
  await sleep(400)
  out.allAgain = await bigstat()

  // ---- 4) 地图上「杭州市」层面的图钉（点击省份后逐一可见） ----
  await b.navigate(BASE + '/map/330000/' + encodeURIComponent('杭州市'), { wait: 2800 })
  out.cityLevel = await pinState()
  out.shotCity = await b.screenshot(OUT + '/a4-05-city-pins.png')

  console.log(JSON.stringify(out, null, 2))
} finally {
  await b.close()
}
