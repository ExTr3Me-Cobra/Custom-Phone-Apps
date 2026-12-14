// Label Rescue in-app browser guide (developer-mode test). Injected after a tracking page loads with
// window.LR_NUMS = the numbers searched. Finds each number's result on the page, decides which one is a
// real package (its result shows a status; the others say not found / not available), and makes that
// result's Copy button impossible to miss: a pulsing outline, a glow and a bouncing red arrow with
// "Tap Copy". Reports through LRTest.report(text) and LRTest.copyTapped(number). Clicks nothing itself.
(function () {
  if (window.__lrGuide) return; window.__lrGuide = 1;
  var nums = (window.LR_NUMS || []).map(norm), t0 = Date.now(), done = false;
  var NOT_REAL = /(not available|could not locate|couldn.?t find|not found|invalid|no record|isn.?t available|unable to|we do not have|label created, not yet in system)/i;
  // A real package shows a USPS status. No status word (or a "not found" word next to one) = unsure: never taken on its own.
  var KNOWN = /(delivered|in transit|arrived|departed|accepted|out for delivery|pre-shipment|label created|awaiting item|available for pickup|notice left|delivery attempt|forwarded|return to sender|processed|in possession|arriving|moving through|picked up|held at|origin post|redelivery|customs|dispatched|en route|tendered|insufficient address|no access to delivery|reminder to schedule|delivery exception)/i;
  function norm(x) { return (x || '').replace(/[\s-]/g, '').toUpperCase(); }
  function visible(e) { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; }
  function textOf(e) { return (e.tagName == 'INPUT' || e.tagName == 'TEXTAREA') ? e.value : e.innerText; }
  // Smallest visible element whose text holds number n.
  // A search box holding the number is used only when nothing else on the page shows it.
  function numberEl(n) {
    var best = null, bl = 1e9, field = null;
    document.querySelectorAll('body *').forEach(function (e) {
      var k = norm(textOf(e)); if (k.indexOf(n) < 0 || !visible(e)) return;
      if (e.tagName == 'INPUT' || e.tagName == 'TEXTAREA') { field = field || e; return; }
      if (k.length < bl) { best = e; bl = k.length; }
    });
    return best || field;
  }
  // The largest ancestor that holds this number and no other searched number: that number's result.
  function cardOf(el, n) {
    var c = el;
    while (c.parentElement && c.parentElement !== document.body) {
      var t = c.parentElement.innerText || '', k = norm(t);
      if (nums.some(function (m) { return m !== n && k.indexOf(m) >= 0; })) break;
      // Never grow into the page itself (menus, footer): with one number nothing else bounds the card.
      if (t.length > 2500 || /Quick Tools|Skip all category|Track Another Package/i.test(t)) break;
      c = c.parentElement;
    }
    return c;
  }
  // The Copy control in the card, else the one nearest below the number.
  function copyEl(card, numEl) {
    var r0 = numEl.getBoundingClientRect(), best = null, bd = 1e9;
    document.querySelectorAll('a,button,span,div,[role=button]').forEach(function (e) {
      if (!visible(e) || (e.innerText || '').trim().toLowerCase() !== 'copy') return;
      var r = e.getBoundingClientRect(), d = Math.abs(r.top - r0.bottom) + Math.abs(r.left - r0.left) / 4;
      if (card.contains(e)) d -= 10000;
      if (d < bd) { bd = d; best = e; }
    });
    // Climb to the clickable wrapper (icon + word) if there is one.
    if (best) { var p = best.closest('a,button,[role=button]'); if (p && visible(p)) best = p; }
    return best;
  }
  function style() {
    var st = document.createElement('style');
    st.textContent =
      '@keyframes lrp{0%,100%{outline-color:#e71921;box-shadow:0 0 0 6px rgba(231,25,33,.35)}50%{outline-color:#ffd100;box-shadow:0 0 0 14px rgba(255,209,0,.45)}}' +
      '.lr-num{outline:3px solid #e71921!important;outline-offset:3px;border-radius:4px}' +
      '.lr-copy{outline:5px solid #e71921!important;outline-offset:4px;border-radius:6px;background:#fff59d!important;animation:lrp .8s infinite;position:relative;z-index:2147483000}' +
      '@keyframes lrb{0%,100%{transform:translateX(0)}50%{transform:translateX(-18px)}}' +
      '#lr-arrow{position:absolute;z-index:2147483647;pointer-events:none;display:flex;align-items:center;gap:6px;animation:lrb .7s infinite;font:900 22px sans-serif;color:#e71921;text-shadow:0 0 4px #fff,0 0 8px #fff}' +
      '@keyframes lrbu{0%,100%{transform:translateY(0)}50%{transform:translateY(14px)}}' +
      '#lr-arrow svg{filter:drop-shadow(0 0 3px #fff)}';
    document.head.appendChild(st);
  }
  function arrowAt(e, label) {
    var a = document.getElementById('lr-arrow');
    if (!a) {
      a = document.createElement('div'); a.id = 'lr-arrow';
      a.innerHTML = '<svg width="64" height="44" viewBox="0 0 64 44"><path d="M2 22 L24 2 L24 14 L62 14 L62 30 L24 30 L24 42 Z" fill="#e71921" stroke="#fff" stroke-width="2"/></svg><span></span>';
      document.body.appendChild(a);
    }
    a.querySelector('span').textContent = label;
    var r = e.getBoundingClientRect(), room = window.innerWidth - r.right;
    if (room >= 190) {
      a.style.flexDirection = 'row'; a.querySelector('svg').style.transform = '';
      a.style.animationName = 'lrb';
      a.style.left = (r.right + window.scrollX + 12) + 'px';
      a.style.top = (r.top + window.scrollY + r.height / 2 - 22) + 'px';
    } else {
      a.style.flexDirection = 'column'; a.querySelector('svg').style.transform = 'rotate(90deg)';
      a.style.animationName = 'lrbu';
      a.style.left = (r.left + window.scrollX + Math.min(r.width / 2, 120) - 40) + 'px';
      a.style.top = (r.bottom + window.scrollY + 14) + 'px';
    }
  }
  function mark(c, label) {
    style(); c.classList.add('lr-copy'); c.scrollIntoView({ block: 'center' });
    setTimeout(function () { arrowAt(c, label); }, 400);
    window.addEventListener('resize', function () { arrowAt(c, label); });
    window.addEventListener('scroll', function () { arrowAt(c, label); });
  }
  // ups.com: the UPS page names the USPS number (Ground Saver / Mail Innovations) as a link to usps.com.
  function upsStep() {
    var best = null;
    document.querySelectorAll('a').forEach(function (a) {
      if (!visible(a) || best) return;
      var k = norm(a.innerText);
      // Only a link that names a USPS number (its text, or origTrackNum in a usps.com link).
      if (/^(9[2-5]\d{18,32})$/.test(k) || (/usps\.com/i.test(a.href || '') && /origTrackNum=9[2-5][0-9]{18,32}/.test(a.href || ''))) best = a;
    });
    return best;
  }
  var staged = false;
  function tick() {
    if (done) return;
    if (!staged) { staged = true; if (LRTest.stage) LRTest.stage('page'); }
    if (/(^|\.)ups\.com$/.test(location.hostname)) {
      var u = upsStep(), w = Date.now() - t0;
      var bad = /invalid tracking number|may be invalid or not active/i.test(document.body ? document.body.innerText : '');
      var delivered = /delivered|out for delivery|in transit|on the way/i.test(document.body ? document.body.innerText : '');
      // Results without a USPS link: wait a little longer only while the page may still be filling in.
      if (!u && !bad && w < (delivered ? 8000 : 25000)) { setTimeout(tick, 500); return; }
      done = true;
      // No USPS link: "real" when UPS shows the package's status (the 1Z number is real), "invalid" when UPS says so.
      if (!u) { LRTest.report('UPS: no USPS number on this page' + (bad ? ' (UPS says invalid)' : delivered ? ' (UPS shows the package)' : ''));
        if (LRTest.upsNone) LRTest.upsNone(bad ? 'invalid' : delivered ? 'real' : 'none'); return; }
      var un = norm(u.innerText); if (!/^9[2-5]\d{18,32}$/.test(un)) { var m = /origTrackNum=([0-9]+)/.exec(u.href || ''); if (m) un = m[1]; }
      if (!/^9[2-5]\d{18,32}$/.test(un)) { LRTest.report('UPS: the USPS link names no USPS number'); if (LRTest.upsNone) LRTest.upsNone('none'); return; }
      LRTest.upsUsps(un);
      mark(u, 'Tap the USPS number');
      LRTest.report('UPS step 1: USPS number ' + norm(u.innerText) + ' marked after ' + (w / 1000).toFixed(1) + ' s');
      u.addEventListener('click', function () { LRTest.report('UPS step 1 tapped: going to USPS'); }, true);
      return;
    }
    var found = [];
    nums.forEach(function (n) {
      var el = numberEl(n); if (!el) return;
      var card = cardOf(el, n), txt = (card.innerText || '').replace(/\s+/g, ' ');
      var not = NOT_REAL.test(txt), known = KNOWN.test(txt);
      found.push({ n: n, el: el, card: card, real: !not && known, unsure: not == known, txt: txt.slice(0, 140) });
    });
    var waited = Date.now() - t0;
    // Wait until every searched number has a result with a clear status (or 25 s), so a slow card isn't missed.
    if ((found.length < nums.length || found.some(function (f) { return f.unsure; })) && waited < 25000) { setTimeout(tick, 500); return; }
    done = true;
    LRTest.report('results on page: ' + found.length + ' of ' + nums.length + ' after ' + (waited / 1000).toFixed(1) + ' s');
    found.forEach(function (f) { LRTest.report((f.unsure ? 'UNSURE ' : f.real ? 'REAL ' : 'not  ') + f.n + ': ' + f.txt); });
    var real = found.filter(function (f) { return f.real && !f.unsure; });
    LRTest.results(JSON.stringify(found.map(function (f) { return { n: f.n, real: f.real, unsure: f.unsure, txt: (f.card.innerText || '').replace(/\s+/g, ' ').slice(0, 3000) }; })));
    if (!found.length) { LRTest.report('no searched number found on the page'); return; }
    if (real.length != 1) { LRTest.report('real results: ' + real.length + ' (need exactly 1 to guide)'); if (!real.length) return; }
    var r = real[0], c = copyEl(r.card, r.el);
    style();
    if (!c) { r.el.scrollIntoView({ block: 'center' }); LRTest.report('guide: no Copy button near ' + r.n); return; }
    mark(c, 'Tap Copy');
    c.addEventListener('click', function () { LRTest.copyTapped(r.n); }, true);
    LRTest.chosen(r.n);
    LRTest.report('guide: Copy marked for ' + r.n + ' (<' + c.tagName.toLowerCase() + '>)');
  }
  tick();
})();
