import { OUT, BASE, login, start, sleep } from './lib.mjs'

const b = await start({ width: 1280, height: 800 })

const formState = () =>
  b.eval(`(() => {
    const nums = [...document.querySelectorAll('input[type=number]')];
    const region = [...document.querySelectorAll('input[readonly]')][0];
    const hint = document.querySelector('.picker .num.faint')?.innerText ?? null;
    const nameInput = document.querySelector('.rel input.input');
    const marker = document.querySelectorAll('.minimap .pick-marker').length;
    const geoHint = document.querySelector('.form-hint, .geo-hint')?.innerText ?? null;
    return {
      name: nameInput ? nameInput.value : null,
      lng: nums[0] ? nums[0].value : null,
      lat: nums[1] ? nums[1].value : null,
      region: region ? region.value : null,
      pickerInfo: hint,
      pickMarkerCount: marker,
      geoHint,
      visibleText: document.body.innerText.includes('正在识别行政区'),
    };
  })()`)

try {
  await login(b)
  await b.navigate(BASE + '/place/new', { wait: 1800 })
  await b.waitFor('!!document.querySelector(".minimap svg path")', { timeout: 15000, label: '选点地图渲染' })

  // 1) 搜索「西湖」
  await b.focus('.rel input.input')
  await b.type('西湖')
  await b.waitFor('document.querySelectorAll(".suggest.is-on > div").length > 0', {
    timeout: 15000,
    label: '候选出现',
  })
  const suggestions = await b.eval(
    '[...document.querySelectorAll(".suggest.is-on > div")].map(d => d.innerText.replace(/\\n/g, " / "))',
  )
  const shotSuggest = await b.screenshot(OUT + '/a2-01-search-suggest.png')

  // 2) 选第一条
  await b.click('.suggest.is-on > div')
  await sleep(600)
  const afterPick = await formState()
  const shotPicked = await b.screenshot(OUT + '/a2-02-search-picked.png')

  // 3) 地图单击选点（换一个位置）
  const box = await b.rect('.minimap')
  await b.clickAt(box.x + box.w * 0.62, box.y + box.h * 0.45)
  await sleep(1200)
  const afterMapClick = await formState()
  const shotMapClick = await b.screenshot(OUT + '/a2-03-map-pick.png')

  // 4) 右键 与 Esc：P5 方案要求能取消选点（临时标记只保留一个）
  const menuBefore = await b.eval(
    'document.querySelectorAll("[class*=menu], [role=menu], .ctx").length',
  )
  await b.clickAt(box.x + box.w * 0.4, box.y + box.h * 0.55, 'right')
  await sleep(500)
  const menuAfter = await b.eval(
    'document.querySelectorAll("[class*=menu], [role=menu], .ctx").length',
  )
  const afterRightClick = await formState()

  await b.focus('.minimap')
  await b.key('Escape')
  await sleep(400)
  const afterEsc = await formState()

  console.log(
    JSON.stringify(
      {
        suggestions,
        shotSuggest,
        afterPick,
        shotPicked,
        afterMapClick,
        shotMapClick,
        contextMenuNodes: { before: menuBefore, after: menuAfter },
        afterRightClick,
        afterEsc,
      },
      null,
      2,
    ),
  )
} finally {
  await b.close()
}
