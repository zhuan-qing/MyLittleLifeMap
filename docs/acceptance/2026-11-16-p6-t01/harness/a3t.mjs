import { OUT, BASE, login, start, sleep } from './lib.mjs'

const b = await start({ width: 1280, height: 800 })
try {
  await login(b)
  const t0 = Date.now()
  await b.navigate(BASE + '/timeline', { wait: 50 })
  let slotMs = null
  let rowMs = null
  for (let i = 0; i < 120; i++) {
    if (slotMs === null) {
      const hasSlot = await b.eval('!!document.querySelector(".trow .thumbslot")')
      if (hasSlot) slotMs = Date.now() - t0
    }
    if (rowMs === null) {
      const n = await b.eval('document.querySelectorAll(".trow").length')
      if (n > 0) rowMs = Date.now() - t0
    }
    if (slotMs !== null && rowMs !== null) break
    await sleep(25)
  }
  const info = await b.eval(`(() => {
    const rows = [...document.querySelectorAll('.trow')];
    const first = rows[0];
    return {
      rows: rows.length,
      firstText: first ? first.innerText.replace(/\\n/g, ' | ') : null,
      slotImgs: document.querySelectorAll('.trow .thumbslot img').length,
      slotBg: first ? (first.querySelector('.thumbslot').style.backgroundImage || '').slice(0, 120) : null,
      years: [...document.querySelectorAll('.yeargroup__head b')].map(e => e.innerText),
      yearChips: [...document.querySelectorAll('[class*=year] button, .ychip, [class*=filter] button')].map(e => e.innerText).slice(0, 10),
    };
  })()`)
  console.log(JSON.stringify({ slotMs, rowMs, info, shot: await b.screenshot(OUT + '/a3-04-timeline-thumbs.png') }, null, 2))
} finally {
  await b.close()
}
