// node busan-trip/test.js — offline checks at 360 and 1440 px, screenshots into busan-trip/*.png
const { chromium } = require('playwright');
const path = require('path');
const url = 'file://' + path.resolve(__dirname, '..') + '/' + encodeURIComponent('부산_겨울여행_수첩.html');
const out = (n) => path.join(__dirname, n);
let fail = 0;
const ok = (c, msg) => { console.log((c ? 'PASS ' : 'FAIL ') + msg); if (!c) fail++; };

(async () => {
  const b = await chromium.launch();
  for (const [name, vp] of [['360', { width: 360, height: 780 }], ['1440', { width: 1440, height: 900 }]]) {
    const ctx = await b.newContext({ viewport: vp, hasTouch: name === '360', offline: true });
    const p = await ctx.newPage();
    const ext = [], errs = [], csp = [];
    p.on('request', r => { if (!/^(file|data):/.test(r.url())) ext.push(r.url()); });
    p.on('pageerror', e => errs.push(e.message));
    p.on('console', m => { if (/Content Security Policy/i.test(m.text())) csp.push(m.text()); });
    await p.addInitScript(() => {
      window.__lcp = 0;
      new PerformanceObserver(l => { for (const e of l.getEntries()) window.__lcp = e.startTime; }).observe({ type: 'largest-contentful-paint', buffered: true });
    });
    await p.goto(url); await p.waitForTimeout(800);
    const info = await p.evaluate(async () => {
      await document.fonts.ready;
      const pins = [...document.querySelectorAll('.pin .hit')].map(c => Math.round(c.getBoundingClientRect().width));
      return {
        fontsOk: document.fonts.check('28px Pen', '부산') && document.fonts.check('15px NG', '부산'),
        imgs: [...document.images].every(i => i.naturalWidth > 0),
        overflow: document.documentElement.scrollWidth - innerWidth,
        lcp: Math.round(window.__lcp),
        minPinHit: Math.min(...pins),
        minButton: Math.min(...[...document.querySelectorAll('.tabs a,.links a,.zoom button,.box')].map(e => Math.round(e.getBoundingClientRect().height))),
      };
    });
    console.log(name, JSON.stringify(info));
    ok(info.fontsOk && info.imgs, `${name} fonts and photos load offline`);
    ok(info.overflow <= 0, `${name} no horizontal overflow`);
    ok(ext.length === 0 && errs.length === 0 && csp.length === 0, `${name} no network / errors / CSP violations ${ext} ${errs} ${csp}`);
    ok(info.lcp <= 2500, `${name} LCP ${info.lcp}ms <= 2500`);
    await p.screenshot({ path: out(`shot_${name}_cover.png`) });

    // zoom
    await p.click('a[href="#d1"]'); await p.waitForTimeout(700);
    await p.screenshot({ path: out(`shot_${name}_d1.png`) });
    await p.click('#d1 [data-z=in]'); await p.click('#d1 [data-z=in]');
    const vb = await p.getAttribute('#d1 svg.map', 'viewBox');
    await p.click('#d1 [data-z=reset]');
    ok(vb !== '0 0 640 480' && (await p.getAttribute('#d1 svg.map', 'viewBox')) === '0 0 640 480', `${name} zoom in/reset (${vb})`);

    // pin -> item, with response time
    for (const [d, n] of [['d1', 5], ['d2', 9], ['d2', 4]]) {
      await p.click(`a[href="#${d}"]`); await p.waitForTimeout(600);
      const t = await p.evaluate(([d, n]) => new Promise(res => {
        const it = document.getElementById(d + '-p' + n), t0 = performance.now();
        const mo = new MutationObserver(() => { if (it.classList.contains('hl')) { mo.disconnect(); res(performance.now() - t0); } });
        mo.observe(it, { attributes: true });
        document.querySelector(`svg[data-day="${d}"] .pin[data-pin="${n}"]`).dispatchEvent(new MouseEvent('click', { bubbles: true }));
      }), [d, n]);
      await p.waitForTimeout(900);
      const r = await p.evaluate(([d, n]) => { const e = document.getElementById(d + '-p' + n).getBoundingClientRect(); return e.top >= 0 && e.top < innerHeight; }, [d, n]);
      ok(r && t < 100, `${name} pin ${d}-${n} jumps to item (${t.toFixed(1)}ms)`);
    }
    await p.screenshot({ path: out(`shot_${name}_pin.png`) });

    // checklist persists
    await p.click('a[href="#check"]'); await p.waitForTimeout(500);
    await p.locator('.todo .box').first().click();
    await p.reload(); await p.waitForTimeout(400);
    ok(await p.getAttribute('.todo .box >> nth=0', 'aria-pressed') === 'true', `${name} checklist tick survives reload`);
    await p.locator('.todo .box').first().click();
    await p.click('a[href="#d2"]'); await p.waitForTimeout(600);
    await p.screenshot({ path: out(`shot_${name}_d2.png`) });
    await ctx.close();
  }
  await b.close();
  console.log(fail ? `${fail} FAILED` : 'ALL PASS');
  process.exit(fail ? 1 : 0);
})();
