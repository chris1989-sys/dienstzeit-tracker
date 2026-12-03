// Pruefsammlung fuer die Sicherheitsregeln (database.rules.json).
// Start: npm test  (startet den Datenbank-Emulator und danach diese Tests)
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const { initializeTestEnvironment, assertFails, assertSucceeds } = require('@firebase/rules-unit-testing');

const NOW = { '.sv': 'timestamp' };
const HOUR = 3600 * 1000;

let env;

test.before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-dienstzeit',
    database: { rules: fs.readFileSync(path.join(__dirname, '..', 'database.rules.json'), 'utf8') },
  });
});
test.after(async () => { await env.cleanup(); });
test.beforeEach(async () => { await env.clearDatabase(); });

const db = (uid) => env.authenticatedContext(uid).database();
const anon = () => env.unauthenticatedContext().database();
const admin = (fn) => env.withSecurityRulesDisabled((ctx) => fn(ctx.database()));
const read = (database, p) => database.ref(p).once('value');

/** Konto anlegen wie die App: Code reservieren, Einstellungen und Name in einem Schritt. */
function registerUpdate(uid, code, name) {
  return {
    [`codes/${code}`]: uid,
    [`users/${uid}/code`]: code,
    [`users/${uid}/notify`]: 'always',
    [`users/${uid}/visible`]: true,
    [`profiles/${uid}/name`]: name,
  };
}
const register = (uid, code, name) => assertSucceeds(db(uid).ref().update(registerUpdate(uid, code, name)));

const requestUpdate = (from, fromCode, fromName, toCode) => ({
  [`requests/${toCode}/${from}`]: { name: fromName, code: fromCode, ts: NOW },
  [`users/${from}/outgoing/${toCode}`]: NOW,
});
const sendRequest = (from, fromCode, fromName, toCode) =>
  assertSucceeds(db(from).ref().update(requestUpdate(from, fromCode, fromName, toCode)));

const acceptUpdate = (me, myCode, from) => ({
  [`friends/${me}/${from}`]: true,
  [`friends/${from}/${me}`]: true,
  [`requests/${myCode}/${from}`]: null,
});
const accept = (me, myCode, from) => assertSucceeds(db(me).ref().update(acceptUpdate(me, myCode, from)));

/** Anna (111111) und Ben (222222) sind bestaetigte Freunde, Cem (333333) ist Dritter. */
async function threeUsers({ friends = true } = {}) {
  await register('anna', '111111', 'Anna');
  await register('ben', '222222', 'Ben');
  await register('cem', '333333', 'Cem');
  if (friends) {
    await sendRequest('anna', '111111', 'Anna', '222222');
    await accept('ben', '222222', 'anna');
  }
}

// ------------------------------------------------------------------ Konto und Code

test('Konto anlegen: Code, Einstellungen und Name in einem Schritt', async () => {
  await register('anna', '111111', 'Anna');
  const own = await assertSucceeds(read(db('anna'), 'users/anna'));
  assert.deepStrictEqual(own.val(), { code: '111111', notify: 'always', visible: true });
});

test('Code: nur beide Eintraege zusammen', async () => {
  await assertFails(db('anna').ref('codes/111111').set('anna'));
  await assertFails(db('anna').ref('users/anna/code').set('111111'));
});

test('Code: nicht fuer andere, nicht doppelt, kein zweiter', async () => {
  await assertFails(db('anna').ref().update({ 'codes/111111': 'ben', 'users/ben/code': '111111' }));
  await assertFails(db('anna').ref().update({ 'codes/111111': 'ben', 'users/anna/code': '111111' }));
  await register('anna', '111111', 'Anna');
  // vergebener Code
  await assertFails(db('ben').ref().update(registerUpdate('ben', '111111', 'Ben')));
  // zweiter Code fuer dasselbe Konto
  await assertFails(db('anna').ref().update({ 'codes/444444': 'anna' }));
  await assertFails(db('anna').ref().update({ 'codes/444444': 'anna', 'users/anna/code': '444444' }));
  // fremden Code ueberschreiben oder loeschen
  await assertFails(db('ben').ref('codes/111111').set('ben'));
  await assertFails(db('ben').ref('codes/111111').remove());
});

test('Code: nur sechs Ziffern ohne fuehrende Null', async () => {
  for (const bad of ['012345', '12345', '1234567', 'abcdef', '12 456']) {
    await assertFails(db('anna').ref().update(registerUpdate('anna', bad, 'Anna')));
  }
});

test('Code-Verzeichnis ist fuer niemanden lesbar', async () => {
  await register('anna', '111111', 'Anna');
  await assertFails(read(db('anna'), 'codes/111111'));
  await assertFails(read(db('ben'), 'codes/111111'));
  await assertFails(read(anon(), 'codes/111111'));
  await assertFails(read(db('anna'), 'codes'));
});

