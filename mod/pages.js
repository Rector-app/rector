// Rector: tweaks for web module pages other than the agenda.
//  - Afwezigheid (att-absence-dashboard-mobile): the overview ("Afwezigheidsoverzicht",
//    att-absence-lesson-registration-overview) is shown right on the page, instead of
//    a big "Overzicht" tile you have to tap first. Other tiles (e.g. reporting
//    absence), if the school has them, stay above it.
(() => {
  if (window.__mmPages) return;
  window.__mmPages = true;

  // timing notes for the app's log (nl.magistermod.Inject, "web:"), to see when what happens
  const notes = [];
  const note = (what) => notes.push(what + ' @' + Math.round(performance.now()));
  setTimeout(() => { try { window.bridge?.invokeAction('mm:log:' + location.search.slice(0, 80) + ' | ' + notes.join(', ')); } catch {} }, 6000);
  note('pages.js' + (customElements.get('att-absence-dashboard-mobile') ? ' (dashboard already defined)' : ''));

  const sheet = (css) => { const s = new CSSStyleSheet(); s.replaceSync(css); return s; };
  const DASH_CSS = sheet(`
    /* the Overzicht tile (calendar-check icon): the overview itself is below */
    mc-nav-tile:has(sl-icon[name="fad-calendar-check"]) { display: none !important; }
    .wrapper[mm-empty] { display: none !important; }
    .wrapper { min-block-size: 0 !important; block-size: auto !important; }
    ::slotted(att-absence-lesson-registration-overview) { display: block; }
  `);

  function absence(dash) {
    const sr = dash.shadowRoot;
    if (sr && !sr.adoptedStyleSheets.includes(DASH_CSS)) sr.adoptedStyleSheets = [...sr.adoptedStyleSheets, DASH_CSS];
    if (!sr || !dash.tiles) return;                       // tiles not loaded yet
    if (!dash.__mmNoted) { dash.__mmNoted = true; note('tiles'); }
    if (!dash.tiles.absenceOverview) return;              // the school has no overview
    // the overview goes in as a child of the dashboard (so its events, like opening a
    // report's details, still reach the app through the dashboard), shown in a slot
    if (!sr.querySelector('slot[data-mm]')) {
      const slot = document.createElement('slot');
      slot.dataset.mm = '';
      sr.append(slot);
    }
    // no other tiles than Overzicht: no tile area at all (nested :has() isn't allowed in CSS)
    const wrap = sr.querySelector('.wrapper');
    if (wrap) {
      const tiles = [...wrap.querySelectorAll('mc-nav-tile')];
      const empty = tiles.every((t) => t.querySelector('sl-icon[name="fad-calendar-check"]'));
      if (wrap.hasAttribute('mm-empty') !== empty) wrap.toggleAttribute('mm-empty', empty);
    }
    let ov = dash.querySelector(':scope > att-absence-lesson-registration-overview');
    if (!ov) {
      if (!customElements.get('att-absence-lesson-registration-overview')) return;
      ov = document.createElement('att-absence-lesson-registration-overview');
      ov.studentId = dash.studentId;
      ov.firstname = dash.firstname;
      ov.studentZenId = dash.studentZenId;
      ov.viewAsStudent = dash.viewAsStudent;
      dash.append(ov);
      // pull to refresh / refresh: the overview too
      const orig = dash.requestDataRefresh;
      dash.requestDataRefresh = async function () {
        const r = orig?.apply(this, arguments);
        try { await ov.requestDataRefresh?.(); } catch {}
        return r;
      };
    }
  }

  // Apply in the component's own render (no frame with the big tile): our stylesheet
  // goes into its class before the first one is made, and every update re-applies.
  // The class is patched when it's defined (we run before the page's modules load);
  // the periodic check below is the fallback.
  function patchDashboard(C) {
    if (!C || C.__mm) return;
    C.__mm = true;
    try { if (Array.isArray(C.elementStyles)) C.elementStyles.push(DASH_CSS); } catch {}
    const orig = C.prototype.updated;
    C.prototype.updated = function (changed) {
      orig?.call(this, changed);
      try { absence(this); } catch (e) { console.warn('mm absence', e); }
    };
  }
  const define = customElements.define;
  customElements.define = function (name, C, opts) {
    if (name === 'att-absence-dashboard-mobile') {
      note('define');
      // after define, so Lit has made elementStyles; before any element is upgraded,
      // patch the prototype now and the styles via finalize()
      try { C.finalize?.(); } catch {}
      patchDashboard(C);
    }
    return define.call(this, name, C, opts);
  };
  patchDashboard(customElements.get('att-absence-dashboard-mobile'));

  // the page may sit inside other components' shadow roots
  function findAll(root, sel, out = [], depth = 0) {
    for (const el of root.querySelectorAll(sel)) out.push(el);
    if (depth < 4) for (const el of root.querySelectorAll('*')) if (el.shadowRoot) findAll(el.shadowRoot, sel, out, depth + 1);
    return out;
  }
  const tick = () => {
    if (!location.href.includes('attendance') && !document.querySelector('att-absence-dashboard-mobile')
        && !customElements.get('att-absence-dashboard-mobile')) return;
    for (const dash of findAll(document, 'att-absence-dashboard-mobile')) {
      try { absence(dash); } catch (e) { console.warn('mm absence', e); }
    }
  };
  tick();
  // a dashboard that appears: right away (also when this script came after its definition)
  const mo = new MutationObserver(() => {
    const dash = document.querySelector('att-absence-dashboard-mobile');
    if (!dash || dash.__mmSeen) return;
    dash.__mmSeen = true;
    note('element' + (dash.shadowRoot ? ' (rendered)' : ''));
    patchDashboard(customElements.get('att-absence-dashboard-mobile'));
    absence(dash);
  });
  mo.observe(document, { childList: true, subtree: true });
  setTimeout(() => mo.disconnect(), 15000);
  setInterval(tick, 1000);
})();
