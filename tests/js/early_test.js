// mod/early.js: what the agenda asks and what it passes on to the widget.
const src = await Deno.readTextFile(new URL('../../mod/early.js', import.meta.url));
const eq = (a, b, m) => { if (JSON.stringify(a) !== JSON.stringify(b)) throw new Error(`${m}: ${JSON.stringify(a)} instead of ${JSON.stringify(b)}`); };
const LESSONS = { Items: [
  { Id: 1, Start: '2026-12-21T08:30:00Z', Einde: '2026-12-21T09:20:00Z', Status: 1, Omschrijving: 'x', Docenten: [{ Naam: 'R. Voorbeeld', Docentcode: 'voo' }], Lokalen: [{ Naam: 'A1' }], Vakken: [{ Naam: 'wiskunde' }] },
  { Id: 2, Start: '2026-12-22T08:30:00Z', Einde: '2026-12-22T09:20:00Z', Status: 5, Omschrijving: 'y' }] };

function page(kept = {}) {
  const ticks = [], asked = [], sent = [], timers = [], store = new Map(Object.entries(kept));
  class FakeDate extends Date { constructor(...a) { a.length ? super(...a) : super('2026-12-21T07:00:00Z'); } static now() { return +new Date('2026-12-21T07:00:00Z'); } }
  const win = { __mmAccount: 'me', bridge: { invokeAction: (m) => sent.push(m) },
    fetch: (u) => { asked.push(String(u)); return Promise.resolve(new Response(JSON.stringify(LESSONS), { headers: { 'Content-Type': 'application/json' } })); } };
  const env = { window: win, Date: FakeDate, navigator: { onLine: true }, location: { href: 'https://app.test/web-in-app/x', pathname: '/web-in-app/x' },
    localStorage: { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, String(v)), removeItem: (k) => store.delete(k) },
    document: { addEventListener() {}, body: null }, indexedDB: { open: () => ({}) }, addEventListener() {},
    setInterval: (f) => { ticks.push(f); return ticks.length; }, clearInterval() {}, setTimeout: (f, ms) => { if (ms < 1000) { const t = setTimeout(f, 0); timers.push(t); return t; } return 0; }, clearTimeout };
  new Function(...Object.keys(env), src)(...Object.values(env));
  return { win, asked, sent, store, tick: () => ticks.forEach((f) => f()) };
}
const URL_ = 'https://s.magister.net/api/personen/5/afspraken?status=1&van=2026-12-21&tot=2026-12-28';

Deno.test('lessons are asked with the cancelled ones, and those are marked', async () => {
  const p = page();
  const r = await (await p.win.fetch(URL_)).json();
  eq(p.asked, ['https://s.magister.net/api/personen/5/afspraken?van=2026-12-21&tot=2026-12-28'], 'request');
  eq([r.Items.length, [...p.win.__mmCancelled]], [2, [2]], 'cancelled');
});
Deno.test('the widget gets teachers and rooms', async () => {
  const p = page();
  await p.win.fetch(URL_);
  const m = JSON.parse(p.sent.find((x) => x.startsWith('mm:lessons:')).slice(11));
  eq([m.items[0].Docenten[0].Naam, m.items[0].Lokalen[0].Naam], ['R. Voorbeeld', 'A1'], 'lesson');
});
Deno.test("another account's cached weeks go away, your own stay", () => {
  eq(page({ 'mm-account': 'other', 'mm-evcache': '{}' }).store.has('mm-evcache'), false, 'other');
  eq(page({ 'mm-account': 'me', 'mm-evcache': '{}' }).store.has('mm-evcache'), true, 'own');
});

const ACCOUNT = 'https://s.magister.net/api/account?noCache=1', VIEW = 'https://s.magister.net/api/m6/personen/5/instellingen/mobiel?filter=agendaSetting&nocache=2';
const known = (acc, days = 1) => ({ 'mm-account': acc, 'mm-start': JSON.stringify({ acc, items: {
  'https://s.magister.net/api/account': { at: +new Date('2026-12-21T07:00:00Z') - days * 864e5, body: '{"who":"known"}' } } }) });
Deno.test('a start does not wait for who you are when that is known', async () => {
  const p = page(known('me'));
  eq(await (await p.win.fetch(ACCOUNT)).json(), { who: 'known' }, 'first answer');
  eq(p.asked, [], 'nothing asked yet');
  await p.win.fetch(ACCOUNT);
  eq(p.asked.length, 1, 'asked again: the real answer');
});
Deno.test("what is known of another account, or too old, isn't used", async () => {
  for (const [who, kept] of [['other', known('other')], ['old', known('me', 20)]]) {
    const p = page(kept);
    await p.win.fetch(ACCOUNT);
    eq(p.asked.length, 1, who);
  }
});
Deno.test('a newly chosen view is what the next start gets', async () => {
  const p = page({ 'mm-account': 'me' });
  await p.win.fetch(VIEW, { method: 'POST', body: '{"name":"agendaSetting","value":"x"}' });
  const kept = JSON.parse(p.store.get('mm-start')).items['https://s.magister.net/api/m6/personen/5/instellingen/mobiel'];
  eq(kept.body, '{"items":[{"name":"agendaSetting","value":"x"}]}', 'kept');
});
Deno.test('a lesson that goes on after all is no longer marked as cancelled', async () => {
  const again = page();
  again.win.__mmCancelled.add(1);
  await again.win.fetch(URL_);
  eq([...again.win.__mmCancelled], [2], 'cancelled');
});
Deno.test('lessons and absences asked at the same moment both go out at once', async () => {
  const p = page();
  const absences = 'https://s.magister.net/api/personen/5/absenties?van=2026-12-21&tot=2026-12-28';
  const both = [p.win.fetch(URL_), p.win.fetch(absences)];
  await Promise.resolve(); await Promise.resolve();
  eq(p.asked.length, 2, 'asked without waiting');
  await Promise.all(both);
});
Deno.test('the token is asked once, until the server refuses it', async () => {
  const jwt = (exp) => 'x.' + btoa(JSON.stringify({ exp })) + '.y', now = +new Date('2026-12-21T07:00:00Z') / 1000;
  for (const [left, times] of [[3600, 1], [100, 2]]) {
    const p = page();
    let asked = 0;
    p.win.setAccessToken = () => {};
    p.win.requestAccessToken = () => { asked++; p.win.setAccessToken(jwt(now + left)); return Promise.resolve(jwt(now + left)); };
    p.tick();
    await p.win.requestAccessToken(); await p.win.requestAccessToken();
    eq(asked, times, `${left} s left`);
  }
});