test('Code freigeben: nur vollstaendig und nur bei leerem Eingang', async () => {
  await threeUsers({ friends: false });
  // nur eine der beiden Stellen loeschen
  await assertFails(db('anna').ref('users/anna/code').remove());
  await assertFails(db('anna').ref('users/anna').remove());
  await assertFails(db('anna').ref('codes/111111').remove());
  // Code direkt aendern
  await assertFails(db('anna').ref().update({ 'codes/111111': null, 'codes/444444': 'anna', 'users/anna/code': '444444' }));
  // offene Anfrage im Eingang: Code darf nicht frei werden (sonst erbt sie der naechste Inhaber)
  await sendRequest('ben', '222222', 'Ben', '111111');
  await assertFails(db('anna').ref().update({ 'codes/111111': null, 'users/anna/code': null }));
  await assertSucceeds(db('anna').ref().update({ 'codes/111111': null, 'users/anna/code': null, 'requests/111111': null }));
  // danach ist der Code wieder frei
  await assertSucceeds(db('cem').ref().update({ 'codes/333333': null, 'users/cem/code': null }));
  await assertSucceeds(db('cem').ref().update({ 'codes/111111': 'cem', 'users/cem/code': '111111' }));
});

// ------------------------------------------------------------------ private Einstellungen

test('Einstellungen: nur der Nutzer selbst', async () => {
  await register('anna', '111111', 'Anna');
  await assertFails(read(db('ben'), 'users/anna'));
  await assertFails(read(db('ben'), 'users/anna/code'));
  await assertFails(read(anon(), 'users/anna'));
  await assertFails(db('ben').ref('users/anna/notify').set('off'));
  await assertFails(anon().ref('users/anna/notify').set('off'));
});

test('Einstellungen: nur gueltige Werte und bekannte Felder', async () => {
  await register('anna', '111111', 'Anna');
  const a = db('anna');
  for (const mode of ['off', 'always', 'onDuty']) await assertSucceeds(a.ref('users/anna/notify').set(mode));
  await assertFails(a.ref('users/anna/notify').set('manchmal'));
  await assertFails(a.ref('users/anna/visible').set('ja'));
  await assertSucceeds(a.ref('users/anna/visible').set(false));
  await assertFails(a.ref('users/anna/admin').set(true));
  await assertSucceeds(a.ref('users/anna/devices/fid_Anna-1').set({ platform: 'android', updatedAt: NOW }));
  await assertFails(a.ref('users/anna/devices/fid_Anna-1').set({ updatedAt: NOW }));
  await assertFails(a.ref('users/anna/devices/fid_Anna-1').set({ platform: 'android', extra: 1 }));
  // seit 1.7.3: Fassung der App (v), damit der Push-Dienst weiss, welche Nachrichten sie kennt
  await assertSucceeds(a.ref('users/anna/devices/fid_Anna-1').set({ platform: 'web', v: 2, updatedAt: NOW }));
  for (const v of [0, 1.5, 100, '2', true]) await assertFails(a.ref('users/anna/devices/fid_Anna-1').set({ platform: 'web', v, updatedAt: NOW }));
  await assertFails(a.ref('users/anna/devices/' + 'x'.repeat(65)).set({ platform: 'android' }));
  await assertFails(a.ref('users/anna/devices/mit leerzeichen').set({ platform: 'android' }));
  await assertSucceeds(a.ref('users/anna/devices/fid_Anna-1').remove());
});

// ------------------------------------------------------------------ Anzeigename

test('Name: 1 bis 30 Zeichen, nur vom Nutzer selbst', async () => {
  await register('anna', '111111', 'Anna');
  await assertSucceeds(db('anna').ref('profiles/anna/name').set('A'));
  await assertSucceeds(db('anna').ref('profiles/anna/name').set('x'.repeat(30)));
  await assertFails(db('anna').ref('profiles/anna/name').set(''));
  await assertFails(db('anna').ref('profiles/anna/name').set('x'.repeat(31)));
  await assertFails(db('anna').ref('profiles/anna/name').set(42));
  await assertFails(db('anna').ref('profiles/anna/mail').set('a@b.c'));
  await assertFails(db('ben').ref('profiles/anna/name').set('Hack'));
});

test('Name: lesbar nur fuer bestaetigte Freunde', async () => {
  await threeUsers();
  assert.strictEqual((await assertSucceeds(read(db('ben'), 'profiles/anna'))).val().name, 'Anna');
  assert.strictEqual((await assertSucceeds(read(db('anna'), 'profiles/ben'))).val().name, 'Ben');
  await assertSucceeds(read(db('anna'), 'profiles/anna'));
  await assertFails(read(db('cem'), 'profiles/anna'));
  await assertFails(read(anon(), 'profiles/anna'));
});

// ------------------------------------------------------------------ Anfragen

test('Anfrage: nur an vorhandene, fremde Codes', async () => {
  await threeUsers({ friends: false });
  await assertFails(db('anna').ref().update(requestUpdate('anna', '111111', 'Anna', '999999')));
  await assertFails(db('anna').ref().update(requestUpdate('anna', '111111', 'Anna', '111111')));
  await sendRequest('anna', '111111', 'Anna', '222222');
});

