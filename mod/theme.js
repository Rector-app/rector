// Rector: your colour on Magister's web pages (agenda, …).
//
// Inject.themeJs sets window.__mmTheme = { h, s, l } or null and calls __mmRecolor(). Three layers:
//  1. Every colour variable on :root that is one of Magister's blues (the design system's tokens).
//     Done again when a stylesheet arrives: the page loads its dark colours late.
//  2. The stylesheets of the components: their blues are replaced in the text before the browser
//     sees them (CSSStyleSheet.replaceSync), so nothing is ever drawn in blue first, also not in
//     ::before/::after.
//  3. What still comes out blue (inline styles, color-mix() results, …) is found in the computed
//     style of every element, also inside open shadow roots, and gets an inline style. This is slow
//     (every element on the page), so it runs when the page has been quiet for a moment.
// A colour keeps your hue, the saturation scaled like yours, the lightness scaled around Magister's
// main blue and its alpha (Theme.toAccent on the Java side).
(() => {
  if (window.__mmRecolor) return;
  const PROPS = ['color', 'background-color', 'border-top-color', 'border-right-color', 'border-bottom-color',
    'border-left-color', 'outline-color', 'fill', 'stroke', 'text-decoration-color'];
  const MULTI = ['box-shadow', 'background-image'];
  const touched = new Set();                  // elements with our inline colours
  let roots = new Set();                      // document + shadow roots on the page now
  const observed = new WeakSet();             // roots the observer watches (gone ones may be forgotten)
  let timer = 0, firstAt = 0;

  const parse = (v) => {
    let m = /^rgba?\(\s*([\d.]+)[\s,]+([\d.]+)[\s,]+([\d.]+)(?:\s*[,/]\s*([\d.]+)(%)?)?\s*\)$/i.exec(v);
    if (m) { let a = m[4] === undefined ? 1 : +m[4]; if (m[5]) a /= 100; return [+m[1] / 255, +m[2] / 255, +m[3] / 255, a]; }
    m = /^color\(srgb\s+([\d.e-]+)\s+([\d.e-]+)\s+([\d.e-]+)(?:\s*\/\s*([\d.]+)(%)?)?\s*\)$/i.exec(v);
    if (m) { let a = m[4] === undefined ? 1 : +m[4]; if (m[5]) a /= 100; return [+m[1], +m[2], +m[3], a]; }
    m = /^#([0-9a-f]{3,4}|[0-9a-f]{6}|[0-9a-f]{8})$/i.exec(v);
    if (m) {
      const x = m[1].length < 6 ? [...m[1]].map((c) => c + c).join('') : m[1], n = (i) => parseInt(x.slice(i, i + 2), 16) / 255;
      return [n(0), n(2), n(4), x.length === 8 ? n(6) : 1];
    }
    m = /^hsla?\(\s*([\d.]+)(?:deg)?[\s,]+([\d.]+)%[\s,]+([\d.]+)%(?:\s*[,/]\s*([\d.]+)(%)?)?\s*\)$/i.exec(v);
    if (m) {
      const h = +m[1], s = +m[2] / 100, l = +m[3] / 100; let a = m[4] === undefined ? 1 : +m[4]; if (m[5]) a /= 100;
      const f = (n) => { const k = (n + h / 30) % 12; return l - s * Math.min(l, 1 - l) * Math.max(-1, Math.min(k - 3, 9 - k, 1)); };
      return [f(0), f(8), f(4), a];
    }
    return null;
  };
  const hsl = (r, g, b) => {
    const mx = Math.max(r, g, b), mn = Math.min(r, g, b), l = (mx + mn) / 2;
    let h = 0, s = 0;
    if (mx !== mn) {
      const d = mx - mn;
      s = l > 0.5 ? d / (2 - mx - mn) : d / (mx + mn);
      h = mx === r ? (g - b) / d + (g < b ? 6 : 0) : mx === g ? (b - r) / d + 2 : (r - g) / d + 4;
      h *= 60;
    }
    return [h, s, l];
  };
  // a colour of Magister's blue family in your colour, or null (not blue / see-through)
  const map = (v, t) => {
    const c = parse(v);
    if (!c || c[3] === 0) return null;
    const [h, s, l] = hsl(c[0], c[1], c[2]);
    if (h < 195 || h > 216 || s < 0.35 || l < 0.08 || l > 0.985) return null;
    const sat = Math.min(1, s * t.s / 0.95);
    // lightness scaled around Magister's main blue (55%), like Theme.mapLightness
    const la = t.l ?? 0.553, ml = l <= 0.553 ? l * la / 0.553 : la + (l - 0.553) * (1 - la) / (1 - 0.553);
    return `hsl(${t.h.toFixed(1)} ${(sat * 100).toFixed(1)}% ${(ml * 100).toFixed(1)}% / ${+c[3].toFixed(3)})`;
  };

  // ---------- 1. variables ----------
  function mapVars() {
    const old = document.getElementById('mm-accent');
    if (old) old.remove();                    // read the page's own values
    const t = window.__mmTheme, root = document.documentElement;
    if (!t || !root) return;
    // the page sets its own on body, and others on body.dark
    const css = [];
    const outer = getComputedStyle(root);
    const scopes = [[':root,html', outer, null]];
    if (document.body) scopes.push(['body', getComputedStyle(document.body), outer]);
    let probe = null;
    for (const [sel, cs, parent] of scopes) {
      const found = [];
      for (let i = 0; i < cs.length; i++) {
        const n = cs[i];
        if (!n.startsWith('--') || n.startsWith('--mm-')) continue;
        const v = cs.getPropertyValue(n).trim();
        if (!v || (parent && parent.getPropertyValue(n).trim() === v)) continue;
        found.push([n, v]);
      }
      let out = '';
      for (let [n, v] of found) {
        if (/^hsla?\(.*calc\(/.test(v)) {          // hsl(207, 95%, calc(55% + -8% * 5)): let the browser work it out
          if (!probe) { probe = document.createElement('i'); probe.style.display = 'none'; root.appendChild(probe); }
          probe.style.color = ''; probe.style.color = v;
          if (!probe.style.color) continue;
          v = getComputedStyle(probe).color;
        }
        // the page header in dark mode: Magister's is nearly black; a darker shade of your colour instead
        const to = n === '--dna-shell-primary' && t.dark && document.body?.classList.contains('dark') ? t.dark : map(v, t);
        if (to) out += `${n}:${to}!important;`;
      }
      if (out) css.push(`${sel}{${out}}`);
    }
    probe?.remove();
    if (!css.length) return;
    const s = document.createElement('style');
    s.id = 'mm-accent';
    s.textContent = css.join('');
    (document.head || root).appendChild(s);
  }
  // a stylesheet came in (load doesn't bubble, but it can be caught on the way down)
  document.addEventListener('load', (e) => { if (e.target?.localName === 'link') { mapVars(); schedule(); } }, true);

  // light <-> dark is a class on body: at once, before it is drawn
  {
    let was = null;
    const look = () => {
      const b = document.body;
      if (!b) return;
      const c = b.classList.contains('dark');
      if (c !== was) { was = c; mapVars(); schedule(); }
    };
    const start = () => { new MutationObserver(look).observe(document.body, { attributes: true, attributeFilter: ['class'] }); look(); };
    if (document.body) start(); else document.addEventListener('DOMContentLoaded', start, { once: true });
  }

  // ---------- 2. the components' stylesheets ----------
  const LITERAL = /#[0-9a-f]{3,8}\b|\b(?:rgb|hsl)a?\([\d.,%/\sdeg]+\)/gi;
  // hsl(var(--dna-primary-hue), var(--dna-primary-sat), 15%): Magister's blue (207, 95%) at some lightness
  const OF_BLUE = /hsla?\(\s*var\(--dna-primary-hue[^()]*\)[\s,]+var\(--dna-primary-sat[^()]*\)[\s,]+(?:([\d.]+%)|var\(--dna-primary-lum[^()]*\))\s*(?:[,/]\s*([\d.]+%?)\s*)?\)/gi;
  const dye = (css) => {
    const t = window.__mmTheme;
    if (!t) return css;
    return css.replace(OF_BLUE, (c, l, a) => map(`hsl(207 95% ${l || '55%'} / ${a || 1})`, t) ?? c).replace(LITERAL, (c) => map(c, t) ?? c);
  };
  // the orange dot after a page title: white on orange and red (--mm-dot, Theme.css)
  const dot = (css) => css.replace(/(\.title::?after\s*\{[^}]*?color:\s*)(var\(--_highlight\))/g, '$1var(--mm-dot, $2)');
  const hasBlue = (css) => css.search(LITERAL) >= 0 || css.search(OF_BLUE) >= 0;
  const sheets = new Map();                   // number -> WeakRef(sheet), for a new colour later on
  const source = new WeakMap();               // sheet -> the text the page gave it
  {
    const P = CSSStyleSheet.prototype, sync = P.replaceSync, later = P.replace;
    let n = 0;
    const keep = (sheet, css) => { if (!source.has(sheet)) sheets.set(n++, new WeakRef(sheet)); source.set(sheet, css); };
    P.replaceSync = function (css) { css = dot(String(css)); if (!hasBlue(css)) return sync.call(this, css); keep(this, css); return sync.call(this, dye(css)); };
    P.replace = function (css) { css = dot(String(css)); if (hasBlue(css)) keep(this, css); return later.call(this, dye(css)); };
    window.__mmDyeAll = () => {
      for (const [k, ref] of sheets) { const s = ref.deref(); if (!s) sheets.delete(k); else sync.call(s, dye(source.get(s))); }
    };
  }

  // ---------- 3. what is left ----------
  const observer = new MutationObserver(() => schedule());
  const observe = (root) => {
    roots.add(root);
    if (observed.has(root)) return;
    observed.add(root);
    observer.observe(root, { subtree: true, childList: true, attributes: true,
      attributeFilter: ['class', 'aria-pressed', 'aria-selected', 'selected', 'part', 'hidden'] });
  };
  const all = () => {
    const out = [];
    roots = new Set();                        // (lesson cards come and go with every swipe: keep only the current ones)
    const visit = (root) => {
      observe(root);
      for (const el of root.querySelectorAll('*')) {
        out.push(el);
        if (el.shadowRoot) visit(el.shadowRoot);
      }
    };
    visit(document);
    return out;
  };

  // during a pass colours change twice (ours off, read, ours on): without this, elements with a
  // colour transition would fade to blue and back
  const still = new CSSStyleSheet();
  still.replaceSync('*,*::before,*::after{transition:none!important}');
  const hold = (on) => {
    for (const r of roots) {
      const a = r.adoptedStyleSheets;
      if (on) r.adoptedStyleSheets = [...a, still];
      else if (a.includes(still)) r.adoptedStyleSheets = a.filter((x) => x !== still);
    }
  };

  function pass() {
    clearTimeout(timer);
    timer = 0;
    firstAt = 0;
    looking++;
    const t = window.__mmTheme;
    if (!t && !touched.size) return;
    const els = all();                         // (new shadow roots get observed and held too)
    hold(true);
    try { run(t, els); void document.documentElement.offsetWidth; }   // styles settle while transitions are off
    finally { hold(false); observer.takeRecords(); }
  }

  // Layers 1 and 2 leave little to do: on the agenda usually nothing at all. So when nothing on the page has
  // an inline colour of ours, first only look, a few milliseconds at a time, and never under a finger.
  // (In one go it kept the page busy for a tenth of a second, after every swipe.)
  let looking = 0;
  function look() {
    clearTimeout(timer);
    timer = 0;
    firstAt = 0;
    const t = window.__mmTheme, id = ++looking;
    if (touched.size) return pass();
    if (!t) return;
    const els = all(), writes = [];
    let i = 0;
    const some = () => {
      if (id !== looking) return;
      if (touching) return void setTimeout(some, 120);
      const until = performance.now() + 5;
      while (i < els.length && performance.now() < until) { if (els[i].isConnected) read(els[i], t, writes); i++; }
      if (i < els.length) return void setTimeout(some, 8);
      if (!writes.length) return;
      hold(true);
      try { write(writes); void document.documentElement.offsetWidth; }
      finally { hold(false); observer.takeRecords(); }
    };
    some();
  }

  function run(t, els) {
    // 1. our colours off again (keeping anything the page set itself since)
    for (const el of touched) {
      const rec = el.__mmc;
      if (rec) for (const p in rec) {
        if (el.style.getPropertyValue(p) === rec[p].v) {
          if (rec[p].pv) el.style.setProperty(p, rec[p].pv, rec[p].pp); else el.style.removeProperty(p);
        }
      }
      el.__mmc = null;
    }
    touched.clear();
    if (!t) return;
    // 2. read every element's colours (one style calculation), 3. write the new ones
    const writes = [];
    for (const el of els) read(el, t, writes);
    write(writes);
  }

  /** What is blue on el: adds el, property, new colour to writes. */
  function read(el, t, writes) {
    if (el.namespaceURI !== 'http://www.w3.org/1999/xhtml' && el.namespaceURI !== 'http://www.w3.org/2000/svg') return;
    const cs = getComputedStyle(el);
    if (cs.display === 'none') return;
    for (const p of PROPS) {
      const to = map(cs.getPropertyValue(p), t);
      if (to) writes.push(el, p, to);
    }
    // shadows and gradients: every colour in them
    for (const p of MULTI) {
      const v = cs.getPropertyValue(p);
      if (!v || v === 'none' || !/rgb|color\(/.test(v)) continue;
      let changed = false;
      const to = v.replace(/rgba?\([^)]*\)|color\(srgb[^)]*\)/g, (c) => { const m = map(c, t); if (m) { changed = true; return m; } return c; });
      if (changed) writes.push(el, p, to);
    }
  }

  function write(writes) {
    for (let i = 0; i < writes.length; i += 3) {
      const el = writes[i], p = writes[i + 1];
      const rec = (el.__mmc ||= {});
      const pv = el.style.getPropertyValue(p), pp = el.style.getPropertyPriority(p);
      el.style.setProperty(p, writes[i + 2], 'important');
      rec[p] = { v: el.style.getPropertyValue(p), pv, pp };
      touched.add(el);
    }
  }

  // when the page has been quiet for 150 ms, at the latest 1 s after the first change, and never
  // while a finger is on the screen (it would make the swipe stutter)
  let touching = false;
  const down = (e) => { touching = e.touches.length > 0; };
  for (const n of ['touchstart', 'touchend', 'touchcancel']) addEventListener(n, down, { capture: true, passive: true });
  function schedule() {
    const now = performance.now();
    if (!firstAt) firstAt = now;
    clearTimeout(timer);
    timer = setTimeout(() => { if (touching) { firstAt = 0; return schedule(); } look(); }, now - firstAt > 850 ? 0 : 150);
  }

  let last = null;
  window.__mmRecolor = () => {
    const k = JSON.stringify(window.__mmTheme ?? null);
    mapVars();
    if (k === last) return look();            // (page finished: the same colour once more)
    last = k;
    window.__mmDyeAll();
    pass();
  };
  // the components fill their shadow roots after loading: look again a few times early on
  for (const ms of [300, 1000, 2500, 5000]) setTimeout(schedule, ms);
})();
