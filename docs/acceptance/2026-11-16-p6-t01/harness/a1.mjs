import { OUT, BASE, login, metrics, start } from './lib.mjs'

const b = await start({ width: 1280, height: 800 })
try {
  // 1. 未登录直接打开根路径
  await b.navigate(BASE + '/', { wait: 1200 })
  const url0 = await b.eval('location.href')
  const loginShot = await b.screenshot(OUT + '/a1-01-login.png')

  // 2. 登录
  await b.navigate(BASE + '/login', { wait: 800 })
  const pw = await login(b)
  await b.waitFor('document.querySelectorAll(".stage svg path").length > 30', {
    timeout: 20000,
    label: '地图省级面渲染',
  })
  await b.waitFor('!document.querySelector(".stage__note")', { timeout: 15000, label: '加载提示消失' })

  const url1 = await b.eval('location.href')
  const m1 = await metrics(b)
  const pins = await b.eval('document.querySelectorAll(".stage .pin").length')
  const provPaths = await b.eval('document.querySelectorAll(".stage svg path").length')
  const shot1 = await b.screenshot(OUT + '/a1-02-map-country.png')

  // 3. 省级（三栏：导航 + 面板 + 地图）
  await b.navigate(BASE + '/map/330000', { wait: 2200 })
  const m2 = await metrics(b)
  const panelText = await b.eval('document.querySelector(".panel")?.innerText.slice(0,200) ?? null')
  const shot2 = await b.screenshot(OUT + '/a1-03-map-province.png')

  // 4. 1280 下再确认无横向滚动（滚到底也检查一次）
  await b.eval('window.scrollTo(500, 0)')
  const scrollLeft = await b.eval('document.documentElement.scrollLeft')
  const m3 = await metrics(b)

  console.log(
    JSON.stringify(
      {
        step: 'A1',
        url0,
        loginShot,
        pw,
        url1,
        provPaths,
        pins,
        m1,
        shot1,
        m2,
        panelText,
        shot2,
        scrollLeftAfterScrollTo: scrollLeft,
        horizontalScrollbar: m3.horizontalScrollbar,
      },
      null,
      2,
    ),
  )
} finally {
  await b.close()
}