test('Anfrage: Name, eigener Code und Zeit muessen stimmen', async () => {
  await threeUsers({ friends: false });
  const a = db('anna');
  await assertFails(a.ref('requests/222222/anna').set({ name: 'Chef', code: '111111', ts: NOW }));
  await assertFails(a.ref('requests/222222/anna').set({ name: 'Anna', code: '333333', ts: NOW }));
  await assertFails(a.ref('requests/222222/anna').set({ name: 'Anna', code: '111111', ts: 12345 }));
  await assertFails(a.ref('requests/222222/anna').set({ name: 'Anna', code: '111111' }));
  await assertFails(a.ref('requests/222222/anna').set({ name: 'Anna', code: '111111', ts: NOW, extra: true }));
  // im Namen eines anderen
  await assertFails(a.ref('requests/222222/cem').set({ name: 'Cem', code: '333333', ts: NOW }));
  await assertFails(a.ref('requests/222222/cem').set({ name: 'Anna', code: '111111', ts: NOW }));
});

test('Anfrage: ohne Konto nicht moeglich', async () => {
  await register('ben', '222222', 'Ben');
  await assertFails(db('neu').ref('requests/222222/neu').set({ name: 'Neu', code: '555555', ts: NOW }));
  await assertFails(anon().ref('requests/222222/x').set({ name: 'X', code: '555555', ts: NOW }));
});

test('Anfrage: lesen duerfen nur Empfaenger und Absender', async () => {
  await threeUsers({ friends: false });
  await sendRequest('anna', '111111', 'Anna', '222222');
  const inbox = await assertSucceeds(read(db('ben'), 'requests/222222'));
  assert.deepStrictEqual(Object.keys(inbox.val()), ['anna']);
  assert.strictEqual(inbox.val().anna.name, 'Anna');
  assert.strictEqual(inbox.val().anna.code, '111111');
  await assertSucceeds(read(db('anna'), 'requests/222222/anna'));
  await assertFails(read(db('anna'), 'requests/222222'));
  await assertFails(read(db('cem'), 'requests/222222'));
  await assertFails(read(db('cem'), 'requests/222222/anna'));
  await assertFails(read(db('ben'), 'requests'));
  await assertFails(read(anon(), 'requests/222222'));
});

test('Anfrage: zurueckziehen (Absender) und ablehnen (Empfaenger), sonst niemand', async () => {
  await threeUsers({ friends: false });
  await sendRequest('anna', '111111', 'Anna', '222222');
  await assertFails(db('cem').ref('requests/222222/anna').remove());
  await assertFails(db('cem').ref('requests/222222').remove());
  await assertSucceeds(db('anna').ref('requests/222222/anna').remove());
  await sendRequest('anna', '111111', 'Anna', '222222');
  await assertSucceeds(db('ben').ref('requests/222222/anna').remove());
  // Empfaenger darf fremde Anfragen nicht veraendern, nur loeschen
  await sendRequest('anna', '111111', 'Anna', '222222');
  await assertFails(db('ben').ref('requests/222222/anna/name').set('Ben war hier'));
});

test('Anfrage: nicht an jemanden, mit dem man schon befreundet ist', async () => {
  await threeUsers();
  await assertFails(db('anna').ref().update(requestUpdate('anna', '111111', 'Anna', '222222')));
  await assertFails(db('ben').ref().update(requestUpdate('ben', '222222', 'Ben', '111111')));
});

// ------------------------------------------------------------------ Freundschaften

test('Annehmen: beide Richtungen entstehen, jeder liest nur die eigene Liste', async () => {
  await threeUsers();
  assert.deepStrictEqual((await assertSucceeds(read(db('anna'), 'friends/anna'))).val(), { ben: true });
  assert.deepStrictEqual((await assertSucceeds(read(db('ben'), 'friends/ben'))).val(), { anna: true });
  await assertFails(read(db('anna'), 'friends/ben'));
  await assertFails(read(db('cem'), 'friends/anna'));
  await assertFails(read(db('anna'), 'friends'));
  // die Anfrage ist danach weg
  assert.strictEqual((await assertSucceeds(read(db('ben'), 'requests/222222'))).val(), null);
});

test('Freundschaft ohne Anfrage ist nicht moeglich', async () => {
  await threeUsers({ friends: false });
  await assertFails(db('cem').ref().update({ 'friends/cem/anna': true, 'friends/anna/cem': true }));
  await assertFails(db('cem').ref('friends/cem/anna').set(true));
  await assertFails(db('cem').ref('friends/anna/cem').set(true));
});

test('Der Absender kann seine eigene Anfrage nicht selbst annehmen', async () => {
  await threeUsers({ friends: false });
  await sendRequest('anna', '111111', 'Anna', '222222');
  await assertFails(db('anna').ref().update({ 'friends/anna/ben': true, 'friends/ben/anna': true }));
  await assertFails(db('anna').ref().update(acceptUpdate('anna', '111111', 'ben')));
});

