import { writeFile } from 'node:fs/promises'
import { OUT, BASE, login, start, sleep } from './lib.mjs'

const FILES = [
  'C:\\Users\\USER\\AppData\\Local\\Temp\\lm\\files\\p1.png',
  'C:\\Users\\USER\\AppData\\Local\\Temp\\lm\\files\\p2.png',
  'C:\\Users\\USER\\AppData\\Local\\Temp\\lm\\files\\p3.png',
]

const b = await start({ width: 1280, height: 800 })
const out = { step: 'A3' }
try {
  await login(b)
  await b.navigate(BASE + '/place/new', { wait: 1800 })
  await b.waitFor('!!document.querySelector(".minimap svg path")', { timeout: 15000, label: '选点地图' })

  // 名称手填（不走搜索，避免候选框盖住字段）
  await b.focus('.rel input.input')
  await b.type('西湖验收记录')
  await sleep(450)

  // 地图选点（杭州一带），由 regeo 回填省市区与 adcode
  const box = await b.rect('.minimap')
  await b.clickAt(box.x + box.w * 0.33, box.y + box.h * 0.32)
  await sleep(1500)
  const picked = await b.eval(`(() => {
    const nums = [...document.querySelectorAll('input[type=number]')];
    const region = [...document.querySelectorAll('input[readonly]')][0];
    return { name: document.querySelector('.rel input.input').value, lng: nums[0]?.value, lat: nums[1]?.value, region: region?.value };
  })()`)
  out.picked = picked

  // 三张照片
  const tUpload0 = Date.now()
  await b.setFiles('input[type=file]', FILES)
  await b.waitFor('document.querySelectorAll(".uploads > div").length === 3', {
    timeout: 10000,
    label: '缩略条 3 张',
  })
  out.pickedThumbs = await b.eval('document.querySelectorAll(".uploads > div").length')
  out.shotForm = await b.screenshot(OUT + '/a3-01-form-3-photos.png')

  // 保存（按钮在视口外，先滚进来）
  const tSave0 = Date.now()
  await b.eval(`document.querySelector('form button[type=submit]').scrollIntoView({ block: 'center' })`)
  await sleep(300)
  await b.click('form button[type=submit]')
  await b.waitFor('/^\\/place\\/\\d+$/.test(location.pathname)', { timeout: 60000, label: '保存后跳详情' })
  const placeId = await b.eval('location.pathname.split("/").pop()')
  out.placeId = placeId
  out.saveMs = Date.now() - tSave0

  // 详情照片
  await b.waitFor('document.querySelectorAll(".hero__thumbs i").length >= 3', {
    timeout: 30000,
    label: '详情缩略条 3 张',
  })
  out.detailMs = Date.now() - tSave0
  await b.waitFor(
    '(() => { const el = document.querySelector(".hero__img img"); return el && el.complete && el.naturalWidth > 0; })()',
    { timeout: 20000, label: '大图加载完成' },
  )
  out.detail = await b.eval(`(() => {
    const hero = document.querySelector('.hero__img img');
    const thumbs = [...document.querySelectorAll('.hero__thumbs i')];
    return {
      heroSrc: hero ? hero.currentSrc : null,
      heroNatural: hero ? [hero.naturalWidth, hero.naturalHeight] : null,
      heroTag: document.querySelector('.hero__tag')?.innerText ?? null,
      thumbCount: thumbs.length,
      thumbBg: thumbs.map(t => (t.style.backgroundImage || '').slice(0, 90)),
      photoCountText: [...document.querySelectorAll('.sect__head .num.faint')].map(e => e.innerText),
      lightboxNodes: document.querySelectorAll('[class*=lightbox], [class*=viewer], [role=dialog]').length,
    };
  })()`)
  out.shotDetail = await b.screenshot(OUT + '/a3-02-detail-photos.png')

  // 大图查看器：点击大图 + 方向键
  const heroBox = await b.rect('.hero__img')
  await b.clickAt(heroBox.x + heroBox.w / 2, heroBox.y + heroBox.h / 2)
  await sleep(500)
  const afterClick = await b.eval(`(() => ({
    overlay: document.querySelectorAll('[class*=lightbox], [class*=viewer], [role=dialog], [class*=overlay]').length,
    bodyClass: document.body.className,
    tag: document.querySelector('.hero__tag')?.innerText ?? null,
  }))()`)
  await b.key('ArrowRight')
  await sleep(400)
  const afterArrow = await b.eval(`(() => ({
    tag: document.querySelector('.hero__tag')?.innerText ?? null,
    heroSrc: document.querySelector('.hero__img img')?.currentSrc ?? null,
  }))()`)
  out.photoViewer = { afterClick, afterArrow }
  out.shotAfterClick = await b.screenshot(OUT + '/a3-03-photo-viewer.png')

  // 时间轴缩略图 1 秒内出现
  const t0 = Date.now()
  await b.navigate(BASE + '/timeline', { wait: 100 })
  let timelineMs = null
  for (let i = 0; i < 100; i++) {
    const ok = await b.eval(
      '(() => { const el = document.querySelector(".plrow__img img"); return !!(el && el.complete && el.naturalWidth > 0); })()',
    )
    if (ok) {
      timelineMs = Date.now() - t0
      break
    }
    await sleep(50)
  }
  out.timeline = {
    thumbSeenMs: timelineMs,
    navTiming: await b.eval(
      'JSON.stringify({dcl: Math.round(performance.timing.domContentLoadedEventEnd - performance.timing.navigationStart), load: Math.round(performance.timing.loadEventEnd - performance.timing.navigationStart)})',
    ),
    rowCount: await b.eval('document.querySelectorAll(".plrow").length'),
    firstCover: await b.eval('document.querySelector(".plrow__img img")?.currentSrc?.slice(0, 120) ?? null'),
  }
  out.shotTimeline = await b.screenshot(OUT + '/a3-04-timeline-thumbs.png')

  await writeFile('C:/Users/USER/AppData/Local/Temp/lm/place-id.txt', String(placeId))
  console.log(JSON.stringify(out, null, 2))
} finally {
  await b.close()
}
