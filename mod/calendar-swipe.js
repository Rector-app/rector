// Magister Mod: agenda tweaks for the calendar web component (cal-main-page-mobile).
//  - day timetable and week strip both follow the finger and commit as soon as the
//    release animation ends (no waiting for the browser's scrollend); a new swipe
//    during that animation finishes it instantly, so fast repeated swipes work
//  - while swiping days, the blue selected-day box in the week strip slides along,
//    and the strip slides to the next/previous week when crossing Sun/Mon
//  - the view button is a three-position switch (Lijst / Dag / Schoolweek);
//    view changes cross-fade
//  - Schoolweek: Dag view with Mon-Fri periods, a sticky day header, week swipes (on the
//    timetable or on the strip: both move together)
//  - the strip pulled down to a month: always five weeks high; the weeks and the box around
//    the selected day/week move up and down with the timetable
//  - "today" button is a house with the day of the month in it
//  - the timetable no longer jumps to the current time: it opens once (see below)
//    and keeps its scroll position when changing day/week
//  - no feedback button or feedback popup
//  - list view: the red "now" line moves through the current lesson
//  - pages only reload when their period really changes, and a page that gets the
//    period its neighbour already shows takes over its lessons (no blank flash)
//  - lessons you're absent from with leave are orange; cancelled lessons are shown in
//    red instead of left out (early.js fetches them)
//  - the timetable opens a quarter of an hour before the week's first lesson
//  - school week: today's column is tinted blue; leaving it for Dag/Lijst goes back to
//    the weekday you had before, in the week you were looking at (after the today
//    button: today); tapping a day in the
//    week strip opens that day
//  - instant agenda: weeks seen before are shown from a cache right away, while the
//    refresh button (next to the view switch) spins until the fresh data is in
//  - a light haptic tick when switching views
//  - list view: pull down at the top to refresh
(() => {
  if (window.__mmCalendarSwipe) return;
  window.__mmCalendarSwipe = true;

  const DIR_SLOP = 6;          // px before deciding horizontal vs vertical
  const COMMIT_FRAC = 0.22;    // fraction of width that commits on release
  const FLING_V = 0.25;        // px/ms flick speed that commits on release
  const MIN_FLING_DIST = 10;   // px
  const FLICK_MIN_DIST = 14;   // px; flick that ended before any direction lock
  const MAX_ANIM = 260, MIN_ANIM = 110; // ms
  const FADE_OUT_MS = 110, FADE_IN_MS = 180;
  const VS_W = 30, VS_MS = 220;          // view switch segment width / knob animation
  const WEEK_KEY = 'mm-schoolweek';
  const STRIP_MS = 260;          // week strip 7 <-> 5 day animation
  const WEEK_FONT_PX = 12;       // lesson card text size in school week view
  const PULL_SIZE_PX = 38;       // list view pull-to-refresh button

  const HOUSE_SVG = "data:image/svg+xml," + encodeURIComponent(
    "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'>" +
    "<path d='M12 1.6 22.4 10.5a.95.95 0 0 1-.62 1.67H20.6v9.2A1.6 1.6 0 0 1 19 23H5a1.6 1.6 0 0 1-1.6-1.6v-9.2H2.22a.95.95 0 0 1-.62-1.67Z' " +
    "fill='#000' stroke='#000' stroke-width='1.2' stroke-linejoin='round'/></svg>");

  const sheet = (css) => { const s = new CSSStyleSheet(); s.replaceSync(css); return s; };
  // page-wide colours (inherited into the components); the app's dark mode is body.dark.
  // The calendar's dark orange came out brownish red; use a lighter, yellower one there.
  document.adoptedStyleSheets = [...document.adoptedStyleSheets, sheet(`
    body {
      --mm-leave-bg: var(--sl-color-background-accent-orange-subtle, #ffe8cc);
      --mm-leave-title: var(--sl-color-foreground-accent-orange-bold, #a34f00);
      --mm-leave-mark: var(--sl-color-background-accent-orange-bold, #f57c00);
      --mm-leave-bg2: color-mix(in srgb, #f57c00 26%, #fff);
      --mm-leave-on-mark: var(--sl-color-foreground-accent-orange-onBold, #fff);
      --mm-tint: 7%;  --mm-tint-edge: 16%;  --mm-page: #fff;   /* the calendar's own light background is a pale blue */
      /* the strip beside a lesson: Magister's is its darkest blue, in most colours nearly black */
      --mm-bar: color-mix(in srgb, var(--sl-color-palette-blue-400, #1f97f9) 62%, #c4c8ce);
      --mm-x1: #ffd3cf;  --mm-x2: #ffbdb6;  --mm-x-mark: #e53935;  --mm-x-text: #b3141b;
    }
    body.dark {
      /* the timetable: #3d3d3d is rather light next to the rest of the app (--mm-dark: "Echt zwart") */
      --sl-elevation-surface-raised-default: var(--mm-dark, #202024) !important;
      --cal-grid-border-color: #3c3c42;
      --mm-tint: 11%;  --mm-tint-edge: 24%;  --mm-page: var(--mm-dark-card, #1a1a1d);
      --mm-bar: var(--sl-color-palette-blue-600, #97cffc);
      --mm-x1: #5c1a1c;  --mm-x2: #6f2124;  --mm-x-mark: #ff5a4f;  --mm-x-text: #ffb3ab;
      --mm-leave-bg: #4a3113;
      --mm-leave-bg2: #5d3e18;
      --mm-leave-title: #ffc47a;
      --mm-leave-mark: #ffa94d;
      --mm-leave-on-mark: #241505;
    }
  `)];
  // added to every lesson card (cal-calendar-event); only active in school week view
  const EVENT_CSS = sheet(`
    :host-context([mm-week]) { font-size: ${WEEK_FONT_PX}px; }
    :host-context([mm-week]) .time-slot { display: none !important; }
    /* the start/end time: the time column on the left already shows it */
    :host-context([mm-week]) .time,
    :host-context([mm-week]) .time-location > span:first-of-type,
    :host-context([mm-week]) .time-slot-topic-time > strong + span { display: none !important; }
    /* the time is hidden, so no bullet in front of the classroom */
    :host-context([mm-week]) .time-location span + span::before { content: none !important; }

    /* fitting short lessons (fitCard): tighter margins, tighter lines, smaller text */
    .event { font-size: calc(var(--mm-k, 1) * 1em); }
    :host([mm-pad]) .event { margin: 0 2px !important; padding: 2px 3px 0 10px !important; }
    :host([mm-pad]) .icons { column-gap: 3px !important; }
    :host([mm-tight]) .event { line-height: 1.2 !important; }
    /* icons on a line of their own, under the lesson's information (fitCard: __mmIconRow) */
    :host-context([mm-week]) .event > .icons { justify-content: flex-start !important; margin-left: 0 !important; }
    .mm-meas { position: absolute; left: 0; top: 0; visibility: hidden; pointer-events: none; white-space: nowrap; }

    /* absent with leave (geoorloofd afwezig): orange, with the stripes of a cancelled lesson */
    :host([mm-leave]) .event:not(.selected) {
      --cal-bg-color: var(--mm-leave-bg);
      --cal-border-color: var(--cal-bg-color);
      --cal-text-title-color: var(--mm-leave-title);
      --cal-indicator-bg-color: var(--mm-leave-mark);
      --cal-indicator-border: 1px solid var(--cal-indicator-bg-color);
    }
    :host([mm-leave]) .event.selected {
      --cal-bg-color: var(--mm-leave-mark);
      --cal-border-color: var(--cal-bg-color);
      --cal-text-color: var(--mm-leave-on-mark);
      --cal-text-title-color: var(--cal-text-color);
      --cal-indicator-bg-color: var(--cal-bg-color);
    }
    /* those colours are see-through: lay them over the timetable's background, or the
       hour lines show through */
    :host([mm-leave]) .event:not(.selected) {
      background: repeating-linear-gradient(135deg, var(--mm-leave-bg) 0 7px, var(--mm-leave-bg2) 7px 14px),
                  var(--cal-background-color, var(--sl-elevation-surface-base-default, #fff)) !important;
    }
    :host([mm-leave]) .event.selected, .event.cancelled {
      background: linear-gradient(var(--cal-bg-color), var(--cal-bg-color)),
                  var(--cal-background-color, var(--sl-elevation-surface-base-default, #fff)) !important;
    }
    :host(:not([mm-leave])) { --mm-ink: var(--sl-color-palette-blue-600); --cal-indicator-bg-color: var(--mm-bar); }
    .event.personal, .event.choice { --mm-ink: var(--cal-indicator-bg-color); }
    /* ordinary lessons: only a light tint of their own colour (the bar keeps the full colour), so
       cancelled lessons and leave stand out (--mm-tint: stronger in dark mode) */
    :host(:not([mm-leave])) .event:not(.cancelled):not(.selected) {
      --mm-surface: var(--mm-page, var(--cal-background-color, var(--sl-elevation-surface-base-default, #fff)));
      --cal-bg-color: color-mix(in srgb, var(--mm-ink, #1f97f9) var(--mm-tint, 7%), var(--mm-surface));
      --cal-border-color: color-mix(in srgb, var(--mm-ink, #1f97f9) var(--mm-tint-edge, 16%), var(--mm-surface));
    }
    /* cancelled (vervallen): bright red with stripes, never like a lesson in your colour (also
       when that colour is red or pink) */
    .event.cancelled {
      --cal-bg-color: var(--mm-x1, #ffd3cf);
      --cal-border-color: var(--mm-x-mark, #e53935);
      --cal-text-color: var(--mm-x-text, #b3141b);
      --cal-text-title-color: var(--cal-text-color);
      --cal-indicator-bg-color: var(--mm-x-mark, #e53935);
      --cal-indicator-border: 1px solid var(--cal-indicator-bg-color);
    }
    .event.cancelled:not(.selected) {
      background: repeating-linear-gradient(135deg, var(--mm-x1, #ffd3cf) 0 7px, var(--mm-x2, #ffbdb6) 7px 14px) !important;
    }
  `);
  // added to every timetable page: today's column in school week view
  const OV_CSS = sheet(`
    :host-context([mm-week]) .calendar-grid .day-column[mm-today] {
      background-color: color-mix(in srgb, var(--sl-color-background-accent-blue-bold, #1f97f9) 5%, transparent);
    }
  `);
  const MAIN_CSS = sheet(`
    .event-horizontal-scroller { scroll-snap-type: none !important; overflow-x: hidden !important; touch-action: pan-y !important; }
    .event-view { touch-action: pan-y; }
    .horizontal-scroller { scroll-snap-type: none !important; overflow-x: hidden !important; touch-action: none !important;
                           position: relative; z-index: 1; }
    .mm-ind { position: absolute; left: 0; top: 0; z-index: 0; pointer-events: none; display: none; will-change: transform; }
    :host([mm-drag]) .mm-ind { display: block; }
    /* the same for the five days of a school week (month view) */
    .mm-ind5 { position: absolute; left: 0; top: 0; z-index: 0; pointer-events: none; display: none; will-change: transform; }
    .mm-ind5 i { position: absolute; top: 0; }
    :host([mm-drag][mm-week]) .mm-ind { display: none; }
    :host([mm-drag][mm-week]) .mm-ind5 { display: block; }

    /* no feedback button / "what do you think of the new agenda" popup */
    #open-feedback-button, .open-feedback, dna-feedback, .view-hint { display: none !important; }

    /* the view button is replaced by a three-position switch; their menu is only used invisibly */
    #choose-view-button, .menu-container { display: none !important; }
    .mm-vs { position: relative; display: inline-flex; align-items: center; vertical-align: middle;
             height: 32px; padding: 3px; box-sizing: border-box; margin-right: 6px; border-radius: 16px;
             background: color-mix(in srgb, var(--dna-shell-color, #fff) 18%, transparent);
             touch-action: none; user-select: none; -webkit-tap-highlight-color: transparent; }
    .mm-vs button { all: unset; position: relative; z-index: 1; display: grid; place-items: center;
                    width: ${VS_W}px; height: 26px; color: var(--dna-shell-color, #fff); opacity: 0.7;
                    transition: color ${VS_MS}ms ease, opacity ${VS_MS}ms ease; }
    .mm-vs button.on { opacity: 1; color: hsl(var(--dna-primary-hue), var(--dna-primary-sat), 15%); }
    .mm-vs svg { width: 16px; height: 16px; display: block; }
    .mm-vs-knob { position: absolute; top: 3px; left: 3px; width: ${VS_W}px; height: 26px; border-radius: 13px;
                  background: var(--dna-shell-color, #fff); box-shadow: 0 1px 3px rgba(0, 0, 0, 0.3);
                  transition: transform ${VS_MS}ms cubic-bezier(0.3, 0.7, 0.4, 1); }
    .mm-vs.dragging .mm-vs-knob { transition: none; }

    /* refresh button; spins while the timetable shows cached data / reloads */
    .mm-refresh { all: unset; display: inline-grid; place-items: center; vertical-align: middle;
                  width: 30px; height: 32px; margin-right: 12px; color: var(--dna-shell-color, #fff);
                  -webkit-tap-highlight-color: transparent; }
    .mm-refresh svg { width: 18px; height: 18px; display: block; }
    .mm-refresh.spin svg { animation: mm-spin 0.85s linear infinite; }
    .mm-refresh:active { opacity: 0.6; }
    @keyframes mm-spin { to { transform: rotate(360deg); } }

    /* list view pull-to-refresh: a round button that comes down from the top */
    .mm-pull { position: fixed; left: 50%; top: 0; z-index: 20; width: ${PULL_SIZE_PX}px; height: ${PULL_SIZE_PX}px;
               border-radius: 50%; display: grid; place-items: center; pointer-events: none; opacity: 0;
               background: var(--sl-elevation-surface-raised-default, #fff); color: var(--sl-color-foreground-secondary-plain, #888);
               box-shadow: 0 2px 6px rgba(0, 0, 0, 0.25); }
    .mm-pull svg { width: 20px; height: 20px; display: block; }
    .mm-pull.ready { color: hsl(var(--dna-primary-hue, 207), var(--dna-primary-sat, 95%), 54%); }
    .mm-pull.spin svg { animation: mm-spin 0.85s linear infinite; }

    /* the month, its dot and the buttons stay on one line (large text) */
    dna-page-header { white-space: nowrap; }
    dna-page-header sl-button-bar { flex-wrap: nowrap !important; }
    @media (max-width: 430px) {
      dna-page-header .today-button::part(button) { padding-inline: 6px !important; }
      .mm-refresh { margin-right: 8px; }
    }

    /* today button: house with the day number in it */
    dna-page-header .today-number {
      position: relative; isolation: isolate;
      width: 1.75rem !important; height: 1.75rem !important;
      background: none !important; border-radius: 0 !important;
      align-items: flex-end !important; padding-bottom: 2px;
      font-size: 0.68rem !important; line-height: 1 !important;
    }
    dna-page-header .today-number::before {
      content: ""; position: absolute; inset: 0; z-index: -1;
      background: var(--dna-shell-color, #fff);
      -webkit-mask: url("${HOUSE_SVG}") center / contain no-repeat;
      mask: url("${HOUSE_SVG}") center / contain no-repeat;
    }
  `);
  const MV_CSS = sheet(`
    dna-button { --_transition: 0s linear !important; }
    :host([mm-drag]) dna-button.selected { background: transparent !important; color: var(--_day-color) !important; box-shadow: none !important; }
    :host([mm-drag]) dna-button.selected.today { color: var(--_today-color) !important; box-shadow: 0 0 0 1px inset var(--_today-color) !important; border-radius: var(--_today-radius) !important; }
    :host([mm-drag]) dna-button[mm-hl] { color: var(--_selected-color) !important; }
    /* the box is over it: as when it's selected (today's thin ring moves along on the box itself) */
    :host([mm-drag]) dna-button[mm-hl].today, :host([mm-drag]) dna-button[mm-hl].selected.today {
      color: var(--_selected-color) !important; box-shadow: none !important; border-radius: var(--_selected-radius) !important; }
    :host([mm-week]:not([mm-drag])) tr:has(dna-button.selected) td:nth-child(n+2):nth-child(-n+6) dna-button,
    /* the strip closed: every page is one week. The week that slides in brings its boxes along, so nothing
       has to jump to its place afterwards */
    :host([mm-week]:not([mm-month])) tbody td:nth-child(n+2):nth-child(-n+6) dna-button,
    :host([mm-week]:not([mm-drag])) dna-button.selected {
      background: color-mix(in srgb, var(--_selected-bg) 32%, transparent) !important;
      color: var(--_day-color) !important; border-radius: var(--_selected-radius) !important; }
    /* the week number is as wide as the timetable's column with the times, in every view, and its line
       lies exactly above the one of the timetable (the left border of the first day) */
    table { table-layout: fixed; }
    th, td { inline-size: auto !important; }
    .week-number { inline-size: var(--mm-wk-w, var(--_week-number-width)) !important; }
    th.week-number::before { inset-inline: auto -1px !important; }
    :host([mm-week]) th:nth-child(n+7), :host([mm-week]) td:nth-child(n+7) { display: none; }
    :host([mm-week]) dna-button.selected.today { color: var(--_today-color) !important; box-shadow: 0 0 0 1px inset var(--_today-color) !important; }
    /* a month: a window of five weeks on a longer list (placeMonths) */
    :host([mm-month]) { block-size: var(--mm-mh) !important; overflow: hidden !important; align-items: flex-start;
      --_day-different-month-color: color-mix(in srgb, var(--_day-color) 38%, transparent); }
  `);
  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));
  const lerp = (a, b, t) => a + (b - a) * t;
  const ease = (t) => 1 - Math.pow(1 - t, 3);
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  const day0 = (d) => { const x = new Date(d); x.setHours(0, 0, 0, 0); return x; };
  const addDays = (d, n) => { const x = new Date(d); x.setDate(x.getDate() + n); return x; };
  const mondayOf = (d) => addDays(day0(d), -((new Date(d).getDay() + 6) % 7));
  const ymd = (d) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  const MONTH_ROWS = 5;                                       // weeks shown when the strip is pulled down
  const weekNo = (d) => Math.round((mondayOf(d) - new Date(1970, 0, 5)) / 6048e5);   // weeks in one long row
  const weekDate = (n) => addDays(new Date(1970, 0, 5), n * 7);
  const firstOf = (d, n = 0) => new Date(d.getFullYear(), d.getMonth() + n, 1);
  const monthNo = (d) => d.getFullYear() * 12 + d.getMonth();
  const touchOf = (list, id) => { for (const t of list) if (t.identifier === id) return t; return null; };
  // The 3-page scrollers: a page is often a fraction of a pixel wider than clientWidth
  // (485.39 vs 485; exactly 1080 screen pixels). Everything (our swipes, Magister's own
  // re-centring) rests on the real page boundary, or the timetable shifts a pixel after a swipe.
  const pageW = (sc) => {
    const W = sc.clientWidth;
    for (const k of sc.children) { const w = k.getBoundingClientRect().width; if (w > W * 0.9 && w < W * 1.1) return w; }
    return W;
  };
  const isPager = (el) => el?.classList?.contains('event-horizontal-scroller') || el?.classList?.contains('horizontal-scroller');
  {
    const origScrollTo = Element.prototype.scrollTo;
    Element.prototype.scrollTo = function (a, b) {
      // (their own way back to the middle page left the week strip on its first page for a frame)
      if (isPager(this) && a && typeof a === 'object' && a.left === this.clientWidth) { this.scrollLeft = pageW(this); return; }
      return origScrollTo.call(this, a, b);
    };
  }
  const log = (o) => { const l = (window.__mmLog ||= []); l.push({ at: Math.round(performance.now()), ...o }); if (l.length > 150) l.shift(); };

  function findMain() {
    return document.querySelector('cal-calendar-root')?.shadowRoot?.querySelector('cal-main-page-mobile');
  }

  function findDescriptor(obj, prop) {
    for (let p = Object.getPrototypeOf(obj); p; p = Object.getPrototypeOf(p)) {
      const d = Object.getOwnPropertyDescriptor(p, prop);
      if (d) return d;
    }
    return null;
  }

  // Replace a Lit reactive property's setter on this instance only.
  function interceptProperty(obj, prop, makeSetter) {
    const d = findDescriptor(obj, prop);
    if (!d?.get || !d?.set) return;
    const get = () => d.get.call(obj), set = (v) => d.set.call(obj, v);
    Object.defineProperty(obj, prop, { configurable: true, enumerable: d.enumerable, get, set: makeSetter(get, set) });
  }

  // Magister's timetable smooth-scrolls on every period change (each swipe), to the
  // current time on today. Replace it: the first time a page has lessons to show,
  // scroll to half an hour before the first lesson of the week (the main page's
  // __mmOpenHour), never again after that.
  function patchOverviewScroll(proto) {
    if (!proto || proto.__mmScroll) return;
    proto.__mmScroll = true;
    proto.scrollToTimeOfDay = function () {
      if (!this.autoScroll || this.__mmScrolled || this.__mmScrolling) return;
      const grid = this.shadowRoot?.querySelector('.calendar-grid');
      if (!grid) return;
      this.__mmScrolling = true;
      const hourP = findMain()?.__mmOpenHour?.() ?? Promise.resolve(7.5);
      hourP.then((h) => {
        const go = () => {
          if (!grid.isConnected || !grid.clientHeight) return false;
          const hour = parseFloat(getComputedStyle(grid).getPropertyValue('--hour-height')) || 94;
          const early = this.__mmEarlyTop;           // where openEarly put it: moved by you since? then leave it
          if (early == null || Math.abs(grid.scrollTop - early) < 2) grid.scrollTop = h * hour;
          this.__mmScrolled = true;
          return true;
        };
        requestAnimationFrame(() => {
          if (!go()) setTimeout(() => { go(); this.__mmScrolling = false; }, 300);
          else this.__mmScrolling = false;
        });
      });
    };
  }

  // Until the lessons are in, that is midnight: start where it will open (the week's first lesson
  // when known, else where it opened last time), so nothing jumps.
  function openEarly(ov) {
    if (!ov.autoScroll || ov.__mmScrolled || ov.__mmEarlyTop != null) return;
    const grid = ov.shadowRoot?.querySelector('.calendar-grid'), h = findMain()?.__mmGuessHour?.();
    if (h == null || !grid?.clientHeight) return;
    const hour = parseFloat(getComputedStyle(grid).getPropertyValue('--hour-height')) || 94;
    grid.scrollTop = h * hour;
    if (grid.scrollTop > 0) ov.__mmEarlyTop = grid.scrollTop;
  }

  // School week: tint today's column. The columns are the page's days in order.
  function markToday(ov) {
    const cols = ov.shadowRoot?.querySelectorAll('.calendar-grid .day-column');
    if (!cols?.length || !ov.period?.start) return;
    const idx = Math.round((day0(new Date()) - day0(ov.period.start)) / 864e5);
    cols.forEach((c, i) => { if (c.hasAttribute('mm-today') !== (i === idx)) c.toggleAttribute('mm-today', i === idx); });
  }
  function patchToday(proto) {
    if (!Object.prototype.hasOwnProperty.call(proto, '__mmToday')) {
      proto.__mmToday = true;
      const orig = proto.updated;
      proto.updated = function (changed) { orig?.call(this, changed); markToday(this); openEarly(this); findMain()?.__mmColumn?.(); };
    }
  }
  function patchOverview(ov) {
    const r = ov.shadowRoot;
    if (r && !r.adoptedStyleSheets.includes(OV_CSS)) r.adoptedStyleSheets = [...r.adoptedStyleSheets, OV_CSS];
    patchToday(Object.getPrototypeOf(ov));
    markToday(ov);
    openEarly(ov);
  }

  // Abbreviations (school week view): subject "SK", teacher "DOEJ". nl.magistermod.Abbr
  // makes them (and keeps your own ones from Instellingen -> Afkortingen); the app puts
  // the table in window.__mmAbbr = {s: {name: abbr}, t: {...}} and sends a new one
  // (window.__mmAbbrIn) when it changes or when we ask about names it didn't have.
  const abbrWant = { s: new Set(), t: new Set() };
  let abbrTimer = 0;
  function abbr(kind, name) {
    if (!name) return null;
    const v = window.__mmAbbr?.[kind]?.[name];
    if (v) return v;
    if (!abbrWant[kind].has(name)) {
      abbrWant[kind].add(name);
      clearTimeout(abbrTimer);
      abbrTimer = setTimeout(() => {
        try { window.bridge?.invokeAction('mm:abbr:' + JSON.stringify({ s: [...abbrWant.s], t: [...abbrWant.t] })); } catch {}
      }, 120);
    }
    return null;
  }
  function refreshCards() {
    const sr = findMain()?.shadowRoot;
    for (const ov of sr?.querySelectorAll('.event-view') ?? []) {
      for (const c of ov.shadowRoot?.querySelectorAll('cal-calendar-event') ?? []) c.requestUpdate();
    }
  }
  window.__mmAbbrIn = (map) => {
    window.__mmAbbr = map;
    abbrWant.s.clear(); abbrWant.t.clear();
    refreshCards();
  };
  const capFirst = (s) => { const t = String(s ?? '').trim(); return t && t[0].toUpperCase() + t.slice(1); };
  // the card's lesson as the week view shows it; rows = lines the card has room for
  function weekEvent(e, rows, teach = true) {
    const subj = e.subjects?.length ? e.subjects.map((x) => capFirst(x.name)).filter(Boolean) : [e.topic];
    const topic = subj.map((n) => abbr('s', n) ?? n).join('/');
    const staff = (e.staffMembers ?? []).map((x) => ({ ...x, name: abbr('t', x.name || x.code) ?? (x.code || x.name || '').toUpperCase() }));
    const out = { ...e, topic, staffMembers: staff, cancelled: false, changed: false };   // red / colour already tell
    if (rows < 3 && staff.length && teach) {
      // no line of its own for the teacher: after the classroom
      const who = staff.map((x) => x.name).join(', ');
      out.locations = [e.locations?.length ? e.locations.join(', ') + ' · ' + who : who];
    }
    return out;
  }
  // render with some properties replaced, without Lit noticing (no update loop)
  function renderWith(el, props, fn) {
    const saved = [];
    try {
      for (const [k, v] of Object.entries(props)) {
        saved.push([k, Object.getOwnPropertyDescriptor(el, k)]);
        Object.defineProperty(el, k, { value: v, configurable: true, writable: true });
      }
      return fn();
    } finally {
      for (const [k, d] of saved.reverse()) { if (d) Object.defineProperty(el, k, d); else delete el[k]; }
    }
  }

  // ---------- fitting lesson cards (school week view) ----------
  // Short lessons, narrow columns or a large font left cards like "BI / • Z…". For every
  // card the text is measured once, then the first of these that makes it fit is used:
  //   1. Magister's own layout      2. tighter margins      3. tighter lines
  //   4-7. text at 92 / 85 / 78 / 72 %
  // "Fit" means, in this order of preference:
  //   - subject, classroom (with the icons next to it) and teacher on their own lines,
  //     only without shrinking the text (levels 1-3)
  //   - subject and classroom + icons, both whole
  //   - the subject whole
  // The teacher goes after the classroom only if that still fits; otherwise it's left out.
  const FIT_LEVELS = [
    { pad: false, tight: false, k: 1 }, { pad: true, tight: false, k: 1 }, { pad: true, tight: true, k: 1 },
    { pad: true, tight: true, k: 0.92 }, { pad: true, tight: true, k: 0.85 }, { pad: true, tight: true, k: 0.78 }, { pad: true, tight: true, k: 0.72 },
  ];
  const PAD_C = { l: 10, r: 3, t: 2, b: 0, m: 2 };       // the compact padding/margin (px), as in EVENT_CSS
  // the last fit of each lesson at each card size: applied before rendering (willUpdate),
  // so a card that's drawn again (other page, new data) never shows another fit first
  const FIT_BY_ID = new Map();
  const fitIdKey = (c) => c.calendarEvent?.id + '|' + c.offsetWidth + '|' + c.offsetHeight;
  function fitApply(c, r) {
    c.toggleAttribute('mm-pad', r.pad);
    c.toggleAttribute('mm-tight', r.tight);
    if (r.k !== 1) c.style.setProperty('--mm-k', String(r.k)); else c.style.removeProperty('--mm-k');
    c.__mmTeach = r.teach; c.__mmIconRow = r.iconRow;
  }
  function fitEarly(c) {
    if (c.isListView || !window.__mmWeekOn?.() || c.rows !== undefined || !c.calendarEvent) return;
    const r = FIT_BY_ID.get(fitIdKey(c));
    if (!r) return;
    fitApply(c, r);
    if (c.visibleRows !== r.rows) c.visibleRows = r.rows;
  }
  function fitReset(c) {
    if (c.__mmFitKey == null) return;
    c.__mmFitKey = null; c.__mmTeach = undefined; c.__mmIconRow = false;
    c.removeAttribute('mm-pad'); c.removeAttribute('mm-tight'); c.style.removeProperty('--mm-k');
  }
  function fitCard(c) {
    const e = c.calendarEvent, ev = c.shadowRoot?.querySelector('.event');
    if (!e || !ev || c.isListView || !window.__mmWeekOn?.() || c.rows !== undefined) return fitReset(c);
    const W0 = c.offsetWidth, H0 = c.offsetHeight;
    if (!W0 || !H0) return;
    const shown = weekEvent(e, 3);
    const topic = shown.topic || '', loc = (e.locations ?? []).join(', ');
    const who = (shown.staffMembers ?? []).map((x) => x.name).join(', ');
    const iconsEl = c.shadowRoot.querySelector('.icons');
    // count the icons instead of measuring them: their SVGs load later, and scrollWidth is
    // never less than the row's own width. Badges are inside cal-calendar-event-badges.
    let nIcons = 0;
    for (const x of iconsEl?.children ?? []) {
      if (x.tagName === 'CAL-CALENDAR-EVENT-BADGES') nIcons += x.shadowRoot?.querySelectorAll('sl-badge').length ?? 0;
      else if (getComputedStyle(x).display !== 'none') nIcons++;
    }
    const key = [W0, H0, topic, loc, who, nIcons].join('|');
    if (c.__mmFitKey === key) return;
    // measure at level 0 (no changes of ours)
    c.removeAttribute('mm-pad'); c.removeAttribute('mm-tight'); c.style.removeProperty('--mm-k');
    let m = c.shadowRoot.querySelector('.mm-meas');
    if (!m) { m = document.createElement('span'); m.className = 'mm-meas'; c.shadowRoot.append(m); }
    const cs = getComputedStyle(ev);
    const px = (v) => parseFloat(v) || 0;
    const width = (t, weight) => { if (!t) return 0; m.style.fontWeight = weight; m.textContent = t; return m.getBoundingClientRect().width; };
    const bold = getComputedStyle(c.shadowRoot.querySelector('strong') ?? ev).fontWeight || '700';
    const wTopic = width(topic, bold) + 1, wLoc = width(loc, cs.fontWeight) + 1;
    const wLocWho = who ? width(loc ? loc + ' · ' + who : who, cs.fontWeight) + 1 : wLoc, wWho = width(who, cs.fontWeight) + 1;
    m.style.lineHeight = cs.lineHeight; m.textContent = 'Hg';
    const lh0 = m.getBoundingClientRect().height;
    m.style.lineHeight = '1.2';
    const lhT = m.getBoundingClientRect().height;
    m.style.lineHeight = ''; m.textContent = '';
    // icons are 18px at most; the gap is 8px, or 3px with the compact padding (EVENT_CSS)
    const wIconsAt = (L) => nIcons ? nIcons * 18 + nIcons * (L.pad ? 3 : 8) + 2 : 0;   // + the gap before them
    const wIcons = nIcons;                                 // only tested for "any icons
    const border = px(cs.borderLeftWidth) + px(cs.borderRightWidth), borderV = px(cs.borderTopWidth) + px(cs.borderBottomWidth);
    const evH = ev.offsetHeight;
    const box = (L) => {
      const mx = L.pad ? 2 * PAD_C.m : px(cs.marginLeft) + px(cs.marginRight);
      const ph = L.pad ? PAD_C.l + PAD_C.r : px(cs.paddingLeft) + px(cs.paddingRight);
      const pv = L.pad ? PAD_C.t + PAD_C.b : px(cs.paddingTop) + px(cs.paddingBottom);
      const w = W0 - mx - border - ph, h = evH - borderV - pv;
      const rows = Math.floor((h + 0.5) / ((L.tight ? lhT : lh0) * L.k));
      return { w, rows };
    };
    // need: 4 = subject / classroom / teacher / icons, each on its own line
    //       3 = subject / classroom / teacher (+ icons after the teacher)
    //       2 = subject / classroom + icons      1 = subject
    let loose = false;                                     // the classroom may end in "…" too
    const fits = (L, need) => {
      const { w, rows } = box(L), k = L.k, wIcons = wIconsAt(L);
      if (rows < need || wTopic * k > w) return false;
      if (need === 4 && loose) return wIcons * k <= w;
      if (need === 3 && loose) return true;                // (only without icons: subject / room… / teacher…)
      // the teacher has a line of their own here: a long list (4 teachers) may end in "…"
      if (need === 4) return (!loc || wLoc * k <= w) && wIcons * k <= w;
      if (need === 3) return (!loc || wLoc * k <= w) && (wWho + (wIcons ? wIcons : 0)) * k <= w;
      if (need === 2) return !loc || (wLoc + wIcons) * k <= w;
      return true;
    };
    let pick = -1, need = 0;
    const tryLevels = (n, upTo, from = 0) => { for (let i = from; i < upTo && pick < 0; i++) if (fits(FIT_LEVELS[i], n)) { pick = i; need = n; } };
    // first everything at full text size (levels 0-2: only margins and line height change),
    // so a tall card never gets small text just because the icons don't fit beside the room
    if (who && wIcons) tryLevels(4, 3);                 // icons under the information
    if (who) tryLevels(3, 3);
    tryLevels(2, 3);
    if (who && wIcons) tryLevels(4, 4, 3);              // then shrinking a little is fine
    tryLevels(2, 5, 3);
    loose = true;                                       // long room + teacher lists: cut ("…"), icons under them
    if (who) tryLevels(nIcons ? 4 : 3, 3);
    loose = false;
    tryLevels(2, FIT_LEVELS.length, 5);
    tryLevels(1, FIT_LEVELS.length);
    if (pick < 0) pick = FIT_LEVELS.length - 1;
    const L = FIT_LEVELS[pick], b = box(L);
    // room + icons, but no room for the teacher beside the icons: 2 lines, so the teacher
    // doesn't end up as "K…" squeezed next to the icons
    const rows = Math.max(1, need === 2 && nIcons ? Math.min(b.rows, 2) : b.rows);
    const r = { pad: L.pad, tight: L.tight, k: L.k, rows, teach: rows >= 3 || !who || (wLocWho + wIconsAt(L)) * L.k <= b.w, iconRow: need === 4 };
    fitApply(c, r);
    c.__mmFitKey = key;
    FIT_BY_ID.set(fitIdKey(c), r);
    if (FIT_BY_ID.size > 600) FIT_BY_ID.delete(FIT_BY_ID.keys().next().value);
    if (c.visibleRows !== rows) c.visibleRows = rows;          // their ResizeObserver only sees size changes
    else c.requestUpdate();                                     // the teacher may have changed
    log({ s: 'fit', topic, lvl: pick, rows, need, n: nIcons, wi: wIconsAt(L), h: H0, w: Math.round(b.w) });
  }

  const fit = (c) => { try { fitCard(c); } catch (err) { log({ s: 'fit-err', m: String(err) }); } };
  // custom elements (Lit) in a card's icon row, or inside one of those
  function iconKids(el, inside) {
    const root = el.shadowRoot;
    if (!root) return [];
    return [...root.querySelectorAll(inside ? '*' : '.icons > *, .icons *')].filter((x) => x.updateComplete && typeof x.updateComplete.then === 'function');
  }

  // Lesson cards: cancelled lessons that early.js added (window.__mmCancelled) get the
  // calendar's own "cancelled" look; absent with leave gets an attribute for the orange.
  // In school week view they show abbreviations, and the teacher when there's room.
  function patchCardClass(C) {
    const proto = C.prototype;
    if (Object.prototype.hasOwnProperty.call(proto, '__mmMarks')) return false;
    proto.__mmMarks = true;
    const orig = proto.willUpdate;
    proto.willUpdate = function (changed) {
      const e = this.calendarEvent;
      if (e && !e.cancelled && window.__mmCancelled?.has(e.id)) e.cancelled = true;
      const leave = !!e && !e.cancelled && e.absenceType === 2;
      if (this.hasAttribute('mm-leave') !== leave) this.toggleAttribute('mm-leave', leave);
      try { fitEarly(this); } catch {}
      return orig?.call(this, changed);
    };
    const origUpdated = proto.updated;
    proto.updated = function (changed) {
      origUpdated?.call(this, changed);
      // the icons (attendance, homework badges) are elements of their own that render just
      // after the card: measuring before that gives them no width, and a second fit once they
      // appear makes the card jump. So wait for them (still before the screen is painted).
      const kids = iconKids(this);
      if (!kids.length) return fit(this);
      Promise.all(kids.map((k) => k.updateComplete)).then(() => {
        const more = kids.flatMap((k) => iconKids(k, true));
        return more.length ? Promise.all(more.map((k) => k.updateComplete)) : null;
      }).then(() => fit(this), () => fit(this));
    };
    const origContent = proto.renderContent;
    if (typeof origContent === 'function') {
      proto.renderContent = function () {
        const e = this.calendarEvent;
        if (!e || !window.__mmWeekOn?.()) return origContent.call(this);
        try {
          const rows = this.visibleRows ?? 0;
          // the times are hidden in week view, so the 4-line layout (topic / room /
          // teacher) fits in 3 lines
          return renderWith(this, { calendarEvent: weekEvent(e, rows, this.__mmTeach !== false), visibleRows: rows >= 3 ? (rows >= 4 && this.__mmIconRow ? 5 : 4) : rows }, () => origContent.call(this));
        } catch (err) {
          return origContent.call(this);
        }
      };
    }
    return true;
  }

  // List view: Magister puts the "now" line before the next lesson, so it jumps over a
  // lesson in one go. While a lesson is running, put it at the same fraction of that
  // lesson's card as the fraction of the lesson that has passed.
  function patchTimeLine(proto) {
    if (!proto || Object.prototype.hasOwnProperty.call(proto, '__mmLine')) return;
    proto.__mmLine = true;
    const orig = proto.updated;
    proto.updated = function (changed) { orig?.call(this, changed); placeListLine(this); };
  }
  function placeListLine(el) {
    const line = el.shadowRoot?.querySelector('.current-time-indicator.list');
    if (!line) return;
    const attr = line.getAttribute('style') ?? '';
    if (attr !== line.__mmWritten) line.__mmLit = attr;          // Lit wrote a new value
    const evs = el.todayEvents ?? [], now = +el.currentTime;
    let idx = -1;
    evs.forEach((e, i) => { if (!e.isAllDay && now >= +new Date(e.start) && now < +new Date(e.end)) idx = i; });
    const cards = el.parentNode?.querySelectorAll?.('.row cal-calendar-event') ?? [];
    const card = idx >= 0 ? cards[idx] : null;
    const restore = () => { if (attr !== line.__mmLit) line.setAttribute('style', line.__mmLit); line.__mmWritten = null; };
    if (!card || cards.length !== evs.length) return restore();
    const cr = card.getBoundingClientRect(), lr = line.getBoundingClientRect();
    if (!cr.height || !lr.width) return restore();
    const e = evs[idx], s = +new Date(e.start), f = clamp((now - s) / (+new Date(e.end) - s), 0, 1);
    const top = parseFloat(line.style.top) || 0;
    const want = top + (cr.top + f * cr.height) - (lr.top + lr.height / 2);
    if (Math.abs(want - top) > 0.25) line.style.top = want + 'px';
    line.__mmWritten = line.getAttribute('style');
  }

  // ---------- timetable cache in localStorage (instant agenda at launch) ----------
  const CACHE_KEY = 'mm-evcache', CACHE_MAX = 24, CACHE_DAYS = 28;
  const cacheKey = (ov) => ov.localName + '|' + day0(ov.period.start).getTime() + '|' + day0(ov.period.end).getTime();
  function cacheAll() { try { return JSON.parse(localStorage.getItem(CACHE_KEY) || '{}'); } catch { return {}; } }
  function cacheLoad(ov) {
    const e = cacheAll()[cacheKey(ov)];
    return e && Date.now() - e.at < CACHE_DAYS * 864e5 && Array.isArray(e.evs) ? e.evs : null;
  }
  let cacheTimer = 0;
  const cachePending = new Map();
  function cacheSave(ov) {
    if (!ov.period || !Array.isArray(ov.events)) return;
    cachePending.set(cacheKey(ov), { evs: ov.events, at: Date.now() });
    clearTimeout(cacheTimer);
    cacheTimer = setTimeout(() => {                 // batched, off the rendering path
      const all = cacheAll();
      for (const [k, v] of cachePending) all[k] = v;
      cachePending.clear();
      const keys = Object.keys(all).sort((a, b) => all[b].at - all[a].at);
      for (const k of keys.slice(CACHE_MAX)) delete all[k];
      try { localStorage.setItem(CACHE_KEY, JSON.stringify(all)); } catch {}
    }, 400);
  }
  // events handed over by us (cache, neighbour page) vs. the page's own fresh data
  function patchRender(proto, onFresh) {
    if (!proto || Object.prototype.hasOwnProperty.call(proto, '__mmRender')) return;
    proto.__mmRender = true;
    const orig = proto.renderCombinedEvents;
    proto.renderCombinedEvents = function (e, t) {
      const r = orig.call(this, e, t);
      if (!this.__mmHanded) { cacheSave(this); onFresh?.(this); }
      return r;
    };
  }
  function handOver(ov, evs, stale) {
    ov.__mmHanded = true;
    try { ov.renderCombinedEvents(evs, null); } finally { ov.__mmHanded = false; }
    ov.__mmStale = !!stale;
  }

  // The sheet of the + button ("Nieuwe afspraak inplannen", and editing one) slides up from the
  // bottom and down again. Magister's own transition starts while the form is still being drawn,
  // so most of it was over before anything showed; this one starts with the first drawn frame.
  function patchSheet(proto) {
    if (!proto || Object.prototype.hasOwnProperty.call(proto, '__mmSheet')) return;
    proto.__mmSheet = true;
    const { showModal, close } = proto;
    if (typeof showModal !== 'function' || typeof close !== 'function') return;
    const NONE = '0 0', DOWN = '0 100%';
    const move = (d, from, to, opts) => {
      const all = [d.animate([{ translate: from }, { translate: to }], opts)];
      try { all.push(d.animate([{ opacity: from === NONE ? 1 : 0 }, { opacity: to === NONE ? 1 : 0 }], { ...opts, pseudoElement: '::backdrop' })); } catch {}
      return all;
    };
    proto.showModal = function () {
      const d = this.dialog, was = d?.open;
      if (d) d.style.transition = 'none';
      const r = showModal.apply(this, arguments);
      if (d && !was && d.open) move(d, DOWN, NONE, { duration: 340, easing: 'cubic-bezier(0.2, 0.85, 0.25, 1)' });
      return r;
    };
    proto.close = function (...a) {
      const d = this.dialog;
      if (!d?.open) return close.apply(this, a);
      if (this.__mmClosing) return;
      this.__mmClosing = true;
      const all = move(d, NONE, DOWN, { duration: 230, easing: 'cubic-bezier(0.4, 0, 0.9, 0.5)', fill: 'forwards' });
      const done = () => {
        if (!this.__mmClosing) return;
        this.__mmClosing = false;
        close.apply(this, a);
        for (const x of all) x.cancel();
      };
      all[0].finished.then(done, done);
      setTimeout(done, 500);                   // (no frames drawn: close anyway)
    };
  }

  const samePeriod = (a, b) => !!a && !!b && day0(a.start).getTime() === day0(b.start).getTime() && day0(a.end).getTime() === day0(b.end).getTime();

  function install(m) {
    const sr = m.shadowRoot;
    if (!sr || m.__mm) return;
    m.__mm = true;
    sr.adoptedStyleSheets = [...sr.adoptedStyleSheets, MAIN_CSS];
    patchOverviewScroll(m.constructor.scopedElements?.['cal-calendar-event-overview']?.prototype);
    {
      const P = m.constructor.scopedElements?.['cal-calendar-event-overview']?.prototype;
      if (P) patchToday(P);
    }
    patchTimeLine(m.constructor.scopedElements?.['cal-calendar-event-list-overview']?.scopedElements?.['cal-calendar-current-time-indicator']?.prototype);

    // the feedback popup is added to our shadow root (after selecting a lesson, every two weeks)
    const origAppend = sr.append;
    // and so is "Wissel gemakkelijk tussen lijst- en dagweergave" (December 2026), which points at a
    // button we replaced. The page waits for it before saving your view, so it gets an answer.
    const isHint = (n) => n?.classList?.contains('view-hint');
    for (const n of sr.querySelectorAll('.view-hint')) n.remove();
    sr.append = function (...nodes) {
      for (const n of nodes) if (isHint(n)) {
        Object.defineProperty(n, 'updateComplete', { value: Promise.resolve(true), configurable: true });
        n.showPopover = () => {};
      }
      const r = origAppend.apply(this, nodes.filter((n) => n?.localName !== 'dna-feedback' && !isHint(n)));
      for (const n of nodes) if (n?.localName === 'cal-calendar-event-create-edit') patchSheet(Object.getPrototypeOf(n));
      return r;
    };

    // where timetables open: a quarter of an hour before the first lesson of the week that is
    // shown first (early.js notes each week's first lesson); 07:30 without lessons
    let openHour = null, openHourP = null;
    m.__mmGuessHour = () => {
      if (openHour != null) return openHour;
      const k = ymd(inWeek() ? weekStartFor(m.selectedDate) : mondayOf(m.selectedDate)), w = window.__mmWeekFirst ?? {};
      if (Object.prototype.hasOwnProperty.call(w, k)) return w[k] == null ? 7.5 : Math.max(0, w[k] / 60 - 0.25);
      try { return parseFloat(localStorage.getItem('mm-openhour')) || 7.5; } catch { return 7.5; }
    };
    m.__mmOpenHour = () => {
      if (openHour != null) return Promise.resolve(openHour);
      return (openHourP ||= (async () => {
        const k = ymd(inWeek() ? weekStartFor(m.selectedDate) : mondayOf(m.selectedDate));
        const known = () => Object.prototype.hasOwnProperty.call(window.__mmWeekFirst ?? {}, k);
        for (let i = 0; i < 40 && !known(); i++) await sleep(50);
        const min = known() ? window.__mmWeekFirst[k] : null;
        openHour = min == null ? 7.5 : Math.max(0, min / 60 - 0.25);
        try { if (min != null) localStorage.setItem('mm-openhour', String(openHour)); } catch {}
        log({ s: 'open', week: k, min, h: openHour });
        return openHour;
      })());
    };

    // ---------- instant agenda + refresh button ----------
    let refreshing = 0;                              // time of a manual refresh (0: none)
    const views = () => [...sr.querySelectorAll('.event-view')];
    function syncRefresh() {
      const b = sr.querySelector('.mm-refresh');
      if (!b) return;
      if (refreshing && Date.now() - refreshing > 12000) refreshing = 0;
      const busy = !!refreshing || views().some((ov) => ov.__mmStale);
      if (b.classList.contains('spin') !== busy) b.classList.toggle('spin', busy);
    }
    function onFresh(ov) {
      if (ov.__mmStale) ov.__mmStale = false;
      if (refreshing && ov === views()[1]) refreshing = 0;
      syncRefresh();
    }
    // a page that is still loading gets what it showed last time, marked as not up to date
    function applyCache() {
      for (const ov of views()) {
        patchRender(Object.getPrototypeOf(ov), onFresh);
        if (!ov.isLoading || !ov.period || !ov.hasUpdated) continue;
        const k = cacheKey(ov);
        if (ov.__mmCacheTried === k) continue;
        ov.__mmCacheTried = k;
        const evs = cacheLoad(ov);
        if (evs) { handOver(ov, evs, true); log({ s: 'cache', k, n: evs.length }); }
      }
      syncRefresh();
    }
    function ensureRefresh() {
      const sw = sr.querySelector('.mm-vs');
      if (!sw) return;
      let b = sr.querySelector('.mm-refresh');
      if (!b) {
        b = document.createElement('button');
        b.type = 'button';
        b.className = 'mm-refresh';
        b.setAttribute('aria-label', 'Vernieuwen');
        b.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">'
          + '<path d="M20 11.5A8 8 0 1 1 17.3 6"/><path d="M20.5 3.5V8h-4.5"/></svg>';
        b.addEventListener('click', () => { haptic(); refreshNow(); });
      }
      if (b.nextElementSibling !== sw) sw.before(b);
      syncRefresh();
    }

    function refreshNow() {
      refreshing = Date.now();
      window.__mmFresh = refreshing;                 // early.js: skip the 45 s answer cache
      syncRefresh();
      try { m.requestDataRefresh(); } catch { refreshing = 0; syncRefresh(); }
    }

    const haptic = () => { try { window.bridge?.invokeAction('mm:haptic'); } catch {} };

    // ---------- list view: pull down at the top to refresh ----------
    const PULL_MAX = 110, PULL_GO = 72, PULL_SIZE = PULL_SIZE_PX;
    let pull = null, pullEl = null, pullBusy = false;
    function pullIndicator() {
      if (pullEl?.isConnected) return pullEl;
      pullEl = document.createElement('div');
      pullEl.className = 'mm-pull';
      pullEl.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round">'
        + '<path d="M20 11.5A8 8 0 1 1 17.3 6"/><path d="M20.5 3.5V8h-4.5"/></svg>';
      sr.append(pullEl);
      return pullEl;
    }
    function placePull(d, animate) {
      const el = pullIndicator(), ov = views()[1];
      const top = ov ? ov.getBoundingClientRect().top : 0;
      el.style.top = top + 'px';
      el.style.transition = animate ? 'transform 220ms cubic-bezier(0.3, 0.7, 0.4, 1), opacity 220ms ease' : 'none';
      const f = clamp(d / PULL_GO, 0, 1);
      el.style.opacity = d <= 0 ? '0' : String(0.35 + 0.65 * f);
      el.style.transform = `translate(-50%, ${d - PULL_SIZE - 4}px) rotate(${Math.round(d * 2.6)}deg)`;
      el.classList.toggle('ready', d >= PULL_GO);
    }
    const pullListen = (tgt, on) => {
      const f = on ? 'addEventListener' : 'removeEventListener';
      tgt[f]('touchmove', onPullMove, { passive: false });
      tgt[f]('touchend', onPullEnd, { passive: true });
      tgt[f]('touchcancel', onPullEnd, { passive: true });
    };
    function onPullMove(e) {
      if (!pull) return;
      const t = touchOf(e.touches, pull.id);
      if (!t) return;
      const dx = t.clientX - pull.x0, dy = t.clientY - pull.y0;
      if (!pull.lock) {
        if (Math.max(Math.abs(dx), Math.abs(dy)) < DIR_SLOP) return;
        pull.lock = dy > 0 && dy > Math.abs(dx) * 1.2 && pull.ov.scrollTop <= 0 && !days.active?.() ? 'pull' : 'no';
        if (pull.lock === 'no') { pullListen(pull.tgt, false); pull = null; return; }
        pull.y0 = t.clientY;                                     // start from here
      }
      if (e.cancelable) e.preventDefault();
      const raw = Math.max(0, t.clientY - pull.y0);
      const d = PULL_MAX * (1 - Math.exp(-raw / PULL_MAX * 0.9));   // gets heavier further down
      if ((d >= PULL_GO) !== (pull.d >= PULL_GO) && d >= PULL_GO) haptic();
      pull.d = d;
      placePull(d, false);
    }
    function onPullEnd(e) {
      if (!pull || !touchOf(e.changedTouches, pull.id)) return;
      const p = pull;
      pullListen(p.tgt, false);
      pull = null;
      if (p.lock !== 'pull') return;
      if (p.d < PULL_GO) { placePull(0, true); return; }
      // hold it at the threshold, spinning, until the list is fresh again
      pullBusy = true;
      placePull(PULL_GO * 0.8, true);
      const el = pullIndicator();
      el.classList.add('spin');
      refreshNow();
      const t0 = Date.now();
      const wait = () => {
        syncRefresh();
        if (refreshing && Date.now() - t0 < 12000) return setTimeout(wait, 120);
        setTimeout(() => { el.classList.remove('spin'); placePull(0, true); pullBusy = false; }, Math.max(0, 500 - (Date.now() - t0)));
      };
      setTimeout(wait, 300);
    }
    sr.addEventListener('touchstart', (e) => {
      if (pull || pullBusy || m.view !== 'list' || e.touches.length !== 1) return;
      const ov = views()[1], path = e.composedPath();
      if (!ov || !path.includes(ov) || ov.scrollTop > 0) return;
      const t = e.changedTouches[0], tgt = path[0];
      pull = { id: t.identifier, x0: t.clientX, y0: t.clientY, ov, tgt, lock: null, d: 0 };
      pullListen(tgt, true);
    }, { passive: true });

    // school week: a tap on a day in the week strip opens that day
    sr.addEventListener('selectedChange', (e) => {
      if (!inWeek() || !(e.detail instanceof Date || typeof e.detail === 'string')) return;
      e.stopImmediatePropagation();
      choose('day', new Date(e.detail));
    }, true);

    const dayScroller = () => sr.querySelector('.event-horizontal-scroller');
    const strip = () => sr.querySelector('.horizontal-scroller');
    let hl = null;     // week-strip button currently showing white text

    // We drive both scrollers ourselves; the component only gets our synthetic scrollend.
    sr.addEventListener('scrollend', (e) => {
      const c = e.target.classList;
      if (c && !e.__mm && (c.contains('event-horizontal-scroller') || c.contains('horizontal-scroller'))) e.stopImmediatePropagation();
    }, true);

    // ---------- selected-day box that follows the day swipe ----------
    function indicator() {
      const msc = sr.querySelector('.month-scroll-container');
      if (!msc) return null;
      let ind = msc.querySelector(':scope > .mm-ind');
      if (!ind) { ind = document.createElement('div'); ind.className = 'mm-ind'; msc.prepend(ind); }
      return ind;
    }

    function monthViews() {
      const mvs = [...sr.querySelectorAll('dna-month-view')];
      for (const mv of mvs) {
        const r = mv.shadowRoot;
        if (r && !r.adoptedStyleSheets.includes(MV_CSS)) r.adoptedStyleSheets = [...r.adoptedStyleSheets, MV_CSS];
        patchMonth(mv);
      }
      return mvs;
    }

    // ---------- the strip pulled down: a month ----------
    // Magister gives a month as many rows as it needs (4 to 6) and slides to another month sideways,
    // also when the timetable only moved to the next week. Here a month is a window of five weeks on
    // one long list of weeks. The middle page has the weeks of the months around it too, so
    // the window can slide up and down to them; the pages beside it are for sideways swipes.
    // First week in the window. Of a month with six weeks, the last one shows when it is selected
    // (it is the first week of the next month too).
    function topWeek(month, sel) {
      const top = weekNo(firstOf(month)), last = weekNo(firstOf(month, 1).getTime() - 864e5 / 2);
      return last - top >= MONTH_ROWS && sel && monthNo(sel) === monthNo(month) && weekNo(sel) === last ? top + 1 : top;
    }
    const pageMonth = (mv) => firstOf(m.displayDate, [...sr.querySelectorAll('dna-month-view')].indexOf(mv) - 1);
    function monthRange(mv) {
      const month = pageMonth(mv), side = monthNo(month) !== monthNo(m.displayDate);
      const from = side ? topWeek(month, m.selectedDate) : weekNo(firstOf(month, -1));
      return { start: weekDate(from), end: weekDate(side ? from + MONTH_ROWS - 1 : weekNo(firstOf(month, 1)) + MONTH_ROWS) };
    }
    function patchMonth(mv) {
      if (mv.__mmMonth) return;
      mv.__mmMonth = true;
      let day = '';
      for (const k of ['start', 'end']) interceptProperty(mv, k, (get, set) => (v) => {
        const want = m.isMonthExpanded && m.displayDate ? monthRange(mv)[k] : v, cur = get(), now = ymd(new Date());
        // the same week again: nothing to draw (but a new day has another "today")
        if (cur instanceof Date && want instanceof Date && +cur === +want && (k === 'end' || day === now)) return;
        if (k === 'start') day = now;
        set(want);
      });
      // which days belong to another month: they compare with the first week, which is a month earlier here
      mv.dayPreprocessor = (d) => {
        if (m.isMonthExpanded && m.displayDate) {
          const a = monthNo(d.date), b = monthNo(pageMonth(mv));
          d.currentMonth = a === b; d.nextMonth = a > b; d.previousMonth = a < b;
        }
        return d;
      };
      const orig = mv.updated;
      mv.updated = function (changed) { orig?.call(this, changed); this.__mmGeo = null; placeMonths(true); };
    }

    let shownTop = null, topSlide = null, topSnap = false, slideRaf = 0;
    function measureMonth(mv) {
      const weeks = mv.calendar?.weeks, tb = mv.shadowRoot?.querySelector('tbody');
      if (!weeks || weeks.length < MONTH_ROWS || tb?.rows.length !== weeks.length) return null;
      if (mv.__mmGeo) return mv.__mmGeo;
      const a = tb.rows[0].getBoundingClientRect(), b = tb.rows[1].getBoundingClientRect(), t = tb.parentElement.getBoundingClientRect();
      if (!a.height) return null;
      return (mv.__mmGeo = { tb, n: weeks.length, first: weekNo(weeks[0].days[0].date), rowH: b.top - a.top, head: a.top - t.top + (mv.__mmShift ?? 0) });
    }
    // the window's first week now: on the way to the next/previous day or week when swiping
    function monthTop() {
      const a = topWeek(m.displayDate, m.selectedDate);
      if (!lastP) return a;
      const to = addDays(day0(m.selectedDate), Math.sign(lastP) * (inWeek() ? 7 : 1));
      return lerp(a, topWeek(to, to), Math.abs(lastP));
    }
    // changed: the page was drawn again (another day, today, a tap): slide there instead of jumping
    function placeMonths(changed) {
      const mvs = [...sr.querySelectorAll('dna-month-view')];
      for (const [i, mv] of mvs.entries()) {
        const g = m.isMonthExpanded ? measureMonth(mv) : null;
        if (!g) {
          if (mv.hasAttribute('mm-month')) {
            mv.removeAttribute('mm-month');
            mv.__mmShift = 0;
            const tb = mv.shadowRoot?.querySelector('tbody');
            if (tb) tb.style.transform = tb.style.clipPath = '';
          }
          if (i === 1) { shownTop = null; topSlide = null; }
          continue;
        }
        let top = g.first;
        if (i === 1) {
          const base = monthTop();
          if (changed && shownTop != null) {
            const there = shownTop >= g.first && shownTop <= g.first + g.n - MONTH_ROWS;
            if (topSnap || !there) topSlide = null;
            else if (Math.abs(shownTop - base - slideOffset()) > 0.01) {
              topSlide = { from: shownTop - base, t0: performance.now(), dur: MAX_ANIM };
              cancelAnimationFrame(slideRaf);
              slideRaf = requestAnimationFrame(slideStep);
            }
          }
          top = shownTop = clamp(base + slideOffset(), g.first, g.first + g.n - MONTH_ROWS);
        }
        const shift = (top - g.first) * g.rowH, h = MONTH_ROWS * g.rowH;
        mv.__mmShift = shift;
        g.tb.style.transform = `translateY(${-shift}px)`;
        g.tb.style.clipPath = `inset(${shift}px 0 ${Math.max(0, g.n * g.rowH - shift - h)}px 0)`;
        const mh = g.head + h + 'px';
        if (mv.style.getPropertyValue('--mm-mh') !== mh) mv.style.setProperty('--mm-mh', mh);
        if (!mv.hasAttribute('mm-month')) mv.setAttribute('mm-month', '');
      }
    }
    function slideOffset() {
      if (!topSlide) return 0;
      const t = clamp((performance.now() - topSlide.t0) / topSlide.dur, 0, 1);
      if (t >= 1) { topSlide = null; return 0; }
      return topSlide.from * (1 - ease(t));
    }
    function slideStep() {
      if (m.hasAttribute('mm-drag')) (inWeek() ? updateWeekIndicator : updateIndicator)(lastP); else placeMonths(false);
      if (topSlide) slideRaf = requestAnimationFrame(slideStep);
    }

    function weekBoxes(msc, mv, row, c) {
      let ind = msc.querySelector(':scope > .mm-ind5');
      if (!ind) { ind = document.createElement('div'); ind.className = 'mm-ind5'; ind.innerHTML = '<i></i>'.repeat(5); msc.prepend(ind); }
      ind.style.opacity = '1';
      const cs = getComputedStyle(mv);
      const bg = `color-mix(in srgb, ${cs.getPropertyValue('--_selected-bg').trim() || '#1f97f9'} 32%, transparent)`;
      const radius = cs.getPropertyValue('--_selected-radius').trim() || '8px';
      [...row.children].slice(1, 6).forEach((td, k) => {
        const b = (td.querySelector('dna-button') ?? td).getBoundingClientRect();
        Object.assign(ind.children[k].style, { left: b.left - c.left + 'px', top: '0',
          width: b.width + 'px', height: b.height + 'px', background: bg, borderRadius: radius });
      });
      return ind;
    }

    // school week in a month: the boxes around the five days move to the next or previous row
    function updateWeekIndicator(p) {
      const msc = sr.querySelector('.month-scroll-container'), mv = sr.querySelectorAll('dna-month-view')[1];
      lastP = p; lastCross = 0; lastF = Math.abs(p); stripBase = 0;
      applyStrip();
      placeMonths(false);
      if (!msc || !mv) return;
      const rows = [...(mv.shadowRoot?.querySelectorAll('tbody tr') ?? [])];
      const i = rows.findIndex((r) => r.querySelector('dna-button.selected')), from = rows[i];
      if (!from) { const old = msc.querySelector(':scope > .mm-ind5'); if (old) old.style.opacity = '0'; return; }
      const to = rows[i + Math.sign(p)] ?? from, c = msc.getBoundingClientRect();
      const ind = weekBoxes(msc, mv, from, c), y0 = (from.children[1].querySelector('dna-button') ?? from.children[1]).getBoundingClientRect().top;
      ind.style.transform = `translateY(${y0 - c.top + (to.getBoundingClientRect().top - from.getBoundingClientRect().top) * Math.abs(p)}px)`;
    }

    // Week strip position = centred + stripBase (a day swipe that crosses into the next
    // or previous week drags the strip along) + a catch-up offset: when a new swipe
    // interrupts that one, the strip finishes its slide on its own instead of snapping.
    let stripBase = 0, catchUp = null, catchRaf = 0, lastP = 0, lastCross = 0, lastF = 0;
    function catchUpOffset(now) {
      if (!catchUp) return 0;
      const t = clamp((now - catchUp.t0) / catchUp.dur, 0, 1);
      if (t >= 1) { catchUp = null; return 0; }
      return catchUp.from * (1 - ease(t));
    }
    function applyStrip() {
      const hs = strip();
      if (!hs || !hs.clientWidth || strips.active()) return;
      hs.scrollLeft = pageW(hs) + stripBase + catchUpOffset(performance.now());
    }
    function startCatchUp(dir) {
      const hs = strip();
      if (!hs || lastCross !== dir || lastF > 0.98) return;
      catchUp = { from: -dir * (1 - lastF) * hs.clientWidth, t0: performance.now(), dur: Math.max(MIN_ANIM, MAX_ANIM * (1 - lastF)) };
      cancelAnimationFrame(catchRaf);
      const step = () => {
        catchRaf = 0;
        if (m.hasAttribute('mm-drag') && !inWeek()) updateIndicator(lastP); else applyStrip();
        if (catchUp) catchRaf = requestAnimationFrame(step);
      };
      catchRaf = requestAnimationFrame(step);
    }

    function setDayDragging(on) {
      m.toggleAttribute('mm-drag', on);
      for (const mv of monthViews()) mv.toggleAttribute('mm-drag', on);
      if (!on) {
        if (hl) { hl.removeAttribute('mm-hl'); hl = null; }
        stripBase = 0; lastCross = 0;
        applyStrip();
      }
    }

    // p in [-1, 1]: how far we are from the selected day towards the previous/next day
    function updateIndicator(p) {
      const ind = indicator(), hs = strip();
      const mvs = monthViews();
      if (m.isMonthExpanded) { lastP = p; placeMonths(false); }
      if (!ind || !hs || mvs.length < 3) return;
      const lists = mvs.map((mv) => [...(mv.shadowRoot?.querySelectorAll('td dna-button') ?? [])]);
      const si = lists[1].findIndex((b) => b.classList.contains('selected'));
      if (si < 0) { ind.style.opacity = '0'; return; }
      ind.style.opacity = '1';
      const dir = p >= 0 ? 1 : -1, f = Math.abs(p);
      let tv = 1, ti = si + dir;
      if (ti >= lists[1].length) { tv = 2; ti = 0; }
      else if (ti < 0) { tv = 0; ti = lists[0].length - 1; }
      const from = lists[1][si], to = lists[tv][ti] ?? from;

      // slide the week strip when the next day is in the neighbouring week/month
      const W = hs.clientWidth;
      lastP = p; lastCross = tv === 1 ? 0 : dir; lastF = f;
      stripBase = tv === 1 ? 0 : dir * f * W;
      applyStrip();

      const a = from.getBoundingClientRect(), b = to.getBoundingClientRect(), c = ind.parentElement.getBoundingClientRect();
      const x = lerp(a.left, b.left, f) - c.left, y = lerp(a.top, b.top, f) - c.top;
      ind.style.width = lerp(a.width, b.width, f) + 'px';
      ind.style.height = lerp(a.height, b.height, f) + 'px';
      ind.style.transform = `translate(${x}px, ${y}px)`;
      const cs = getComputedStyle(mvs[1]);
      ind.style.background = cs.getPropertyValue('--_selected-bg').trim() || '#1f97f9';
      ind.style.borderRadius = cs.getPropertyValue('--_selected-radius').trim() || '8px';

      const near = f < 0.5 ? from : to;
      ind.style.outline = near.classList.contains('today') ? `1px solid ${cs.getPropertyValue('--_selected-today').trim() || '#fff'}` : 'none';
      ind.style.outlineOffset = '-3px';
      if (hl !== near) { hl?.removeAttribute('mm-hl'); near.setAttribute('mm-hl', ''); hl = near; }
    }

    // ---------- generic three-page swiper ----------
    // The component renders [-1, 0, +1] pages and expects a scrollend at page 0 or 2
    // to move one step; we animate the scroller ourselves and then send that scrollend.
    function makeSwiper({ name, getScroller, bias, pace, onStart, onUpdate, onSettled, afterCommit }) {
      let g = null, anim = null, settleRaf = 0;
      const self = {};

      const setPos = (sc, off) => { sc.scrollLeft = pageW(sc) + off; onUpdate?.(off / sc.clientWidth); };

      function commit(sc, dir) {
        const W = sc.clientWidth;
        if (dir) {
          sc.scrollLeft = (1 + dir) * pageW(sc);
          const ev = new Event('scrollend');
          ev.__mm = true;
          sc.dispatchEvent(ev);     // component moves one day/week and re-renders
          afterCommit?.(dir);
        }
        sc.scrollLeft = pageW(sc);
        cancelAnimationFrame(settleRaf);
        settleRaf = requestAnimationFrame(() => { if (!self.active()) onSettled?.(); });
      }

      self.finish = () => {
        if (!anim) return;
        cancelAnimationFrame(anim.raf);
        const a = anim; anim = null;
        commit(a.sc, a.dir);
      };

      function animateTo(sc, dir) {
        const W = sc.clientWidth;
        const fromOff = sc.scrollLeft - pageW(sc), toOff = dir * pageW(sc);
        const dur = clamp((Math.abs(toOff - fromOff) / W) * MAX_ANIM * 1.4, MIN_ANIM, MAX_ANIM) * (pace?.() ?? 1);
        const t0 = performance.now();
        anim = { sc, dir, raf: 0 };
        const step = (now) => {
          if (!anim) return;
          const t = clamp((now - t0) / dur, 0, 1);
          setPos(sc, lerp(fromOff, toOff, ease(t)));
          if (t < 1) anim.raf = requestAnimationFrame(step);
          else self.finish();
        };
        anim.raf = requestAnimationFrame(step);
      }

      // Move/end listeners go on the touched element: committing re-renders content,
      // and a replaced element's touch events no longer bubble up to the shadow root.
      const listen = (tgt, on) => {
        const f = on ? 'addEventListener' : 'removeEventListener';
        tgt[f]('touchmove', onMove, { passive: false });
        tgt[f]('touchend', onEnd, { passive: true });
        tgt[f]('touchcancel', onEnd, { passive: true });
      };
      const release = () => { if (g) listen(g.tgt, false); g = null; };

      self.active = () => g?.lock === 'h' || !!anim;
      self.tracking = (e) => g && touchOf(e.touches, g.id) && !touchOf(e.changedTouches, g.id);

      self.start = (e, sc) => {
        release();
        const t = e.changedTouches[0], tgt = e.composedPath()[0];
        g = { sc, tgt, id: t.identifier, x0: t.clientX, y0: t.clientY, lock: null, samples: [{ x: t.clientX, t: e.timeStamp }] };
        listen(tgt, true);
      };

      function lock(dx, dy) {
        g.lock = Math.abs(dx) > Math.abs(dy) * bias ? 'h' : 'v';
        if (g.lock === 'h') { cancelAnimationFrame(settleRaf); onStart?.(); }
      }

      function onMove(e) {
        if (!g) return;
        const t = touchOf(e.touches, g.id);
        if (!t) return;
        const dx = t.clientX - g.x0, dy = t.clientY - g.y0;
        g.samples.push({ x: t.clientX, t: e.timeStamp });
        if (g.samples.length > 8) g.samples.shift();
        if (!g.lock) {
          if (Math.max(Math.abs(dx), Math.abs(dy)) < DIR_SLOP) return;
          lock(dx, dy);
        }
        if (g.lock !== 'h') return;
        if (e.cancelable) e.preventDefault();
        const W = g.sc.clientWidth;
        setPos(g.sc, clamp(-dx, -W, W));
      }

      const velocity = (samples, now) => {
        let s = samples.filter((q) => now - q.t < 100);
        if (s.length < 2) s = samples.slice(-2);
        if (s.length < 2) return 0;
        const a = s[0], b = s[s.length - 1];
        return (b.x - a.x) / Math.max(8, b.t - a.t);
      };

      function onEnd(e) {
        if (!g) return;
        const t = touchOf(e.changedTouches, g.id);
        if (!t) return;                    // a different finger lifted
        const cur = g; release();
        const sc = cur.sc, W = sc.clientWidth;
        const dx = t.clientX - cur.x0, dy = t.clientY - cur.y0;
        cur.samples.push({ x: t.clientX, t: e.timeStamp });
        const v = velocity(cur.samples, e.timeStamp);

        if (!cur.lock) {
          // finger lifted before we saw enough movement (a very fast flick): judge it now
          const quick = Math.abs(dx) >= FLICK_MIN_DIST && Math.abs(dx) > Math.abs(dy) * bias;
          log({ s: name, kind: 'nolock', dx: Math.round(dx), dy: Math.round(dy), v: +v.toFixed(2), took: quick });
          if (!quick || e.type === 'touchcancel') return;
          cancelAnimationFrame(settleRaf); onStart?.();
          animateTo(sc, dx < 0 ? 1 : -1);
          return;
        }
        if (cur.lock !== 'h') { log({ s: name, kind: 'vertical', dx: Math.round(dx), dy: Math.round(dy) }); return; }

        const off = clamp(-dx, -W, W);
        setPos(sc, off);
        let dir = 0;
        if (Math.abs(off) > COMMIT_FRAC * W) dir = Math.sign(off);
        if (Math.abs(off) > MIN_FLING_DIST && Math.abs(v) > FLING_V) {
          dir = -Math.sign(v) === Math.sign(off) ? Math.sign(off) : 0;
        }
        log({ s: name, kind: e.type, off: Math.round(off), v: +v.toFixed(2), dir });
        animateTo(sc, dir);
      }

      self.getScroller = getScroller;
      return self;
    }

    // the week strip can be looking at another week (swiped by itself): back to the shown one first
    function stripToSelected() {
      if (m.displayDate && mondayOf(m.displayDate).getTime() !== mondayOf(m.selectedDate).getTime()) m.displayDate = new Date(m.selectedDate);
    }

    const days = makeSwiper({
      name: 'day', getScroller: dayScroller, bias: 0.8,
      pace: () => (inWeek() ? 0.72 : 1),          // a week clicks into place a bit quicker
      onStart: () => { stripToSelected(); if (!inWeek() || m.isMonthExpanded) setDayDragging(true); },
      onUpdate: (p) => {
        if (!inWeek()) return updateIndicator(p);
        if (m.isMonthExpanded) return updateWeekIndicator(p);
        const hs = strip();                       // school week: the strip slides a whole week
        lastP = p; lastCross = Math.sign(p); lastF = Math.abs(p);
        stripBase = p * (hs?.clientWidth ?? 0);
        applyStrip();
      },
      onSettled: () => setDayDragging(false),
      afterCommit: (dir) => {
        stripBase = 0;                            // the strip content moved on with the day
        startCatchUp(dir);
        lastP = 0; lastCross = 0; lastF = 0;
        applyStrip();
        if (!inWeek()) return;
        // the component moved one day; make it a whole week
        const s = addDays(m.selectedDate, dir * 6);
        m.selectedDate = s; m.displayDate = new Date(s); m.period = { start: new Date(s), end: new Date(s) };
      },
    });
    const strips = makeSwiper({ name: 'week', getScroller: strip, bias: 1.0,
      onStart: () => { catchUp = null; cancelAnimationFrame(catchRaf); catchRaf = 0; },
      afterCommit: (dir) => {
        if (!m.isMonthExpanded) return;
        topSnap = true;                           // the pages moved sideways already
        requestAnimationFrame(() => { topSnap = false; });
        if (!inWeek()) return;
        // school week shows what is in the strip: the week on the same line of the new month
        const month = firstOf(m.displayDate), old = firstOf(month, -dir), sel = m.selectedDate;
        let to = weekDate(topWeek(month) + clamp(weekNo(sel) - topWeek(old, sel), 0, MONTH_ROWS - 1));
        if (monthNo(to) !== monthNo(month)) to = addDays(to, monthNo(to) < monthNo(month) ? 7 : -7);
        crossfade(() => goToDate(to));
      } });
    const swipers = [days, strips];
    // a new width (display or font size changed): the pages are wider now, so the middle
    // one starts further along; put the scrollers back on it
    let lastWidth = 0;
    new ResizeObserver(() => {
      for (const mv of sr.querySelectorAll('dna-month-view')) mv.__mmGeo = null;
      placeMonths(false);
      if (!swipers.some((s) => s.active())) applyStrip();      // (the strip is there before the timetable is)
      const sc = dayScroller();
      const w = sc?.clientWidth ?? 0;
      if (!w || w === lastWidth) return;
      lastWidth = w;
      if (swipers.some((s) => s.active())) return;
      sc.scrollLeft = pageW(sc);
      applyStrip();
    }).observe(m);
    // at startup the pages can appear after the width is known: the scroller then stays on
    // the first page (on a weekend last week shows instead of the coming one, and the first
    // swipe starts from the wrong place). Put it on the middle page once the pages are there.
    function keepCentered() {
      const hs = strip();
      if (hs?.clientWidth && !swipers.some((s) => s.active()) && !catchUp && !stripBase
        && Math.abs(hs.scrollLeft - pageW(hs)) > 1) { applyStrip(); log({ s: 'center-strip' }); }
      const sc = dayScroller();
      if (!sc || swipers.some((s) => s.active())) return false;
      const pw = pageW(sc);
      if (sc.scrollWidth < pw * 2.5) return false;      // pages not there yet
      if (Math.abs(sc.scrollLeft - pw) > 1) { sc.scrollLeft = pw; applyStrip(); log({ s: 'center' }); }
      return true;
    }
    {
      const t0 = performance.now();
      const tick = () => { const ok = keepCentered(), t = performance.now() - t0; if (t < 4000 || (!ok && t < 15000)) requestAnimationFrame(tick); };
      requestAnimationFrame(tick);
    }

    sr.addEventListener('touchstart', (e) => {
      if (swipers.some((s) => s.tracking(e))) return;   // a finger is already swiping
      keepCentered();
      const path = e.composedPath();
      let s = swipers.find((s) => { const sc = s.getScroller(); return sc && path.includes(sc); });
      if (!s) return;
      if (s === strips && inWeek() && !m.isMonthExpanded && dayScroller()) s = days;   // both move together
      for (const o of swipers) o.finish();             // a new touch completes running swipes
      s.start(e, s.getScroller());
    }, { passive: true });

    // fade the timetable out, apply the change, fade back in once the new content is there
    let viewSwitch = 0;
    async function crossfade(swap) {
      const cv = sr.querySelector('.content-view');
      const id = ++viewSwitch;
      if (cv) await cv.animate([{ opacity: 1 }, { opacity: 0 }], { duration: FADE_OUT_MS, easing: 'ease-in', fill: 'forwards' }).finished.catch(() => {});
      if (id !== viewSwitch) return;
      swap();
      await m.updateComplete;
      for (let i = 0; i < 10; i++) {                 // up to ~300 ms for the new view to draw
        const center = sr.querySelectorAll('.event-view')[1];
        await center?.updateComplete;
        const busy = center?.shadowRoot?.querySelector('cal-loading-spinner, sl-spinner, dna-spinner');
        if (center && !busy) break;
        await sleep(30);
      }
      if (id !== viewSwitch || !cv) return;
      for (const a of cv.getAnimations()) a.cancel();
      cv.animate([{ opacity: 0 }, { opacity: 1 }], { duration: FADE_IN_MS, easing: 'ease-out' });
    }

    let pendingSwap = null;                          // runs together with a view change
    interceptProperty(m, 'view', (get, set) => (v) => {
      const old = get();
      const cv = sr.querySelector('.content-view');
      if (!old || old === v || !cv) {                // first load / no change: no animation
        ++viewSwitch;
        pendingSwap?.(); pendingSwap = null;
        set(v);
        if (cv) for (const a of cv.getAnimations()) a.cancel();
        return;
      }
      crossfade(() => { pendingSwap?.(); pendingSwap = null; set(v); });
    });

    // ---------- school week mode ----------
    let weekMode = (() => { try { return localStorage.getItem(WEEK_KEY) === '1'; } catch { return false; } })();
    const setWeekMode = (on) => { weekMode = on; try { localStorage.setItem(WEEK_KEY, on ? '1' : '0'); } catch {} };
    const inWeek = () => weekMode && m.view === 'day';
    // before the page knows its view (it asks the server): what you closed the app in
    const weekLook = () => (m.view ? inWeek() : weekMode);
    const currentMode = () => (weekLook() ? 'week' : m.view === 'list' ? 'list' : 'day');
    window.__mmWeekOn = inWeek;
    let cardsWeek = null;

    function weekStartFor(sel) {
      const d = day0(sel), wd = (d.getDay() + 6) % 7;           // 0 = Monday
      const mon = addDays(d, -wd);
      // on a weekend, "today" means the coming school week
      return wd >= 5 && d.getTime() === day0(new Date()).getTime() ? addDays(mon, 7) : mon;
    }

    // the strip's week-number column gets the timetable's time-column width: in school week the
    // five days line up with the columns below, and the week number never moves between views
    let timeColW = 0;
    function timeColumnWidth() {
      const ov = sr.querySelectorAll('.event-view')[1];
      const dc = ov?.shadowRoot?.querySelector('.day-column');
      if (dc) {
        const w = +(dc.getBoundingClientRect().left - ov.getBoundingClientRect().left).toFixed(3);
        if (w > 0 && Math.abs(w - timeColW) > 0.01) { timeColW = w; try { localStorage.setItem('mm-timecol', w); } catch {} }
      }
      if (!timeColW) try { timeColW = parseFloat(localStorage.getItem('mm-timecol')) || 0; } catch {}
      return timeColW || 53;
    }

    // as soon as the timetable is there (or its text size changed)
    m.__mmColumn = () => {
      const w = timeColumnWidth() + 'px';
      for (const mv of sr.querySelectorAll('dna-month-view')) if (mv.style.getPropertyValue('--mm-wk-w') !== w) mv.style.setProperty('--mm-wk-w', w);
    };

    // Sat/Sun leave the layout at once; a copy of each slides out to the right with the rest
    function ghostSlide(cell, a, dx, c, msc, ease) {
      const src = cell.querySelector('dna-button') || cell;
      const cs = getComputedStyle(src);
      const g = document.createElement('div');
      g.textContent = cell.textContent.trim();
      Object.assign(g.style, {
        position: 'absolute', left: a.left - c.left + 'px', top: a.top - c.top + 'px', width: a.width + 'px', height: a.height + 'px',
        display: 'grid', placeItems: 'center', font: cs.font, color: cs.color, textTransform: cs.textTransform,
        pointerEvents: 'none', zIndex: 2,
      });
      msc.append(g);
      const done = () => g.remove();
      g.animate([{ transform: 'none' }, { transform: `translateX(${dx}px)` }], { duration: STRIP_MS, easing: ease }).finished.then(done, done);
    }

    let stripWeek = null;
    function applyStripMode(week) {
      const mvs = monthViews();
      const animate = stripWeek !== null && stripWeek !== week;
      stripWeek = week;
      const center = mvs[1];
      const before = animate && center?.shadowRoot
        ? new Map([...center.shadowRoot.querySelectorAll('th, td')].map((el) => [el, el.getBoundingClientRect()]))
        : null;
      const w = timeColumnWidth() + 'px';
      for (const mv of mvs) { mv.toggleAttribute('mm-week', week); mv.style.setProperty('--mm-wk-w', w); }
      if (!before) return;
      const msc = sr.querySelector('.month-scroll-container');
      const c = msc.getBoundingClientRect();
      const ease = 'cubic-bezier(0.3, 0.7, 0.4, 1)';
      const mid = (r) => r.left + r.width / 2;
      for (const tr of center.shadowRoot.querySelectorAll('tr')) {
        const cells = [...tr.children];
        const fri = cells[5];
        if (!fri || !before.has(fri)) continue;
        const friA = before.get(fri), friB = fri.getBoundingClientRect();
        if (center.hasAttribute('mm-month') && tr.parentElement.localName === 'tbody') {      // a month: only the weeks you see
          const n = tr.sectionRowIndex + (center.__mmGeo?.first ?? 0) - (shownTop ?? 0);
          if (n < -0.5 || n > MONTH_ROWS - 0.5) continue;
        }
        cells.forEach((el, i) => {
          const a = before.get(el), b = el.getBoundingClientRect();
          if (!a) return;
          const k = i - 5;                                   // 1 = Sat, 2 = Sun
          if (!b.width) {                                    // weekend hidden: slide its copy out
            if (a.width && k > 0) ghostSlide(el, a, mid(friB) + k * friB.width - mid(a), c, msc, ease);
            return;
          }
          // weekend shown again: it starts where it would be next to the old (wide) Friday
          const from = !a.width && k > 0 ? mid(friA) + k * friA.width : mid(a);
          const dx = from - mid(b);
          if (Math.abs(dx) > 0.5) el.animate([{ transform: `translateX(${dx}px)` }, { transform: 'none' }], { duration: STRIP_MS, easing: ease });
        });
      }
    }

    // lesson cards: give their component our week-view sheet (new cards inherit it)
    function patchEventCards() {
      for (const ov of sr.querySelectorAll('.event-view')) {
        for (const ev of ov.shadowRoot?.querySelectorAll('cal-calendar-event') ?? []) {
          const C = ev.constructor;
          if (!C.__mmPatched && Array.isArray(C.elementStyles)) { C.elementStyles.push(EVENT_CSS); C.__mmPatched = true; }
          if (patchCardClass(C)) for (const o of sr.querySelectorAll('.event-view')) for (const c of o.shadowRoot?.querySelectorAll('cal-calendar-event') ?? []) c.requestUpdate();
          const r = ev.shadowRoot;
          if (r && !r.adoptedStyleSheets.includes(EVENT_CSS)) r.adoptedStyleSheets = [...r.adoptedStyleSheets, EVENT_CSS];
        }
      }
    }
    m.__mmTick = () => {                             // lessons arrive after loading; sweep periodically too
      applyCache();
      m.__mmColumn();
      patchEventCards();
      for (const ov of sr.querySelectorAll('cal-calendar-event-overview')) patchOverview(ov);
      for (const lo of sr.querySelectorAll('cal-calendar-event-list-overview')) {
        const ind = lo.shadowRoot?.querySelector('cal-calendar-current-time-indicator');
        if (ind && !ind.__mmLine) { patchTimeLine(Object.getPrototypeOf(ind)); ind.requestUpdate(); }
      }
    };

    // Every render hands each timetable page a new period object, and any new period
    // makes a page drop its lessons and fetch again (week ranges aren't even cached).
    // Ignore periods that didn't change; in school week mode turn the page's day into
    // its week right here; and when a page gets the period another page already shows
    // (after every swipe), give it that page's lessons right away.
    // lessons of recently shown periods (shown at once, then refreshed as usual)
    const shown = new Map();
    const pkey = (p) => day0(p.start).getTime() + '|' + day0(p.end).getTime();
    function remember(p, evs) {
      const k = pkey(p);
      shown.delete(k); shown.set(k, { evs, at: Date.now() });
      while (shown.size > 12) shown.delete(shown.keys().next().value);
    }
    function recall(p) {
      const e = shown.get(pkey(p));
      return e && Date.now() - e.at < 10 * 60e3 ? e.evs : undefined;
    }

    function guardPeriods() {
      for (const ov of sr.querySelectorAll('cal-calendar-event-overview')) {
        if (ov.__mmPeriod) continue;
        ov.__mmPeriod = true;
        patchOverview(ov);
        interceptProperty(ov, 'period', (get, set) => (v) => {
          let want = v;
          if (v && inWeek() && ov.hasUpdated) {
            const i = [...sr.querySelectorAll('.event-view')].indexOf(ov);
            if (i >= 0) { const s = addDays(weekStartFor(m.selectedDate), (i - 1) * 7); want = { start: s, end: addDays(s, 4) }; }
          }
          const cur = get();
          if (samePeriod(cur, want)) return;
          // remember what this page showed: the page that gets it may come later in this render
          if (cur && !ov.isLoading && Array.isArray(ov.events)) remember(cur, ov.events);
          const donor = [...sr.querySelectorAll('cal-calendar-event-overview')]
            .find((o) => o !== ov && !o.isLoading && Array.isArray(o.events) && samePeriod(o.period, want));
          const evs = donor?.events ?? recall(want);
          set(want);
          if (evs && ov.hasUpdated) {
            ov.updateComplete.then(() => { if (samePeriod(ov.period, want)) handOver(ov, evs, false); });
          }
        });
      }
    }

    function afterRender() {
      const week = weekLook();
      const ov0 = sr.querySelector('cal-calendar-event-overview');
      if (ov0) patchOverviewScroll(Object.getPrototypeOf(ov0));
      guardPeriods();
      // (after a week swipe the page's own re-centring leaves the strip on its first page for one
      //  frame: the days of the wrong week flashed by)
      applyStrip();
      placeMonths(true);
      applyStripMode(week);
      m.toggleAttribute('mm-week', week);
      patchEventCards();
      if (cardsWeek !== week) { cardsWeek = week; refreshCards(); }   // abbreviations on/off
      if (week) {
        const mon = weekStartFor(m.selectedDate);
        if (day0(m.selectedDate).getTime() !== mon.getTime()) {
          m.selectedDate = mon; m.displayDate = new Date(mon);   // re-renders, we come back here
          return;
        }
        sr.querySelectorAll('.event-view').forEach((ov, i) => {
          // A freshly created timetable (e.g. coming from Lijst) locks onto the first
          // period it renders, so let it draw its day first and switch it to the week after.
          if (!ov.hasUpdated) { ov.updateComplete.then(() => m.requestUpdate()); return; }
          const s = addDays(mon, (i - 1) * 7);
          ov.period = { start: s, end: addDays(s, 4) };
        });
      }
      ensureSwitch();
      ensureRefresh();
      fitHeader();
      applyCache();
    }
    // very large text: the month gets smaller until the buttons next to it fit on the screen
    function fitHeader() {
      const t = sr.querySelector('dna-page-header sl-format-date'), h = sr.querySelector('dna-page-header .today-button');
      if (!t || !h) return;
      if (t.style.zoom) t.style.zoom = '';
      const over = h.getBoundingClientRect().right - (document.documentElement.clientWidth - 4);
      if (over <= 0) return;
      const w = t.getBoundingClientRect().width;
      if (w > 0) t.style.zoom = String(Math.max(0.6, (w - over) / w));
    }
    addEventListener('resize', () => requestAnimationFrame(fitHeader));
    const origUpdated = m.updated;
    m.updated = function (changed) { origUpdated.call(this, changed); afterRender(); };

    // ---------- three-position view switch in the header ----------
    const ICONS = {
      list: '<rect x="1" y="2.5" width="14" height="2.2" rx="1.1"/><rect x="1" y="6.9" width="14" height="2.2" rx="1.1"/><rect x="1" y="11.3" width="14" height="2.2" rx="1.1"/>',
      day: '<rect x="4" y="1.5" width="8" height="13" rx="1.6"/>',
      week: '<rect x="0.5" y="2" width="2.2" height="12" rx="1"/><rect x="3.6" y="2" width="2.2" height="12" rx="1"/><rect x="6.9" y="2" width="2.2" height="12" rx="1"/><rect x="10.2" y="2" width="2.2" height="12" rx="1"/><rect x="13.3" y="2" width="2.2" height="12" rx="1"/>',
    };
    const MODES = [['list', 'Lijst'], ['day', 'Dag'], ['week', 'Schoolweek']];
    let shownMode = null;                            // mode the switch shows while a change is in flight

    function syncSwitch() {
      const sw = sr.querySelector('.mm-vs');
      if (!sw || sw.classList.contains('dragging')) return;
      const mode = shownMode ?? currentMode();
      const idx = MODES.findIndex(([k]) => k === mode);
      sw.querySelector('.mm-vs-knob').style.transform = `translateX(${idx * VS_W}px)`;
      for (const b of sw.querySelectorAll('button')) {
        const on = b.dataset.mode === mode;
        b.classList.toggle('on', on);
        b.setAttribute('aria-checked', String(on));
      }
    }

    function ensureSwitch() {
      const today = sr.querySelector('#today-button');
      if (!today) return;
      if (!today.__mmHome) {
        // the today button in school week: Dag/Lijst afterwards go to today, not to the
        // day you had before school week
        today.__mmHome = true;
        today.addEventListener('click', () => { if (inWeek()) weekdayBeforeWeek = null; }, true);
      }
      let sw = sr.querySelector('.mm-vs');
      if (!sw) sw = buildSwitch();
      if (sw.nextElementSibling !== today) today.before(sw);
      syncSwitch();
    }

    function buildSwitch() {
      const sw = document.createElement('div');
      sw.className = 'mm-vs';
      sw.setAttribute('role', 'radiogroup');
      sw.setAttribute('aria-label', 'Weergave');
      sw.innerHTML = '<div class="mm-vs-knob"></div>' + MODES.map(([k, label]) =>
        `<button type="button" role="radio" data-mode="${k}" aria-label="${label}">` +
        `<svg viewBox="0 0 16 16" fill="currentColor">${ICONS[k]}</svg></button>`).join('');
      const knob = sw.querySelector('.mm-vs-knob');
      let drag = null;
      sw.addEventListener('pointerdown', (e) => {
        const idx = MODES.findIndex(([k]) => k === (shownMode ?? currentMode()));
        drag = { id: e.pointerId, x0: e.clientX, base: idx * VS_W, moved: false };
        sw.setPointerCapture(e.pointerId);
      });
      sw.addEventListener('pointermove', (e) => {
        if (!drag || e.pointerId !== drag.id) return;
        const dx = e.clientX - drag.x0;
        if (!drag.moved && Math.abs(dx) < 4) return;
        drag.moved = true;
        sw.classList.add('dragging');
        knob.style.transform = `translateX(${clamp(drag.base + dx, 0, VS_W * (MODES.length - 1))}px)`;
      });
      const up = (e) => {
        if (!drag || e.pointerId !== drag.id) return;
        const d = drag; drag = null;
        sw.classList.remove('dragging');
        let idx;
        if (d.moved) idx = Math.round(clamp(d.base + e.clientX - d.x0, 0, VS_W * (MODES.length - 1)) / VS_W);
        else {
          const r = sw.getBoundingClientRect();
          idx = clamp(Math.floor((e.clientX - r.left - 3) / VS_W), 0, MODES.length - 1);
        }
        if (e.type === 'pointercancel') { syncSwitch(); return; }
        choose(MODES[idx][0]);
      };
      sw.addEventListener('pointerup', up);
      sw.addEventListener('pointercancel', up);
      return sw;
    }

    // Lijst/Dag go through their own (hidden) menu so the choice is saved to the account
    async function setViewViaMenu(target) {
      m.isSelectViewOpen = true;
      await m.updateComplete;
      const items = sr.querySelectorAll('.menu-container sl-menu sl-menu-item');
      if (items.length >= 2) items[target === 'list' ? 0 : 1].click();
      else { m.isSelectViewOpen = false; m.view = target; }
    }

    // Leaving school week goes to the weekday you had before it, in the week shown.
    // Without one (the app opened in school week): today if that week is this week,
    // else the same weekday as today.
    let weekdayBeforeWeek = null;                   // 0 = Monday
    function dayAfterWeek() {
      const mon = weekStartFor(m.selectedDate), today = day0(new Date());
      if (weekdayBeforeWeek != null) return addDays(mon, weekdayBeforeWeek);
      // this week (on a weekend: the coming one, which is what week view shows) -> today
      return mon.getTime() === weekStartFor(today).getTime() ? today : addDays(mon, (today.getDay() + 6) % 7);
    }
    function goToDate(d) {
      m.selectedDate = new Date(d); m.displayDate = new Date(d);
      m.period = { start: new Date(d), end: new Date(d) };
    }

    function choose(mode, date) {
      if (mode === (shownMode ?? currentMode())) { syncSwitch(); return; }
      haptic();
      const from = currentMode();
      if (mode === 'week' && from !== 'week') weekdayBeforeWeek = (day0(m.selectedDate).getDay() + 6) % 7;
      const back = date ? day0(date) : from === 'week' && mode !== 'week' ? dayAfterWeek() : null;
      shownMode = mode;
      syncSwitch();                                  // knob slides right away
      const target = mode === 'list' ? 'list' : 'day', week = mode === 'week';
      const apply = () => { setWeekMode(week); if (back) goToDate(back); else stripToSelected(); if (shownMode === mode) shownMode = null; };
      if (m.view !== target) {
        pendingSwap = apply;
        setViewViaMenu(target);
      } else {
        crossfade(() => { apply(); m.requestUpdate(); });
      }
    }

    afterRender();
    m.requestUpdate();
  }

  // install it in the page's very first render, before that is drawn: else the strip first shows
  // seven days (and the header Magister's own buttons) for a moment
  {
    const seen = new WeakSet();
    const add = (el) => {
      if (!el || seen.has(el)) return;
      seen.add(el);
      Promise.resolve(el.updateComplete).then(() => { if (el.shadowRoot && !el.__mm) install(el); }).catch((err) => log({ s: 'install', m: String(err) }));
    };
    const inRoot = new MutationObserver(() => add(findMain()));
    const inPage = new MutationObserver(() => {
      const root = document.querySelector('cal-calendar-root');
      if (!root) return;
      const go = () => { if (root.shadowRoot && !seen.has(root)) { seen.add(root); inRoot.observe(root.shadowRoot, { childList: true, subtree: true }); add(findMain()); } };
      go();
      if (!seen.has(root)) Promise.resolve(root.updateComplete).then(go);
    });
    inPage.observe(document, { childList: true, subtree: true });
    setTimeout(() => { inPage.disconnect(); inRoot.disconnect(); }, 60000);
  }

  const tick = () => { const m = findMain(); if (m) { install(m); m.__mmTick?.(); } };
  tick();
  // attach quickly when the agenda first appears, then check now and then
  const fast = setInterval(tick, 100);
  setTimeout(() => clearInterval(fast), 8000);
  setInterval(tick, 700);
})();