test('Annehmen: nur beide Richtungen zugleich, nur der Empfaenger, nur der Wert true', async () => {
  await threeUsers({ friends: false });
  await sendRequest('anna', '111111', 'Anna', '222222');
  await assertFails(db('ben').ref('friends/ben/anna').set(true));
  await assertFails(db('ben').ref('friends/anna/ben').set(true));
  await assertFails(db('cem').ref().update({ 'friends/ben/anna': true, 'friends/anna/ben': true }));
  await assertFails(db('ben').ref().update({ 'friends/ben/anna': 'ja', 'friends/anna/ben': 'ja' }));
  // Ben darf sich mit der Anfrage von Anna nicht mit Cem verbinden
  await assertFails(db('ben').ref().update({ 'friends/ben/cem': true, 'friends/cem/ben': true }));
  await accept('ben', '222222', 'anna');
});

test('Freundschaft loesen: jede Seite, aber nur beide Richtungen zugleich', async () => {
  await threeUsers();
  await assertFails(db('anna').ref('friends/anna/ben').remove());
  await assertFails(db('anna').ref('friends/ben/anna').remove());
  await assertFails(db('cem').ref().update({ 'friends/anna/ben': null, 'friends/ben/anna': null }));
  await assertSucceeds(db('anna').ref().update({ 'friends/anna/ben': null, 'friends/ben/anna': null }));
  // danach sieht keiner mehr den anderen
  await assertFails(read(db('ben'), 'profiles/anna'));
  await assertFails(read(db('anna'), 'status/ben'));
  // und die andere Seite kann es genauso
  await sendRequest('ben', '222222', 'Ben', '111111');
  await accept('anna', '111111', 'ben');
  await assertSucceeds(db('ben').ref().update({ 'friends/anna/ben': null, 'friends/ben/anna': null }));
});

// ------------------------------------------------------------------ Dienststatus

test('Status: schreibt nur der Nutzer, lesen nur er und bestaetigte Freunde', async () => {
  await threeUsers();
  const since = Date.now() - 2 * HOUR;
  await assertSucceeds(db('anna').ref('status/anna').set({ state: 'onDuty', since }));
  assert.strictEqual((await assertSucceeds(read(db('ben'), 'status/anna'))).val().since, since);
  await assertSucceeds(read(db('anna'), 'status/anna'));
  await assertFails(read(db('cem'), 'status/anna'));
  await assertFails(read(anon(), 'status/anna'));
  await assertFails(db('ben').ref('status/anna').set({ state: 'onDuty', since }));
  await assertFails(db('ben').ref('status/anna').remove());
  await assertFails(anon().ref('status/anna').remove());
  await assertSucceeds(db('anna').ref('status/anna').remove());
});

test('Status: kein Sammelzugriff, auch nicht fuer Freunde', async () => {
  await threeUsers();
  await assertSucceeds(db('anna').ref('status/anna').set({ state: 'onDuty', since: Date.now() }));
  for (const who of [db('anna'), db('ben'), db('cem'), anon()]) {
    await assertFails(read(who, 'status'));
    await assertFails(who.ref('status').orderByChild('since').limitToFirst(5).once('value'));
  }
});

test('Status: nur gueltige Inhalte', async () => {
  await register('anna', '111111', 'Anna');
  const a = db('anna');
  const now = Date.now();
  await assertSucceeds(a.ref('status/anna').set({ state: 'onDuty', since: now - 9 * HOUR }));
  await assertSucceeds(a.ref('status/anna').set({ state: 'onDuty', since: now - 10.5 * HOUR })); // endet erst nach 10:45 Std.
  await assertSucceeds(a.ref('status/anna').set({ state: 'onDuty', since: now + 5 * 60 * 1000 }));
  // aufgerundeter Dienstbeginn (bis 30 Minuten) plus 15 Minuten Uhren-Toleranz
  await assertSucceeds(a.ref('status/anna').set({ state: 'onDuty', since: now + 44 * 60 * 1000 }));
  await assertFails(a.ref('status/anna').set({ state: 'onDuty', since: now + 46 * 60 * 1000 }));
  await assertFails(a.ref('status/anna').set({ state: 'onDuty', since: now + HOUR }));
  await assertFails(a.ref('status/anna').set({ state: 'onDuty', since: now - 11.1 * HOUR }));
  await assertFails(a.ref('status/anna').set({ state: 'frei', since: now }));
  await assertFails(a.ref('status/anna').set({ state: 'onDuty' }));
  await assertFails(a.ref('status/anna').set({ since: now }));
  await assertFails(a.ref('status/anna').set({ state: 'onDuty', since: 'heute' }));
  await assertFails(a.ref('status/anna').set({ state: 'onDuty', since: now, ort: 'A7' }));
  await assertFails(a.ref('status/anna').set(true));
});

