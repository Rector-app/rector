// Rector: runs as soon as a web module page starts loading (onPageStarted).
// The native app only defines getAccessToken()/csharp() in onPageFinished, i.e. after
// every font, stylesheet and image of the page has loaded. The page's token bridge
// waits for that and gives up after 10 s, so a slow subresource delays or breaks
// loading the timetable. The functions are thin wrappers around the `bridge`
// JavaScript interface, which exists from the start, so define them right away
// (same format as HybridWebViewControl.GenerateFunctionScript; the native versions
// simply replace these later).
(() => {
  if (!location.pathname.includes('/web-in-app/') || window.__mmEarly) return;
  window.__mmEarly = true;
  const t0 = Math.round(performance.now());
  const log = (window.__mmTokenLog = [['early', t0]]);
  const define = (tries = 0) => {
    if (typeof window.bridge === 'undefined') {
      if (tries < 200) setTimeout(() => define(tries + 1), 25);
      return;
    }
    if (typeof window.csharp !== 'function') {
      window.csharp = (data) => window.bridge.invokeAction(data);
    }
    if (typeof window.getAccessToken !== 'function') {
      window.getAccessToken = (str) => {
        log.push(['ask', Math.round(performance.now())]);
        const data = window.btoa(String.fromCharCode(...new TextEncoder().encode(str)));
        window.csharp("{'action':'getAccessToken','data':'" + data + "'}");
      };
    }
    log.push(['defined', Math.round(performance.now())]);
  };
  define();
  let tokenKept = null;
  const keepToken = (tok) => {
    tokenKept = null;
    try {
      const { exp } = JSON.parse(atob(tok.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')));
      if (exp * 1000 - Date.now() > 180e3) tokenKept = { tok, until: Date.now() + 60e3 };
    } catch {}
  };
  // note when the token arrives (setAccessToken comes from the page's token-bridge.js)
  const watch = setInterval(() => {
    const set = window.setAccessToken;
    if (typeof set !== 'function' || set.__mm) return;
    clearInterval(watch);
    const wrapped = function (tok) {
      log.push([tok ? 'token' : 'null-token', Math.round(performance.now())]);
      keepToken(tok);
      return set.apply(this, arguments);
    };
    wrapped.__mm = true;
    window.setAccessToken = wrapped;
    // every single request asks for the token, through the app's main thread. The one it gave less than
    // a minute ago is still good (unless it's about to expire, or the server just refused it).
    const ask = window.requestAccessToken;
    if (typeof ask === 'function') window.requestAccessToken = function () {
      return tokenKept && Date.now() < tokenKept.until ? Promise.resolve(tokenKept.tok) : ask.apply(this, arguments);
    };
  }, 20);
  setTimeout(() => clearInterval(watch), 15000);

  // Timetable requests (…/personen/<id>/afspraken?status=1&van=…&tot=…):
  //  - status=1 leaves out cancelled lessons ("vervallen", status 4/5); until December 2026 the
  //    server still sent them. The request goes out without status (everything, cancelled lessons
  //    too: one request, as before); their ids go in window.__mmCancelled so the agenda script
  //    shows them as cancelled (red) instead of not at all.
  //  - note the start of each week's first lesson (window.__mmWeekFirst, keyed by the
  //    Monday as YYYY-MM-DD, minutes after midnight; null = no lessons) for where the
  //    timetable opens.
  // another account than last time: what the agenda kept (cached weeks, first lessons) is not yours
  try {
    const acc = window.__mmAccount || '';
    if (acc && localStorage.getItem('mm-account') !== acc) {
      if (localStorage.getItem('mm-account')) { localStorage.removeItem('mm-evcache'); localStorage.removeItem('mm-weekfirst'); localStorage.removeItem('mm-start'); }
      localStorage.setItem('mm-account', acc);
    }
  } catch {}
  const cancelled = (window.__mmCancelled ||= new Set());
  const weekFirst = (window.__mmWeekFirst ||= {});
  try { Object.assign(weekFirst, JSON.parse(localStorage.getItem('mm-weekfirst') || '{}')); } catch {}
  const ymd = (d) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  const mondayOf = (d) => { const x = new Date(d); x.setHours(0, 0, 0, 0); x.setDate(x.getDate() - ((x.getDay() + 6) % 7)); return x; };
  const isLessonsUrl = (u) => typeof u === 'string' && /\/personen\/\d+\/afspraken\?status=1&van=[^&]+&tot=/.test(u);
  function noteWeeks(url, items) {
    const q = new URL(url, location.href).searchParams;
    const van = new Date(q.get('van')), tot = new Date(q.get('tot'));
    if (isNaN(van) || isNaN(tot) || tot - van < 4.5 * 864e5) return;   // only (school)week requests
    const first = {};
    for (let m = mondayOf(van); m < tot; m.setDate(m.getDate() + 7)) {
      if (+m >= +van - 864e5) first[ymd(m)] = null;                   // weeks the request covers
    }
    for (const e of items) {
      if (e.DuurtHeleDag || e.Status === 4 || e.Status === 5) continue;
      const s = new Date(e.Start), k = ymd(mondayOf(s));
      if (!(k in first)) continue;
      const min = s.getHours() * 60 + s.getMinutes();
      if (first[k] === null || min < first[k]) first[k] = min;
    }
    Object.assign(weekFirst, first);
    try {
      const keep = Object.keys(weekFirst).sort().slice(-12);       // a few weeks is plenty
      localStorage.setItem('mm-weekfirst', JSON.stringify(Object.fromEntries(keep.map((k) => [k, weekFirst[k]]))));
    } catch {}
  }
  // the widget ("Volgende les") gets every week the agenda loads (nl.magistermod.Inject.onBridge)
  function sendLessons(url, items) {
    try {
      const q = new URL(url, location.href).searchParams;
      const from = +new Date(q.get('van')), to = +new Date(q.get('tot')), now = Date.now();
      if (isNaN(from) || isNaN(to) || to < now - 864e5 || from > now + 16 * 864e5 || !window.bridge?.invokeAction) return;
      const pick = (e) => ({ Id: e.Id, Start: e.Start, Einde: e.Einde, Status: e.Status, DuurtHeleDag: e.DuurtHeleDag,
        Omschrijving: e.Omschrijving, Lokatie: e.Lokatie, LesuurVan: e.LesuurVan, LesuurTotMet: e.LesuurTotMet,
        Vakken: (e.Vakken || []).map((v) => ({ Naam: v.Naam })),
        Docenten: (e.Docenten || []).map((d) => ({ Naam: d.Naam, Docentcode: d.Docentcode })),
        Lokalen: (e.Lokalen || []).map((l) => ({ Naam: l.Naam })) });
      window.bridge.invokeAction('mm:lessons:' + JSON.stringify({ from, to, items: items.map(pick) }));
    } catch {}
  }
  // Offline: keep the last answer to every data request (GET …/api/…, JSON) in IndexedDB
  // and use it when there is no connection or Magister's server fails (5xx), with a pill
  // "Geen verbinding · bijgewerkt … geleden". The page code itself is already kept by the
  // app's service worker (web-in-app/service-worker.js caches every GET without a token).
  const offline = (() => {
    const STORE = 'r';
    let dbp = null;
    const db = () => (dbp ||= new Promise((res, rej) => {
      const q = indexedDB.open('mm-offline', 1);
      q.onupgradeneeded = () => q.result.createObjectStore(STORE);
      q.onsuccess = () => res(q.result);
      q.onerror = () => rej(q.error);
    }));
    const run = async (mode, fn) => {
      const d = await db();
      return new Promise((res, rej) => {
        const t = d.transaction(STORE, mode);
        const r = fn(t.objectStore(STORE));
        t.oncomplete = () => res(r && r.result);
        t.onerror = () => rej(t.error);
      });
    };
    const key = (u) => { const x = new URL(u, location.href); for (const k of ['_', 'nocache', 'noCache']) x.searchParams.delete(k); x.searchParams.sort(); return x.origin + x.pathname + x.search; };
    // forget answers nobody asked for in 60 days (once per page)
    setTimeout(() => run('readwrite', (s) => {
      const old = Date.now() - 60 * 864e5;
      const c = s.openCursor();
      c.onsuccess = () => { const cur = c.result; if (!cur) return; if (!(cur.value?.t > old)) cur.delete(); cur.continue(); };
      return null;
    }).catch(() => {}), 20000);

    // answers on the screen that came from here: url -> { t: how old, at: when it was used }
    const old = new Map();
    let pill = null, since = null, why = 'offline', timer = 0;
    const ago = (t) => {
      const min = Math.floor((Date.now() - t) / 6e4);
      if (min < 1) return 'zojuist';
      if (min < 60) return `${min} min geleden`;
      if (min < 1440) return `${Math.floor(min / 60)} uur geleden`;
      const d = Math.floor(min / 1440);
      return d === 1 ? 'gisteren' : `${d} dagen geleden`;
    };
    const draw = () => {
      if (since == null) { pill?.remove(); pill = null; clearInterval(timer); timer = 0; return; }
      if (!document.body) { document.addEventListener('DOMContentLoaded', draw, { once: true }); return; }
      if (!pill) {
        pill = document.createElement('div');
        pill.setAttribute('data-mm-offline', '');
        pill.style.cssText = 'position:fixed;left:50%;bottom:calc(16px + env(safe-area-inset-bottom,0px));transform:translateX(-50%);'
          + 'z-index:2147483000;pointer-events:none;max-width:calc(100% - 32px);box-sizing:border-box;padding:8px 14px;border-radius:18px;'
          + 'font:500 13px/1.3 system-ui,sans-serif;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;box-shadow:0 2px 10px rgba(0,0,0,.25)';
      }
      const darkMode = document.body.classList.contains('dark');
      pill.style.background = darkMode ? 'rgba(236,236,240,.96)' : 'rgba(32,33,38,.94)';
      pill.style.color = darkMode ? '#15171c' : '#fff';
      pill.textContent = `${why === 'server' ? 'Magister reageert niet' : 'Geen verbinding'} · bijgewerkt ${ago(since)}`;
      if (!pill.isConnected) document.body.appendChild(pill);
      if (!timer) timer = setInterval(draw, 30000);
    };
    const count = () => { since = old.size ? Math.min(...[...old.values()].map((e) => e.t)) : null; draw(); };
    // connected again: what is on the screen is still old, so ask again (not everyone at the same moment)
    addEventListener('online', () => {
      if (!old.size) return;
      setTimeout(() => {
        old.clear(); count();
        window.__mmFresh = Date.now();
        try { document.querySelector('cal-calendar-root')?.shadowRoot?.querySelector('cal-main-page-mobile')?.requestDataRefresh(); } catch {}
      }, 300 + Math.random() * 1700);
    });
    return {
      put: (u, body, ct) => run('readwrite', (s) => s.put({ t: Date.now(), body, ct }, key(u))).catch(() => {}),
      get: (u) => run('readonly', (s) => s.get(key(u))).catch(() => null),
      used(u, t, reason) { old.set(key(u), { t, at: Date.now() }); why = reason; count(); },
      // a new answer: this one isn't old any more, nor what was asked before (weeks you swiped past)
      ok(u) {
        if (!old.size) return;
        old.delete(key(u));
        for (const [k, e] of old) if (Date.now() - e.at > 15e3) old.delete(k);
        count();
      },
    };
  })();
  const netFetch = window.fetch;
  const isData = (u, method) => method === 'GET' && /\/api\//.test(u) && !/\/(connect|oauth2?|\.well-known)\//i.test(u);
  window.fetch = function (input, init) {
    const req = input instanceof Request ? input : null;
    const raw = req ? req.url : typeof input === 'string' ? input : input instanceof URL ? input.href : null;
    const method = String(init?.method || req?.method || 'GET').toUpperCase();
    let abs = null;
    try { abs = raw && new URL(raw, location.href).href; } catch {}
    if (!abs || !isData(abs, method)) return netFetch.apply(this, arguments);
    const cached = async (reason) => {
      const hit = await offline.get(abs);
      if (!hit) return null;
      offline.used(abs, hit.t, reason);
      return new Response(hit.body, { status: 200, headers: { 'Content-Type': hit.ct || 'application/json', 'X-MM-Offline': String(hit.t) } });
    };
    if (navigator.onLine === false) {
      return cached('offline').then((r) => r || netFetch.call(this, input, init));
    }
    return netFetch.call(this, input, init).then(async (res) => {
      if (res.ok) {
        const ct = res.headers.get('Content-Type') || '';
        if (/json/i.test(ct)) res.clone().text().then((b) => { if (b.length < 4e6) offline.put(abs, b, ct); }).catch(() => {});
        offline.ok(abs);
        return res;
      }
      if (res.status === 401) tokenKept = null;
      if (res.status >= 500) return (await cached('server')) || res;
      return res;
    }, async (err) => {
      if (err?.name === 'AbortError') throw err;
      const r = await cached('offline');
      if (r) return r;
      throw err;
    });
  };

  // Timetable answers: asked for without status=1, so the cancelled lessons (status 4/5) come
  // too; mark them for the agenda script and pass the week on (first lesson, widget).
  const lessonsFetch = window.fetch;
  window.fetch = function (input, init) {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : null;
    if (!isLessonsUrl(url)) return lessonsFetch.apply(this, arguments);
    const all = url.replace(/([?&])status=1&/, '$1');
    return lessonsFetch.call(this, all, init).then(async (res) => {
      if (!res.ok) return res;
      try {
        const data = await res.clone().json();
        if (!Array.isArray(data?.Items)) return res;
        for (const e of data.Items) if (e.Status === 4 || e.Status === 5) cancelled.add(e.Id); else cancelled.delete(e.Id);   // (put back again)
        noteWeeks(url, data.Items);
        if (!res.headers.get('X-MM-Offline')) sendLessons(url, data.Items);   // an old answer: the widget may know better
      } catch {}
      return res;
    });
  };

  // Magister answers "429 Too Many Requests" when the agenda asks too much in a short time
  // (swiping fast through weeks: every swipe reloads all three loaded weeks). So:
  //  - timetable answers are kept for 45 s and identical requests share one answer (the
  //    refresh buttons skip that: window.__mmFresh); anything that changes data clears it
  //  - in a burst a new request waits a moment, so weeks swiped past are never asked
  //  - after a 429 every request waits and is tried again, with a pill showing that it's
  //    loading, instead of failing with a popup for every day/week
  //  - identical popups shortly after each other are shown once
  const calm = (() => {
    const TTL = 45e3, BURST_GAP = 600, BURST_HOLD = 180, MAX_WAIT = 40e3;
    const cache = new Map();                 // url -> { at, p: Promise<record>, ctl, users }
    let groupAt = 0, groupWaits = false, coolUntil = 0, backoff = 0, waiting = 0, pill = null;
    const sleepFor = (ms, signal) => new Promise((res, rej) => {
      if (signal?.aborted) return rej(new DOMException('Aborted', 'AbortError'));
      const t = setTimeout(() => { signal?.removeEventListener('abort', ab); res(); }, ms);
      const ab = () => { clearTimeout(t); rej(new DOMException('Aborted', 'AbortError')); };
      signal?.addEventListener('abort', ab, { once: true });
    });
    const drawPill = () => {
      if (!document.body) return;
      if (!waiting) { pill?.remove(); pill = null; return; }
      if (!pill) {
        pill = document.createElement('div');
        pill.setAttribute('data-mm-busy', '');
        pill.style.cssText = 'position:fixed;left:50%;bottom:calc(16px + env(safe-area-inset-bottom,0px));transform:translateX(-50%);'
          + 'z-index:2147483001;pointer-events:none;display:flex;align-items:center;gap:9px;padding:8px 14px 8px 11px;border-radius:18px;'
          + 'font:500 13px/1.3 system-ui,sans-serif;white-space:nowrap;box-shadow:0 2px 10px rgba(0,0,0,.25)';
        pill.innerHTML = '<span style="width:14px;height:14px;border-radius:50%;border:2px solid currentColor;border-right-color:transparent;'
          + 'box-sizing:border-box;animation:mm-busy-spin .8s linear infinite"></span><span>Magister is even druk · laden…</span>'
          + '<style>@keyframes mm-busy-spin{to{transform:rotate(360deg)}}</style>';
      }
      const dark = document.body.classList.contains('dark');
      pill.style.background = dark ? 'rgba(236,236,240,.96)' : 'rgba(32,33,38,.94)';
      pill.style.color = dark ? '#15171c' : '#fff';
      if (!pill.isConnected) document.body.appendChild(pill);
    };
    const busy = (d) => { waiting += d; drawPill(); };
    // one network request, tried again after a 429 until MAX_WAIT
    async function send(inner, self, url, init, signal) {
      const t0 = Date.now();
      let counted = false;
      try {
        for (;;) {
          const wait = coolUntil - Date.now();
          if (wait > 0) {
            if (!counted) { counted = true; busy(1); }
            await sleepFor(wait, signal);
            continue;
          }
          const res = await inner.call(self, url, { ...init, signal });
          if (res.status !== 429) { if (res.ok) backoff = 0; return res; }
          const ra = parseFloat(res.headers.get('Retry-After'));
          backoff = Math.min(backoff ? backoff * 2 : 2000, 16000);
          const pause = ra > 0 ? Math.min(ra * 1000, 30e3) : backoff;
          if (Date.now() + pause - t0 > MAX_WAIT) return res;
          coolUntil = Math.max(coolUntil, Date.now() + pause);
          window.__mmLog?.push?.({ s: '429', pause });
        }
      } finally {
        if (counted) busy(-1);
      }
    }
    const cacheable = (u) => /\/api\/personen\/\d+\/(afspraken|absenties)\?/.test(u) || /\/api\/user\/[^/]+\/(additional-appointments|features)/.test(u);
    const record = async (res) => ({ status: res.status, statusText: res.statusText, headers: [...res.headers], body: await res.text() });
    const toResponse = (r) => new Response(r.body, { status: r.status, statusText: r.statusText, headers: r.headers });
    function shared(inner, self, url, init) {
      const signal = init?.signal;
      const fresh = Date.now() - (window.__mmFresh || 0) < 4000;
      let e = cache.get(url);
      if (e && (fresh && e.at < window.__mmFresh || Date.now() - e.at > TTL)) { cache.delete(url); e = null; }
      if (!e) {
        const ctl = new AbortController();
        e = { at: Date.now(), ctl, users: 0, done: false };
        e.p = (async () => {
          // the agenda asks lessons and absences at the same moment: they go (or wait) together
          const now = Date.now();
          if (now - groupAt > 50) { groupWaits = now - groupAt < BURST_GAP; groupAt = now; }
          if (groupWaits) await sleepFor(BURST_HOLD, ctl.signal);
          const res = await send(inner, self, url, { ...init, signal: undefined }, ctl.signal);
          return record(res);
        })();
        e.p.then((r) => { e.done = true; e.at = Date.now(); if ((r.status < 200 || r.status >= 300 || r.headers.some(([h]) => h.toLowerCase() === 'x-mm-offline')) && cache.get(url) === e) cache.delete(url); },
          () => { if (cache.get(url) === e) cache.delete(url); });
        cache.set(url, e);
      }
      const entry = e;
      entry.users++;
      return new Promise((resolve, reject) => {
        let settled = false;
        const leave = () => { if (--entry.users <= 0 && !entry.done) { entry.ctl.abort(); if (cache.get(url) === entry) cache.delete(url); } };
        const onAbort = () => { if (settled) return; settled = true; leave(); reject(new DOMException('Aborted', 'AbortError')); };
        if (signal?.aborted) return onAbort();
        signal?.addEventListener('abort', onAbort, { once: true });
        entry.p.then((r) => { if (settled) return; settled = true; entry.users--; signal?.removeEventListener('abort', onAbort); resolve(toResponse(r)); },
          (err) => { if (settled) return; settled = true; entry.users--; signal?.removeEventListener('abort', onAbort); reject(err); });
      });
    }
    const inner = window.fetch;
    window.fetch = function (input, init) {
      const req = input instanceof Request ? input : null;
      const raw = req ? req.url : typeof input === 'string' ? input : input instanceof URL ? input.href : null;
      const method = String(init?.method || req?.method || 'GET').toUpperCase();
      let abs = null;
      try { abs = raw && new URL(raw, location.href).href; } catch {}
      if (!abs) return inner.apply(this, arguments);
      if (method !== 'GET') { cache.clear(); return inner.apply(this, arguments); }   // data changes
      if (req || !isData(abs, method)) return inner.apply(this, arguments);
      if (cacheable(abs)) return shared(inner, this, abs, init);
      return send(inner, this, abs, init, init?.signal);
    };

    // popups: the same text again within 10 s is not shown; the 429 one reads better
    const shown = new Map();
    document.addEventListener('snack-bar-show', (ev) => {
      const d = ev.detail;
      if (!d || typeof d.message !== 'string') return;
      if (/te veel aanvragen|too many requests/i.test(d.message)) d.message = 'Magister is even te druk. Probeer het over een halve minuut opnieuw.';
      const now = Date.now(), last = shown.get(d.message);
      if (last && now - last < 10e3) {
        ev.stopImmediatePropagation();
        try { d.hideResultCallback?.({ action: 'dismiss' }); } catch {}
        return;
      }
      shown.set(d.message, now);
    }, true);
    return { clear: () => cache.clear() };
  })();
  window.__mmCalm = calm;

  // Quick start: before the agenda shows anything it asks, one after the other, where the
  // school's server is, who you are and which view you use (host-meta, account, instellingen).
  // On a slow evening that takes many seconds, while the lessons themselves are in the cache.
  // Those answers hardly ever change: the first time a page asks, it gets the last known one
  // at once, and the real answer is fetched a moment later for the next time. Only for the
  // same account, at most 14 days old.
  const quick = (() => {
    const KEY = 'mm-start', MAX = 14 * 864e5, acc = window.__mmAccount || '';
    const KINDS = [/\/\.well-known\/host-meta\.json$/, /\/api\/account$/, /\/api\/m6\/applicatietoegang$/, /\/api\/schoolconfiguratie$/,
      /\/api\/m6\/personen\/\d+\/instellingen\/mobiel$/, /\/api\/user\/[^/]+\/features$/];
    let all = null;
    const load = () => {
      if (all) return all;
      try { const o = JSON.parse(localStorage.getItem(KEY) || '{}'); all = o.acc === acc ? o.items || {} : {}; } catch { all = {}; }
      return all;
    };
    const save = () => { try { localStorage.setItem(KEY, JSON.stringify({ acc, items: all })); } catch {} };
    const given = new Set();
    return {
      key(u) {
        if (!acc) return null;
        const x = new URL(u, location.href);
        return KINDS.some((k) => k.test(x.pathname)) ? x.origin + x.pathname : null;
      },
      // the last known answer, once per page (asked again, the page wants a new one)
      take(k) {
        if (given.has(k)) return null;
        given.add(k);
        const e = load()[k];
        return e && Date.now() - e.at < MAX ? new Response(e.body, { status: 200, headers: { 'Content-Type': 'application/json' } }) : null;
      },
      keep(k, body) {
        try { JSON.parse(body); } catch { return; }
        if (body.length > 2e5) return;
        load()[k] = { at: Date.now(), body };
        save();
      },
      drop(k) { if (load()[k]) { delete all[k]; save(); } },
    };
  })();
  const slowFetch = window.fetch;
  window.fetch = function (input, init) {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : null;
    const method = String(init?.method || 'GET').toUpperCase();
    let k = null;
    try { k = url && quick.key(url); } catch {}
    if (!k) return slowFetch.apply(this, arguments);
    if (method !== 'GET') {
      // another view chosen (Lijst/Dag): that is the answer from now on
      return slowFetch.apply(this, arguments).then((res) => {
        if (res.ok && method === 'POST' && typeof init?.body === 'string') quick.keep(k, `{"items":[${init.body}]}`); else quick.drop(k);
        return res;
      });
    }
    const ask = (i) => slowFetch.call(this, input, i).then((res) => {
      if (res.ok && !res.headers.get('X-MM-Offline')) res.clone().text().then((b) => quick.keep(k, b)).catch(() => {});
      else if (res.status === 401 || res.status === 403 || res.status === 404) quick.drop(k);
      return res;
    });
    const known = quick.take(k);
    if (!known) return ask(init);
    setTimeout(() => ask({ ...init, signal: undefined }).catch(() => {}), 4000);
    return Promise.resolve(known);
  };

  // Android back (nl.magistermod.BackHandler asks this first): close the topmost open
  // dialog/popover and report true, or report false so the app handles back as usual.
  window.__mmBack = () => {
    const open = [];
    const walk = (root) => {
      for (const el of root.querySelectorAll('*')) {
        if (el.dialog instanceof HTMLDialogElement && el.dialog.open) open.push(el);       // sl-dialog & co
        else if (el instanceof HTMLDialogElement && el.open && !(el.getRootNode().host?.dialog === el)) open.push(el);
        else if (el.popover != null && el.matches(':popover-open')) open.push(el);
        if (el.shadowRoot) walk(el.shadowRoot);
      }
    };
    walk(document);
    const top = open[open.length - 1];
    if (!top) return false;
    if (top.dialog) {
      if (top.disableCancel) {
        // Escape is switched off (e.g. "Nieuwe afspraak inplannen"); if it has a close
        // button, back does what that button does. Otherwise it may not be dismissed.
        if (top.closeButton && typeof top.close === 'function') top.close();
      } else {
        // same as pressing Escape: their own close animation
        top.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', bubbles: true, composed: true, cancelable: true }));
      }
    } else if (top instanceof HTMLDialogElement) {
      top.requestClose ? top.requestClose() : top.close();
    } else {
      top.hidePopover();
    }
    return true;
  };
})();