test('Status: eine einseitige Verbindung reicht nicht zum Lesen', async () => {
  await threeUsers({ friends: false });
  await assertSucceeds(db('anna').ref('status/anna').set({ state: 'onDuty', since: Date.now() }));
  // Zustand, den keine App herstellen kann - hier mit Admin-Rechten erzwungen
  await admin((d) => d.ref('friends/cem/anna').set(true));
  await assertFails(read(db('cem'), 'status/anna'));
  await assertFails(read(db('cem'), 'profiles/anna'));
  await admin((d) => d.ref('friends/cem/anna').remove());
  await admin((d) => d.ref('friends/anna/cem').set(true));
  await assertFails(read(db('cem'), 'status/anna'));
});

// ------------------------------------------------------------------ kein Sammelzugriff, Push-Merkliste

test('Oberste Ebenen sind fuer niemanden lesbar oder beschreibbar', async () => {
  await threeUsers();
  for (const who of [db('anna'), anon()]) {
    for (const p of ['/', 'users', 'profiles', 'status', 'friends', 'requests', 'codes', 'pushState', 'shift', 'history', 'shiftPush']) {
      await assertFails(read(who, p));
    }
    await assertFails(who.ref('irgendwas').set(1));
    await assertFails(who.ref('users').set(null));
    await assertFails(who.ref('status').set(null));
    await assertFails(who.ref('friends/anna').set(null));
    await assertFails(who.ref('shift').set(null));
    await assertFails(who.ref('history').set(null));
  }
});

test('Merklisten des Push-Dienstes sind fuer Apps gesperrt', async () => {
  await register('anna', '111111', 'Anna');
  await admin((d) => d.ref('pushState/anna').set(123));
  await admin((d) => d.ref('shiftPush/anna').set({ start: 123, half: true }));
  for (const p of ['pushState/anna', 'shiftPush/anna']) {
    await assertFails(read(db('anna'), p));
    await assertFails(db('anna').ref(p).set(1));
    await assertFails(db('anna').ref(p).remove());
  }
});

// ------------------------------------------------------------------ Konto loeschen

test('Konto loeschen: ein Schritt entfernt alles, was dem Nutzer gehoert', async () => {
  await threeUsers();
  await assertSucceeds(db('anna').ref('status/anna').set({ state: 'onDuty', since: Date.now() }));
  await assertSucceeds(db('anna').ref('users/anna/devices/g1').set({ platform: 'android', updatedAt: NOW }));
  await sendRequest('cem', '333333', 'Cem', '111111'); // offene Anfrage an Anna
  await register('dora', '444444', 'Dora');
  await sendRequest('anna', '111111', 'Anna', '444444'); // offene Anfrage von Anna
  const start = Date.now() - 2 * HOUR;
  await assertSucceeds(db('anna').ref('shift/anna').set({ start, pannen: 1, updatedAt: start }));
  await assertSucceeds(db('anna').ref('history/anna/' + (start - 24 * HOUR)).set({ start: start - 24 * HOUR, end: start - 16 * HOUR, pannen: 3 }));
  await assertSucceeds(db('anna').ref('settings/anna').set({ pannen: { fehlfahrt: true }, sepa: true, updatedAt: start }));

  await assertSucceeds(db('anna').ref().update({
    'status/anna': null,
    'settings/anna': null,
    'shift/anna': null,
    'history/anna': null,
    'profiles/anna': null,
    'users/anna': null,
    'codes/111111': null,
    'requests/111111': null,
    'requests/444444/anna': null,
    'friends/anna/ben': null,
    'friends/ben/anna': null,
  }));

  await admin(async (d) => {
    const all = (await d.ref().once('value')).val();
    assert.strictEqual(JSON.stringify(all).includes('anna'), false, 'es ist noch etwas von anna uebrig');
    assert.strictEqual(all.codes['111111'], undefined);
    assert.strictEqual(all.friends, undefined);
    assert.deepStrictEqual(Object.keys(all.users).sort(), ['ben', 'cem', 'dora']);
  });
  // Ben sieht Anna nicht mehr
  await assertFails(read(db('ben'), 'status/anna'));
});

// ------------------------------------------------------------------ laufender Dienst (Web-App)

const shiftAt = (start, more = {}) => ({ start, pannen: 0, updatedAt: start, ...more });

test('Laufender Dienst: nur der Nutzer selbst liest und schreibt - auch Freunde nicht', async () => {
  await threeUsers();
  const start = Date.now();
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(start)));
  assert.deepStrictEqual((await assertSucceeds(read(db('anna'), 'shift/anna'))).val(), shiftAt(start));
  await assertFails(read(db('ben'), 'shift/anna'));   // bestaetigter Freund
  await assertFails(read(db('cem'), 'shift/anna'));
  await assertFails(read(anon(), 'shift/anna'));
  await assertFails(db('ben').ref('shift/anna').set(shiftAt(start)));
  await assertFails(db('ben').ref('shift/anna/pannen').set(5));
  await assertFails(db('ben').ref('shift/anna').remove());
  await assertFails(anon().ref('shift/anna').set(shiftAt(start)));
  // Zaehler aendern und Dienst beenden
  await assertSucceeds(db('anna').ref('shift/anna').update({ pannen: 2, updatedAt: Date.now() }));
  await assertSucceeds(db('anna').ref('shift/anna').remove());
});

test('Laufender Dienst: Zeiten kommen vom Geraet und duerfen spaeter eintreffen', async () => {
  const now = Date.now();
  // offline begonnen, erst Stunden spaeter uebertragen
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(now - 3 * HOUR, { pannen: 2, updatedAt: now - 2 * HOUR })));
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(now - 10 * HOUR)));
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(now - 10.7 * HOUR)));       // laeuft bis 10:45 Std.
  // leicht vorgehende Uhr wird geduldet
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(now + 10 * 60 * 1000)));
  // Dienstbeginn auf die naechste halbe Stunde aufgerundet: Beginn bis 30 Minuten nach der Eingabe
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(now + 29 * 60 * 1000, { updatedAt: now })));
  // ... und dazu eine vorgehende Uhr des Geraets
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(now + 40 * 60 * 1000, { updatedAt: now + 10 * 60 * 1000 })));
  // nachtraeglich um Stunden frueher gelegt (zu spaet angemeldet)
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(now - 2 * HOUR, { updatedAt: now })));
});

test('Laufender Dienst: Zaehler fuer Unterkategorien, Mitgliedschaften und SEPA', async () => {
  const now = Date.now();
  const full = shiftAt(now - HOUR, {
    pannen: 5,
    pannenDetail: { weiterfahrt: 2, abschleppenPhz: 1, batterien: 1 },
    mitglieder: 4,
    mitgliederDetail: { kind: 1, plusPartner: 2, upgradePremium: 1 },
    sepa: 3,
    updatedAt: now,
  });
  await assertSucceeds(db('anna').ref('shift/anna').set(full));
  assert.deepStrictEqual((await read(db('anna'), 'shift/anna')).val(), full);
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(now, { mitglieder: 0, sepa: 0 })));
  // seit 1.7.1: Batterien als eigene Zahl
  const mitBatterien = shiftAt(now - HOUR, { pannen: 2, pannenDetail: { fehlfahrt: 1 }, batterien: 3, updatedAt: now });
  await assertSucceeds(db('anna').ref('shift/anna').set(mitBatterien));
  assert.deepStrictEqual((await read(db('anna'), 'shift/anna')).val(), mitBatterien);
  await assertSucceeds(db('anna').ref('shift/anna').set(shiftAt(now, { batterien: 0 })));
  const bad = [
    { batterien: -1 },
    { batterien: 1000 },
    { batterien: 1.5 },
    { batterien: true },
    { batterien: '2' },
    { pannenDetail: { werkstatt: 1 } },                  // unbekannte Unterkategorie
    { pannenDetail: { kind: 1 } },                       // Mitgliedschaft unter Pannen
    { mitgliederDetail: { weiterfahrt: 1 } },
    { pannenDetail: { fehlfahrt: 0 } },                  // leere Zaehler werden weggelassen
    { pannenDetail: { fehlfahrt: -1 } },
    { pannenDetail: { fehlfahrt: 1000 } },
    { pannenDetail: { fehlfahrt: 1.5 } },
    { pannenDetail: { fehlfahrt: '1' } },
    { pannenDetail: 3 },
    { mitglieder: -1 },
    { mitglieder: 1000 },
    { mitglieder: 2.5 },
    { sepa: -1 },
    { sepa: 1000 },
    { sepa: true },
  ];
  for (const more of bad) await assertFails(db('anna').ref('shift/anna').set(shiftAt(now, more)));
});

test('Laufender Dienst: unsinnige Angaben werden abgelehnt', async () => {
  const now = Date.now();
  const bad = [
    shiftAt(now + HOUR),                                  // in der Zukunft
    shiftAt(now - 11.1 * HOUR),                           // laengst automatisch beendet
    shiftAt(now, { pannen: -1 }),
    shiftAt(now, { pannen: 1000 }),
    shiftAt(now, { pannen: 1.5 }),
    shiftAt(now, { pannen: '3' }),
    shiftAt(now, { updatedAt: now - 31 * 60 * 1000 }),       // Eingabe mehr als 30 Minuten vor dem Beginn
    shiftAt(now + 50 * 60 * 1000, { updatedAt: now + 10 * 60 * 1000 }), // Beginn zu weit in der Zukunft
    shiftAt(now - HOUR, { updatedAt: now + HOUR }),       // Aenderung in der Zukunft
    shiftAt(now, { name: 'Anna' }),                       // unbekanntes Feld
    { start: now, pannen: 0 },                            // unvollstaendig
    { start: String(now), pannen: 0, updatedAt: now },
    'im Dienst',
  ];
  for (const value of bad) await assertFails(db('anna').ref('shift/anna').set(value));
});

// ------------------------------------------------------------------ Sicherung der Schichten

const DAY = 24 * HOUR;
const entry = (start, hours = 8, more = {}) => ({ start, end: start + hours * HOUR, pannen: 2, ...more });

test('Sicherung: ausschliesslich der Nutzer selbst liest und schreibt', async () => {
  await threeUsers();
  const start = Date.now() - DAY;
  await assertSucceeds(db('anna').ref('history/anna/' + start).set(entry(start)));
  assert.deepStrictEqual((await assertSucceeds(read(db('anna'), 'history/anna'))).val(), { [start]: entry(start) });
  for (const other of [db('ben'), db('cem'), anon()]) {
    await assertFails(read(other, 'history/anna'));
    await assertFails(read(other, 'history/anna/' + start));
    await assertFails(read(other, 'history/anna/' + start + '/end'));
    await assertFails(other.ref('history/anna/' + start).set(entry(start)));
    await assertFails(other.ref('history/anna/' + start).remove());
    await assertFails(other.ref('history/anna').remove());
    await assertFails(other.ref('history/anna/' + (start - DAY)).set(entry(start - DAY)));
  }
  // und niemand schreibt zusammen mit Eigenem etwas in die Liste eines anderen
  await assertFails(db('ben').ref().update({ ['history/ben/' + start]: entry(start), ['history/anna/' + (start - DAY)]: entry(start - DAY) }));
});

test('Sicherung: viele Eintraege in einem Schritt, einzeln aendern und loeschen', async () => {
  const base = Date.now() - 30 * DAY;
  const many = {};
  for (let i = 0; i < 20; i++) many[base + i * DAY] = entry(base + i * DAY, 8, { auto: i % 5 === 0 });
  await assertSucceeds(db('anna').ref('history/anna').update(many));
  assert.strictEqual(Object.keys((await read(db('anna'), 'history/anna')).val()).length, 20);
  // derselbe Schluessel noch einmal (z. B. vom zweiten Geraet): ueberschreibt, verdoppelt nicht
  await assertSucceeds(db('anna').ref('history/anna/' + base).set(entry(base, 9)));
  assert.strictEqual(Object.keys((await read(db('anna'), 'history/anna')).val()).length, 20);
  await assertSucceeds(db('anna').ref('history/anna/' + base).remove());
  await assertSucceeds(db('anna').ref('history/anna').remove());
  assert.strictEqual((await read(db('anna'), 'history/anna')).val(), null);
});

test('Sicherung: unsinnige Eintraege werden abgelehnt', async () => {
  const start = Date.now() - DAY;
  const ref = (key) => db('anna').ref('history/anna/' + key);
  await assertFails(ref('heute').set(entry(start)));                          // Schluessel keine Zeit
  await assertFails(ref('123').set(entry(start)));
  await assertFails(ref(start).set({ start, end: start - 1, pannen: 0 }));    // Ende vor Beginn
  await assertFails(ref(start).set(entry(start, 10.76)));                     // laenger als 10:45 Stunden
  await assertFails(ref(start).set(entry(start, 11)));
  await assertFails(ref(start).set(entry(start, 8, { pannen: -1 })));
  await assertFails(ref(start).set(entry(start, 8, { pannen: 2.5 })));
  await assertFails(ref(start).set(entry(start, 8, { auto: 'ja' })));
  await assertFails(ref(start).set(entry(start, 8, { ort: 'Garage' })));      // unbekanntes Feld
  await assertFails(ref(start).set({ start, pannen: 0 }));                    // ohne Ende
  await assertFails(ref(start).set({ end: start + HOUR, pannen: 0 }));        // ohne Beginn
  const soon = Date.now() - HOUR;
  await assertFails(ref(soon).set(entry(soon, 3)));                           // Ende liegt in der Zukunft
  await assertSucceeds(ref(start).set(entry(start, 10, { auto: true })));     // 10 Stunden (so beendeten aeltere Versionen)
  await assertSucceeds(ref(start).set(entry(start, 10.5)));
  await assertSucceeds(ref(start).set(entry(start, 10.75, { auto: true })));  // genau 10:45 Stunden
  await assertSucceeds(ref(start).set(entry(start, 0)));                      // sofort wieder beendet
  const later = Date.now() + 25 * 60 * 1000;
  await assertSucceeds(ref(later).set(entry(later, 0)));                      // beendet, bevor der aufgerundete Beginn erreicht war
  const tooLate = Date.now() + 50 * 60 * 1000;
  await assertFails(ref(tooLate).set(entry(tooLate, 0)));
});

test('Sicherung: Zaehler fuer Unterkategorien, Mitgliedschaften und SEPA', async () => {
  const start = Date.now() - DAY;
  const ref = db('anna').ref('history/anna/' + start);
  const full = entry(start, 8, {
    pannen: 4,
    pannenDetail: { weiterfahrtBeschraenkt: 1, keineAktion: 1, selbstGeschleppt: 1, blSchutzbrief: 1 },
    mitglieder: 9,
    mitgliederDetail: { basisEinzel: 1, basisPartner: 1, plusEinzel: 1, premiumEinzel: 1, premiumPartner: 1, upgradePlus: 4 },
    sepa: 2,
    batterien: 5,
    auto: true,
  });
  await assertSucceeds(ref.set(full));
  assert.deepStrictEqual((await read(db('anna'), 'history/anna/' + start)).val(), full);
  await assertFails(ref.set(entry(start, 8, { pannenDetail: { abschleppen: 1 } })));
  await assertFails(ref.set(entry(start, 8, { mitgliederDetail: { premium: 1 } })));
  await assertFails(ref.set(entry(start, 8, { mitglieder: 1000 })));
  await assertFails(ref.set(entry(start, 8, { sepa: -2 })));
  await assertFails(ref.set(entry(start, 8, { batterien: -1 })));
  await assertFails(ref.set(entry(start, 8, { batterien: 1000 })));
  await assertFails(ref.set(entry(start, 8, { batterien: 'drei' })));
  // Version 1.7.0 schrieb Batterien als Unterkategorie der Pannen – das bleibt erlaubt
  await assertSucceeds(ref.set(entry(start, 8, { pannen: 3, pannenDetail: { batterien: 2 } })));
  await assertFails(ref.set(entry(start, 8, { pannenDetail: { fehlfahrt: 0 } })));
});

// ------------------------------------------------------------------ Einstellungen (Unterkategorien)

const settings = (more = {}) => ({ pannen: { weiterfahrt: true, batterien: true }, mitglieder: { kind: true }, sepa: true, updatedAt: Date.now(), ...more });

test('Einstellungen (Unterkategorien): nur der Nutzer selbst liest und schreibt', async () => {
  await threeUsers();
  const value = settings();
  await assertSucceeds(db('anna').ref('settings/anna').set(value));
  assert.deepStrictEqual((await read(db('anna'), 'settings/anna')).val(), value);
  for (const other of [db('ben'), db('cem'), anon()]) {
    await assertFails(read(other, 'settings/anna'));
    await assertFails(other.ref('settings/anna').set(settings()));
    await assertFails(other.ref('settings/anna').remove());
  }
  await assertFails(read(db('anna'), 'settings'));
  await assertSucceeds(db('anna').ref('settings/anna').remove());
});

test('Einstellungen (Unterkategorien): nur bekannte Kategorien, nur mit Zeitpunkt', async () => {
  await assertSucceeds(db('anna').ref('settings/anna').set({ updatedAt: Date.now() }));        // nichts angehakt
  await assertSucceeds(db('anna').ref('settings/anna').set(settings({ pannen: { weiterfahrt: true, weiterfahrtBeschraenkt: true, keineAktion: true, selbstGeschleppt: true, fehlfahrt: true, abschleppenPhz: true, blSchutzbrief: true, batterien: true } })));
  await assertSucceeds(db('anna').ref('settings/anna').set(settings({ mitglieder: { kind: true, basisEinzel: true, basisPartner: true, plusEinzel: true, plusPartner: true, premiumEinzel: true, premiumPartner: true, upgradePlus: true, upgradePremium: true } })));
  const bad = [
    { pannen: { werkstatt: true } },
    { pannen: { weiterfahrt: false } },
    { pannen: { weiterfahrt: 1 } },
    { pannen: true },
    { mitglieder: { familie: true } },
    { mitglieder: { weiterfahrt: true } },
    { sepa: 'ja' },
    { sepa: false },
    { farbe: 'rot' },
    { updatedAt: Date.now() + 2 * HOUR },
    { updatedAt: 'gestern' },
  ];
  for (const more of bad) await assertFails(db('anna').ref('settings/anna').set(settings(more)));
  await assertFails(db('anna').ref('settings/anna').set({ pannen: { weiterfahrt: true } }));  // ohne Zeitpunkt
});

test('Einstellungen seit 1.7.1: Zaehler fuer Batterien und Mitgliedschaften', async () => {
  const alle = { kind: true, basisEinzel: true, basisPartner: true, plusEinzel: true, plusPartner: true, premiumEinzel: true, premiumPartner: true, upgradePlus: true, upgradePremium: true };
  const value = { pannen: { fehlfahrt: true }, zaehler: { batterien: true, mitglieder: true }, mitglieder: alle, sepa: true, updatedAt: Date.now() };
  await assertSucceeds(db('anna').ref('settings/anna').set(value));
  assert.deepStrictEqual((await read(db('anna'), 'settings/anna')).val(), value);
  await assertSucceeds(db('anna').ref('settings/anna').set({ zaehler: { mitglieder: true }, updatedAt: Date.now() }));
  await assertSucceeds(db('anna').ref('settings/anna').set({ zaehler: { batterien: true }, updatedAt: Date.now() }));
  const bad = [
    { zaehler: { sepa: true } },
    { zaehler: { pannen: true } },
    { zaehler: { batterien: false } },
    { zaehler: { mitglieder: 1 } },
    { zaehler: true },
  ];
  for (const more of bad) await assertFails(db('anna').ref('settings/anna').set({ ...more, updatedAt: Date.now() }));
});
