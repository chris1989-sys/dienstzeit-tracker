// Tests fuer den Push-Dienst (push-relay/relay.js) gegen den Datenbank-Emulator.
// Der Versand ist durch eine Attrappe ersetzt - es geht keine echte Nachricht hinaus.
const test = require('node:test');
const assert = require('node:assert');
const { initializeApp, deleteApp } = require('firebase-admin/app');
const { getDatabase } = require('firebase-admin/database');
const {
  createRelay, evaluateShift, tallyOf, DUTY_MAX_MS, PUSH_TTL_MS, SHIFT_PUSH_TTL_MS, MAX_DEVICES_PER_USER,
  STATUS_SETTLE_MS, OFF_DUTY_MIN_DEVICE_VERSION,
} = require('../push-relay/relay');

// Eigener Datenbank-Namensraum, damit sich diese Tests und die Regel-Tests nicht stoeren.
const app = initializeApp(
  { projectId: 'demo-dienstzeit', databaseURL: 'https://demo-dienstzeit-relay.firebaseio.com' },
  'relay-test',
);
const db = getDatabase(app);
const HOUR = 3600 * 1000;
const MIN = 60 * 1000;

function fakeMessaging() {
  return {
    sent: [],
    failWith: new Map(),
    async send(message) {
      if (this.failWith.has(message.fid)) throw this.failWith.get(message.fid);
      this.sent.push(message);
      return 'msg-' + this.sent.length;
    },
    fids() { return this.sent.map((m) => m.fid).sort(); },
  };
}

function fcmError(code) {
  const err = new Error(code);
  err.code = code;
  return err;
}

async function seed() {
  await db.ref().set({
    profiles: { anna: { name: 'Anna' }, ben: { name: 'Ben' }, cem: { name: 'Cem' }, dora: { name: 'Dora' }, emil: { name: 'Emil' } },
    users: {
      anna: { code: '111111', notify: 'always', devices: { 'fid-anna': { platform: 'android' } } },
      // zwei Geraete
      ben: { code: '222222', notify: 'always', devices: { 'fid-ben-1': { platform: 'android' }, 'fid-ben-2': { platform: 'android' } } },
      // Benachrichtigungen aus
      cem: { code: '333333', notify: 'off', devices: { 'fid-cem': { platform: 'android' } } },
      // "nur wenn ich selbst im Dienst bin" - entscheidet das Geraet, nicht der Dienst
      dora: { code: '444444', notify: 'onDuty', devices: { 'fid-dora': { platform: 'android' } } },
      // einseitige Verbindung (kann keine App herstellen)
      emil: { code: '555555', notify: 'always', devices: { 'fid-emil': { platform: 'android' } } },
      // kein Geraet angemeldet
      fritz: { code: '666666', notify: 'always' },
    },
    friends: {
      anna: { ben: true, cem: true, dora: true, emil: true, fritz: true },
      ben: { anna: true },
      cem: { anna: true },
      dora: { anna: true },
      fritz: { anna: true },
    },
  });
}

const quiet = () => {};

async function waitFor(condition, what, timeoutMs = 5000) {
  const start = Date.now();
  while (!condition()) {
    if (Date.now() - start > timeoutMs) throw new Error('Zeit abgelaufen: ' + what);
    await new Promise((resolve) => setTimeout(resolve, 25));
  }
}

test.beforeEach(seed);
test.after(async () => { await db.ref().remove(); await deleteApp(app); });

test('Dienstbeginn: Push an alle bestaetigten Freunde mit Geraet, sonst an niemanden', async () => {
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });
  const since = Date.now() - 5 * 60 * 1000;

  const result = await relay.handleStatus('anna', { state: 'onDuty', since });

  assert.deepStrictEqual(messaging.fids(), ['fid-ben-1', 'fid-ben-2', 'fid-dora']);
  assert.deepStrictEqual(result, { sent: 3, friends: 2 });
  const message = messaging.sent[0];
  assert.deepStrictEqual(message.data, { type: 'friendOnDuty', to: 'ben', uid: 'anna', name: 'Anna', since: String(since) });
  assert.strictEqual(messaging.sent[2].data.to, 'dora', 'jede Nachricht nennt ihren Empfaenger');
  assert.strictEqual(message.fid, 'fid-ben-1', 'Ziel ist die Installations-Kennung des Geraets');
  assert.strictEqual(message.token, undefined, 'der fruehere Token-Weg wird nicht mehr benutzt');
  assert.deepStrictEqual(message.android, { priority: 'high', ttl: PUSH_TTL_MS, collapseKey: 'duty_anna' });
  assert.strictEqual(message.notification, undefined, 'reine Daten-Nachricht, die App entscheidet ueber die Anzeige');
  assert.strictEqual((await db.ref('pushState/anna').get()).val(), since);
});

test('Je Dienst nur eine Meldung - auch nach Sichtbarkeit aus/an oder Neustart des Dienstes', async () => {
  const messaging = fakeMessaging();
  const since = Date.now() - HOUR;
  await createRelay({ db, messaging, log: quiet }).handleStatus('anna', { state: 'onDuty', since });
  assert.strictEqual(messaging.sent.length, 3);

  // derselbe Dienst noch einmal (z. B. Schalter aus und wieder an), auch mit frisch gestartetem Dienst
  const second = createRelay({ db, messaging, log: quiet });
  const again = await second.handleStatus('anna', { state: 'onDuty', since });
  assert.strictEqual(again.skipped, 'schon gemeldet');
  assert.strictEqual(messaging.sent.length, 3);

  // neuer Dienst = neuer Beginn -> wieder eine Meldung
  await second.handleStatus('anna', { state: 'onDuty', since: Date.now() });
  assert.strictEqual(messaging.sent.length, 6);
});

test('Nicht mehr im Dienst: nach der Wartezeit eine Meldung an alle, die den Dienstbeginn gemeldet bekamen', async () => {
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet, statusSettleMs: 300 });
  relay.start();
  try {
    const since = Date.now() - 3 * HOUR;
    await db.ref('status/anna').set({ state: 'onDuty', since });
    await waitFor(() => messaging.sent.length === 3, 'Meldung "im Dienst"');
    await relay.idle();
    const ended = Date.now();
    await db.ref('status/anna').remove();
    await new Promise((resolve) => setTimeout(resolve, 100));
    assert.strictEqual(messaging.sent.length, 3, 'waehrend der Wartezeit geht nichts hinaus');
    await waitFor(() => messaging.sent.length === 6, 'Meldung "nicht mehr im Dienst"');
    await relay.idle();
    const off = messaging.sent.slice(3);
    assert.deepStrictEqual(off.map((m) => m.fid).sort(), ['fid-ben-1', 'fid-ben-2', 'fid-dora']);
    assert.ok(off.every((m) => m.data.type === 'friendOffDuty' && m.data.uid === 'anna' && m.data.name === 'Anna' && m.data.since === String(since)));
    assert.ok(off.every((m) => Math.abs(Number(m.data.until) - ended) < 2000), JSON.stringify(off[0].data));
    assert.strictEqual(off[0].android.collapseKey, 'duty_anna');
    assert.strictEqual((await db.ref('pushState/anna').get()).exists(), false, 'derselbe Dienst wuerde wieder gemeldet');
    assert.strictEqual(relay.stats.offDuties, 1);
  } finally {
    await relay.stop();
  }
});

test('Nicht mehr im Dienst: nichts, wenn der Status gleich zurueckkommt, nie gemeldet war oder abgelaufen ist', async () => {
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet, statusSettleMs: 300 });
  relay.start();
  try {
    // versehentliches Dienstende: Status kommt innerhalb der Wartezeit zurueck
    const since = Date.now() - 2 * HOUR;
    await db.ref('status/anna').set({ state: 'onDuty', since });
    await waitFor(() => messaging.sent.length === 3, 'Meldung "im Dienst"');
    await relay.idle();
    await db.ref('status/anna').remove();
    await new Promise((resolve) => setTimeout(resolve, 100));
    await db.ref('status/anna').set({ state: 'onDuty', since });
    await new Promise((resolve) => setTimeout(resolve, 800));
    await relay.idle();
    assert.strictEqual(messaging.sent.length, 3, 'weder "nicht mehr" noch ein zweites "im Dienst"');

    // Dienst gleich wieder beendet: war nie gemeldet - auch kein "nicht mehr im Dienst"
    await db.ref('status/ben').set({ state: 'onDuty', since: Date.now() });
    await new Promise((resolve) => setTimeout(resolve, 100));
    await db.ref('status/ben').remove();
    await new Promise((resolve) => setTimeout(resolve, 800));
    await relay.idle();
    assert.strictEqual(messaging.sent.length, 3);

    // abgelaufener Status, den der Dienst selbst aufraeumt
    const old = Date.now() - 12 * HOUR;
    await db.ref('status/dora').set({ state: 'onDuty', since: old });
    await db.ref('pushState/dora').set(Date.now() - 5 * HOUR);
    await new Promise((resolve) => setTimeout(resolve, 800));
    await relay.idle();
    await relay.sweep();
    await new Promise((resolve) => setTimeout(resolve, 800));
    await relay.idle();
    assert.strictEqual((await db.ref('status/dora').get()).exists(), false);
    assert.strictEqual(messaging.sent.length, 3, 'Aufraeumen meldet nichts');
  } finally {
    await relay.stop();
  }
});

test('Nicht mehr im Dienst: Web-Geraete nur, wenn ihre App die Nachricht kennt; Einstellungen gelten', async () => {
  assert.strictEqual(OFF_DUTY_MIN_DEVICE_VERSION, 2);
  await db.ref('users/ben/devices').set({
    'fid-ben-1': { platform: 'android' },
    'fid-ben-web-alt': { platform: 'web' },
    'fid-ben-web': { platform: 'web', v: 2 },
  });
  const since = Date.now() - HOUR;
  await db.ref('pushState/anna').set(since);
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });

  const result = await relay.handleOffDuty('anna', Date.now());

  assert.deepStrictEqual(messaging.fids(), ['fid-ben-1', 'fid-ben-web', 'fid-dora']);
  assert.ok(!messaging.fids().includes('fid-cem'), 'Benachrichtigungen aus');
  assert.deepStrictEqual(messaging.sent.find((m) => m.fid === 'fid-ben-web').webpush, { headers: { TTL: String(PUSH_TTL_MS / 1000), Urgency: 'high' } });
  assert.strictEqual(result.friends, 2);
  // laeuft der Status noch (oder wieder), geht nichts hinaus
  await db.ref('pushState/anna').set(since);
  await db.ref('status/anna').set({ state: 'onDuty', since });
  assert.strictEqual((await relay.handleOffDuty('anna', Date.now())).skipped, 'wieder im Dienst');
});

test('Ungueltige oder abgelaufene Status loesen nichts aus', async () => {
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });
  await relay.handleStatus('anna', null);
  await relay.handleStatus('anna', { state: 'frei', since: Date.now() });
  await relay.handleStatus('anna', { state: 'onDuty', since: 'gestern' });
  await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() - DUTY_MAX_MS - 1000 });
  await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() + 2 * HOUR });
  await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() + 50 * MIN });
  assert.strictEqual(messaging.sent.length, 0);
  assert.strictEqual((await db.ref('pushState/anna').get()).val(), null);
});

test('Aufgerundeter Dienstbeginn (bis 30 Minuten in der Zukunft) wird gemeldet', async () => {
  const messaging = fakeMessaging();
  const since = Date.now() + 28 * MIN;
  const result = await createRelay({ db, messaging, log: quiet }).handleStatus('anna', { state: 'onDuty', since });
  assert.strictEqual(result.sent, 3);
  assert.strictEqual(messaging.sent[0].data.since, String(since));
  assert.strictEqual((await db.ref('pushState/anna').get()).val(), since);
});

test('Dienstbeginn gleich korrigiert: Freunde bekommen nur eine Meldung, mit dem korrigierten Beginn', async () => {
  assert.strictEqual(STATUS_SETTLE_MS, 2 * MIN);
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet, statusSettleMs: 400 });
  relay.start();
  try {
    const tapped = Date.now();
    await db.ref('status/anna').set({ state: 'onDuty', since: tapped });
    await new Promise((resolve) => setTimeout(resolve, 150));
    const corrected = tapped - 12 * MIN; // auf die volle Stunde abgerundet
    await db.ref('status/anna').set({ state: 'onDuty', since: corrected });
    await new Promise((resolve) => setTimeout(resolve, 150));
    assert.strictEqual(messaging.sent.length, 0, 'waehrend der Wartezeit geht nichts hinaus');
    await waitFor(() => messaging.sent.length === 3, 'Meldung nach der Wartezeit');
    await relay.idle();
    await new Promise((resolve) => setTimeout(resolve, 500));
    assert.strictEqual(messaging.sent.length, 3, 'genau eine Meldung je Freund');
    assert.ok(messaging.sent.every((m) => m.data.since === String(corrected)));
    assert.strictEqual((await db.ref('pushState/anna').get()).val(), corrected);

    // Dienst beendet, bevor die Wartezeit um ist: keine Meldung
    await db.ref('status/ben').set({ state: 'onDuty', since: Date.now() });
    await new Promise((resolve) => setTimeout(resolve, 100));
    await db.ref('status/ben').remove();
    await new Promise((resolve) => setTimeout(resolve, 700));
    await relay.idle();
    assert.strictEqual(messaging.sent.length, 3);
  } finally {
    await relay.stop();
  }
});

test('Wer keine bestaetigten Freunde hat, loest nichts aus', async () => {
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });
  // emil -> anna gibt es nur in eine Richtung
  const result = await relay.handleStatus('emil', { state: 'onDuty', since: Date.now() });
  assert.deepStrictEqual(result, { sent: 0, friends: 0 });
  assert.strictEqual(messaging.sent.length, 0);
});

test('Nicht mehr erreichbare Geraete werden entfernt, voruebergehende Fehler nicht', async () => {
  const messaging = fakeMessaging();
  // So antwortet Google auf eine unbekannte oder abgemeldete Installations-Kennung.
  messaging.failWith.set('fid-ben-1', fcmError('messaging/installation-id-not-registered'));
  messaging.failWith.set('fid-dora', fcmError('messaging/internal-error'));
  const relay = createRelay({ db, messaging, log: quiet });

  const result = await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() });

  assert.deepStrictEqual(messaging.fids(), ['fid-ben-2']);
  assert.deepStrictEqual(result, { sent: 1, friends: 1 });
  assert.strictEqual((await db.ref('users/ben/devices/fid-ben-1').get()).exists(), false);
  assert.strictEqual((await db.ref('users/ben/devices/fid-ben-2').get()).exists(), true);
  assert.strictEqual((await db.ref('users/dora/devices/fid-dora').get()).exists(), true);
  assert.strictEqual(relay.stats.deadDevices, 1);
});

test('Lehnt Google die Nachricht selbst ab, bleiben alle Geraete-Eintraege stehen', async () => {
  const messaging = fakeMessaging();
  for (const fid of ['fid-ben-1', 'fid-ben-2', 'fid-dora']) {
    messaging.failWith.set(fid, fcmError('messaging/invalid-argument'));
  }
  const relay = createRelay({ db, messaging, log: quiet });

  const result = await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() });

  assert.deepStrictEqual(result, { sent: 0, friends: 0 });
  assert.strictEqual(relay.stats.deadDevices, 0);
  assert.strictEqual(relay.stats.errors, 3);
  assert.deepStrictEqual(Object.keys((await db.ref('users/ben/devices').get()).val()).sort(), ['fid-ben-1', 'fid-ben-2']);
  assert.strictEqual((await db.ref('users/dora/devices/fid-dora').get()).exists(), true);
});

test('Je Nutzer werden hoechstens zehn Geraete angeschrieben', async () => {
  const many = {};
  for (let i = 0; i < 25; i++) many['fid-viele-' + String(i).padStart(2, '0')] = { platform: 'android' };
  await db.ref('users/ben/devices').set(many);
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });

  const result = await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() });

  const toBen = messaging.sent.filter((m) => m.data.to === 'ben');
  assert.strictEqual(toBen.length, MAX_DEVICES_PER_USER);
  assert.strictEqual(MAX_DEVICES_PER_USER, 10);
  // Dora (ein Geraet) wird weiterhin erreicht.
  assert.deepStrictEqual(result, { sent: 11, friends: 2 });
});

test('Aufraeumen: abgelaufene Status und alte Merkzettel verschwinden, gueltige bleiben', async () => {
  const now = Date.now();
  await db.ref('status').set({
    anna: { state: 'onDuty', since: now - 2 * HOUR },
    ben: { state: 'onDuty', since: now - 12 * HOUR },
    cem: { state: 'kaputt', since: now },
  });
  await db.ref('pushState').set({
    anna: now - 2 * HOUR,
    ben: now - 11 * HOUR,
    alt: now - 30 * HOUR,
    // frisch, aber das Konto gibt es nicht mehr (geloescht)
    geloescht: now - HOUR,
  });
  const relay = createRelay({ db, messaging: fakeMessaging(), log: quiet });

  await relay.sweep();

  assert.deepStrictEqual(Object.keys((await db.ref('status').get()).val()), ['anna']);
  assert.deepStrictEqual(Object.keys((await db.ref('pushState').get()).val()).sort(), ['anna', 'ben']);
});

test('Laufender Dienst: reagiert auf neue und geaenderte Status in der Datenbank', async () => {
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet, statusSettleMs: 0 });
  // Vorhandener, schon gemeldeter Dienst: beim Start keine erneute Meldung
  const old = Date.now() - 3 * HOUR;
  await db.ref('status/ben').set({ state: 'onDuty', since: old });
  await db.ref('pushState/ben').set(old);

  relay.start();
  try {
    const since = Date.now() - 60 * 1000;
    await db.ref('status/anna').set({ state: 'onDuty', since });
    await waitFor(() => messaging.sent.length === 3, 'Meldung nach Dienstbeginn von Anna');
    await relay.idle();
    assert.deepStrictEqual(messaging.fids(), ['fid-ben-1', 'fid-ben-2', 'fid-dora']);

    // Dienstende von Ben -> Anna erfaehrt es (seit 1.7.3); neuer Dienstbeginn -> wieder eine Meldung
    await db.ref('status/ben').remove();
    await waitFor(() => messaging.sent.length === 4, 'Meldung "nicht mehr im Dienst" von Ben');
    await relay.idle();
    assert.strictEqual(messaging.sent[3].fid, 'fid-anna');
    assert.strictEqual(messaging.sent[3].data.type, 'friendOffDuty');
    assert.strictEqual(messaging.sent[3].data.since, String(old));
    const next = Date.now();
    await db.ref('status/ben').set({ state: 'onDuty', since: next });
    await waitFor(() => messaging.sent.length === 5, 'Meldung nach neuem Dienstbeginn von Ben');
    await relay.idle();
    assert.strictEqual(messaging.sent[4].fid, 'fid-anna');
    assert.strictEqual(messaging.sent[4].data.type, 'friendOnDuty');
    assert.strictEqual(messaging.sent[4].data.name, 'Ben');
    assert.strictEqual((await db.ref('pushState/ben').get()).val(), next);
  } finally {
    await relay.stop();
  }
});

// ------------------------------------------------------------------ Web-Geraete (Web-App)

test('Web-Geraete bekommen dieselbe Meldung ueber Web Push', async () => {
  await db.ref('users/ben/devices').set({ 'fid-ben-web': { platform: 'web' } });
  const messaging = fakeMessaging();
  const since = Date.now() - MIN;
  await createRelay({ db, messaging, log: quiet }).handleStatus('anna', { state: 'onDuty', since });

  const toBen = messaging.sent.find((m) => m.fid === 'fid-ben-web');
  assert.deepStrictEqual(toBen.data, { type: 'friendOnDuty', to: 'ben', uid: 'anna', name: 'Anna', since: String(since) });
  assert.deepStrictEqual(toBen.webpush, { headers: { TTL: String(PUSH_TTL_MS / 1000), Urgency: 'high' } });
  assert.strictEqual(toBen.android, undefined);
  assert.strictEqual(toBen.notification, undefined, 'den Text baut die Web-App selbst');
});

test('"Nur wenn ich selbst im Dienst bin": fuer Web-Geraete entscheidet der Dienst', async () => {
  // Dora will nur im Dienst benachrichtigt werden und hat ein Handy und einen Browser.
  await db.ref('users/dora/devices').set({ 'fid-dora': { platform: 'android' }, 'fid-dora-web': { platform: 'web' } });
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });

  // Dora ist (in der Web-App) nicht im Dienst: nur das Handy bekommt die Daten und entscheidet selbst.
  await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() - MIN });
  assert.deepStrictEqual(messaging.sent.filter((m) => m.data.to === 'dora').map((m) => m.fid), ['fid-dora']);

  // Dora ist im Dienst: jetzt auch der Browser.
  const start = Date.now() - HOUR;
  await db.ref('shift/dora').set({ start, pannen: 0, updatedAt: start });
  messaging.sent.length = 0;
  await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() });
  assert.deepStrictEqual(messaging.sent.filter((m) => m.data.to === 'dora').map((m) => m.fid).sort(), ['fid-dora', 'fid-dora-web']);

  // Ein laengst abgelaufener Dienst zaehlt nicht.
  await db.ref('shift/dora').set({ start: Date.now() - 12 * HOUR, pannen: 0, updatedAt: Date.now() - 12 * HOUR });
  messaging.sent.length = 0;
  await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() + 1 });
  assert.deepStrictEqual(messaging.sent.filter((m) => m.data.to === 'dora').map((m) => m.fid), ['fid-dora']);
});

test('Frisch eingetragene Geraete werden nicht gleich wieder entfernt', async () => {
  await db.ref('users/ben/devices').set({
    'fid-neu': { platform: 'web', updatedAt: Date.now() - MIN },
    'fid-alt': { platform: 'web', updatedAt: Date.now() - HOUR },
  });
  const messaging = fakeMessaging();
  messaging.failWith.set('fid-neu', fcmError('messaging/installation-id-not-registered'));
  messaging.failWith.set('fid-alt', fcmError('messaging/installation-id-not-registered'));
  const relay = createRelay({ db, messaging, log: quiet });

  await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() });

  assert.deepStrictEqual(Object.keys((await db.ref('users/ben/devices').get()).val()), ['fid-neu']);
  assert.strictEqual(relay.stats.deadDevices, 1);
});

// ------------------------------------------------------------------ Hinweise zum eigenen Dienst

test('Rechenregeln der Hinweise: wie in der Android-App', () => {
  const none = {
    autoEnd: false, markHalf: false, sendHalf: false, markLastHour: false, sendLastHour: false,
    markSecondBreak: false, sendSecondBreak: false,
  };
  assert.deepStrictEqual(evaluateShift(4 * HOUR - 1, false, false), none);
  assert.deepStrictEqual(evaluateShift(4 * HOUR, false, false), { ...none, markHalf: true, sendHalf: true });
  assert.deepStrictEqual(evaluateShift(5 * HOUR, true, false), none);
  assert.deepStrictEqual(evaluateShift(7 * HOUR, true, false), { ...none, markLastHour: true, sendLastHour: true });
  // Dienst war lange nicht erreichbar: Veraltetes wird nur abgehakt
  assert.deepStrictEqual(evaluateShift(7 * HOUR, false, false), { ...none, markHalf: true, markLastHour: true, sendLastHour: true });
  assert.deepStrictEqual(evaluateShift(8 * HOUR, false, false), { ...none, markHalf: true, markLastHour: true });
  // Erinnerung an die zweite Pause: 8:45 Stunden nach Dienstbeginn, zu spaet ab 9:30 Stunden
  assert.deepStrictEqual(evaluateShift(8 * HOUR + 45 * MIN - 1, true, true, false), none);
  assert.deepStrictEqual(evaluateShift(8 * HOUR + 45 * MIN, true, true, false), { ...none, markSecondBreak: true, sendSecondBreak: true });
  assert.deepStrictEqual(evaluateShift(9 * HOUR, true, true, true), none);
  assert.deepStrictEqual(evaluateShift(9 * HOUR + 30 * MIN, true, true, false), { ...none, markSecondBreak: true });
  // Automatisches Ende: 10 Stunden Arbeitszeit + 45 Minuten Pause = 10:45 Stunden nach Beginn
  assert.strictEqual(evaluateShift(10 * HOUR, true, true, true).autoEnd, false);
  assert.strictEqual(evaluateShift(10 * HOUR + 45 * MIN - 1, true, true, true).autoEnd, false);
  assert.strictEqual(evaluateShift(10 * HOUR + 45 * MIN, true, true, true).autoEnd, true);
  assert.strictEqual(DUTY_MAX_MS, 645 * MIN);
});

async function webUser(start, more = {}) {
  await db.ref('users/anna/devices').set({ 'fid-anna': { platform: 'android' }, 'fid-anna-web': { platform: 'web' }, 'fid-anna-web2': { platform: 'web' } });
  await db.ref('shift/anna').set({ start, pannen: 0, updatedAt: start, ...more });
  return (await db.ref('shift/anna').get()).val();
}

test('Halbzeit und "noch 1 Stunde": je einmal, nur an die Web-Geraete des Nutzers', async () => {
  const start = Date.now() - 4 * HOUR - MIN;
  const value = await webUser(start);
  let clock = Date.now();
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet, now: () => clock });

  // vor der Haelfte: nichts
  clock = start + 4 * HOUR - MIN;
  assert.deepStrictEqual(await relay.checkShift('anna', value), { sent: 0 });
  assert.strictEqual(messaging.sent.length, 0);

  clock = start + 4 * HOUR + 5000;
  await relay.checkShift('anna', value);
  assert.deepStrictEqual(messaging.fids(), ['fid-anna-web', 'fid-anna-web2']);
  assert.deepStrictEqual(messaging.sent[0].data, { type: 'shiftHalf', to: 'anna', start: String(start) });
  assert.deepStrictEqual(messaging.sent[0].webpush, { headers: { TTL: String(SHIFT_PUSH_TTL_MS / 1000), Urgency: 'high' } });
  assert.deepStrictEqual((await db.ref('shiftPush/anna').get()).val(), { start, half: true, lastHour: false, secondBreak: false });

  // weitere Pruefungen: nichts Neues - auch nicht nach einem Neustart des Dienstes
  clock = start + 5 * HOUR;
  await relay.checkShift('anna', value);
  await createRelay({ db, messaging, log: quiet, now: () => clock }).checkShift('anna', value);
  assert.strictEqual(messaging.sent.length, 2);

  clock = start + 7 * HOUR + 1000;
  await relay.checkShift('anna', value);
  assert.strictEqual(messaging.sent.length, 4);
  assert.strictEqual(messaging.sent[3].data.type, 'shiftLastHour');
  assert.deepStrictEqual((await db.ref('shiftPush/anna').get()).val(), { start, half: true, lastHour: true, secondBreak: false });

  clock = start + 8 * HOUR + 30 * MIN;
  await relay.checkShift('anna', value);
  assert.strictEqual(messaging.sent.length, 4);
  assert.strictEqual(relay.stats.shiftHints, 4);
});

test('Tagesabschluss am EC-Geraet: 7:45 Std. nach Beginn, nur mit Batterie, nur an Web-Geraete ab Fassung 3', async () => {
  const start = Date.now() - 8 * HOUR;
  let value = await webUser(start);
  await db.ref('users/anna/devices/fid-anna-web/v').set(3);
  await db.ref('users/anna/devices/fid-anna-web2/v').set(2);
  await db.ref('shiftPush/anna').set({ start, half: true, lastHour: true });
  let clock = start + 7 * HOUR + 50 * MIN;
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet, now: () => clock });

  assert.deepStrictEqual(await relay.checkShift('anna', value), { sent: 0 }, 'ohne Batterie nichts');
  value = await webUser(start, { batterien: 2 });
  await db.ref('users/anna/devices/fid-anna-web/v').set(3);
  await db.ref('users/anna/devices/fid-anna-web2/v').set(2);
  clock = start + 7 * HOUR + 52 * MIN;
  const result = await relay.checkShift('anna', value);
  assert.strictEqual(result.ecClose, true);
  assert.deepStrictEqual(messaging.fids(), ['fid-anna-web'], 'nur das Web-Geraet, das die Meldung kennt');
  assert.deepStrictEqual(messaging.sent[0].data, { type: 'shiftEcClose', to: 'anna', start: String(start), count: '2' });
  assert.deepStrictEqual((await db.ref('shiftPush/anna').get()).val(), { start, half: true, lastHour: true, secondBreak: false, ecClose: true });

  // genau einmal - auch nach einem Neustart des Dienstes
  clock = start + 8 * HOUR;
  await relay.checkShift('anna', value);
  await createRelay({ db, messaging, log: quiet, now: () => clock }).checkShift('anna', value);
  assert.strictEqual(messaging.sent.length, 1);
});

test('Tagesabschluss: Batterie schon vorher verkauft - genau 7:45 Std. nach Beginn', async () => {
  const start = Date.now() - 8 * HOUR;
  const value = await webUser(start, { batterien: 1 });
  await db.ref('users/anna/devices/fid-anna-web/v').set(3);
  await db.ref('users/anna/devices/fid-anna-web2/v').set(3);
  await db.ref('shiftPush/anna').set({ start, half: true, lastHour: true });
  let clock = start + 7 * HOUR + 44 * MIN;
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet, now: () => clock });
  await relay.checkShift('anna', value);
  assert.strictEqual(messaging.sent.length, 0, 'eine Minute vorher noch nichts');
  clock = start + 7 * HOUR + 45 * MIN + 2000;
  await relay.checkShift('anna', value);
  assert.deepStrictEqual(messaging.fids(), ['fid-anna-web', 'fid-anna-web2']);
  assert.strictEqual(messaging.sent[0].data.count, '1');
});

test('Erinnerung an die zweite Pause: 8:45 Stunden nach Dienstbeginn, einmal, nur an Web-Geraete', async () => {
  const start = Date.now() - 9 * HOUR;
  const value = await webUser(start);
  await db.ref('shiftPush/anna').set({ start, half: true, lastHour: true });
  let clock = start + 8 * HOUR + 44 * MIN;
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet, now: () => clock });

  await relay.checkShift('anna', value);
  assert.strictEqual(messaging.sent.length, 0, 'eine Minute vorher noch nichts');

  clock = start + 8 * HOUR + 45 * MIN + 2000;
  await relay.checkShift('anna', value);
  assert.deepStrictEqual(messaging.fids(), ['fid-anna-web', 'fid-anna-web2']);
  assert.deepStrictEqual(messaging.sent[0].data, { type: 'shiftSecondBreak', to: 'anna', start: String(start) });
  assert.deepStrictEqual(messaging.sent[0].webpush, { headers: { TTL: String(SHIFT_PUSH_TTL_MS / 1000), Urgency: 'high' } });
  assert.deepStrictEqual((await db.ref('shiftPush/anna').get()).val(), { start, half: true, lastHour: true, secondBreak: true });

  // danach nichts mehr - auch nicht nach einem Neustart des Dienstes
  clock = start + 9 * HOUR + 10 * MIN;
  await relay.checkShift('anna', value);
  await createRelay({ db, messaging, log: quiet, now: () => clock }).checkShift('anna', value);
  assert.strictEqual(messaging.sent.length, 2);
  // und der Dienst laeuft weiter: beendet wird erst 10:45 Stunden nach Beginn
  clock = start + 10 * HOUR + 30 * MIN;
  await relay.checkShift('anna', value);
  assert.strictEqual((await db.ref('shift/anna').get()).exists(), true);
  assert.strictEqual(messaging.sent.length, 2);
});

test('Erinnerung an die zweite Pause kommt nicht mehr, wenn 9 Stunden Arbeitszeit schon vorbei sind', async () => {
  const start = Date.now() - 9 * HOUR - 31 * MIN;
  const value = await webUser(start);
  await db.ref('shiftPush/anna').set({ start, half: true, lastHour: true });
  const messaging = fakeMessaging();

  await createRelay({ db, messaging, log: quiet }).checkShift('anna', value);

  assert.strictEqual(messaging.sent.length, 0);
  assert.deepStrictEqual((await db.ref('shiftPush/anna').get()).val(), { start, half: true, lastHour: true, secondBreak: true });
});

test('Veraltete Hinweise werden nicht nachgereicht', async () => {
  const start = Date.now() - 8 * HOUR - MIN;
  const value = await webUser(start);
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });

  await relay.checkShift('anna', value); // der Dienst erfaehrt erst nach 8 Stunden davon

  assert.strictEqual(messaging.sent.length, 0);
  assert.deepStrictEqual((await db.ref('shiftPush/anna').get()).val(), { start, half: true, lastHour: true, secondBreak: false });
});

test('Neuer Dienst: die Merkliste des alten gilt nicht mehr', async () => {
  const old = Date.now() - 20 * HOUR;
  await db.ref('shiftPush/anna').set({ start: old, half: true, lastHour: true });
  const start = Date.now() - 4 * HOUR - MIN;
  const value = await webUser(start);
  const messaging = fakeMessaging();

  await createRelay({ db, messaging, log: quiet }).checkShift('anna', value);

  assert.strictEqual(messaging.sent.length, 2);
  assert.strictEqual(messaging.sent[0].data.type, 'shiftHalf');
});

test('Automatisches Dienstende 10:45 Stunden nach Beginn: Sicherung, Status, Meldung', async () => {
  const start = Date.now() - DUTY_MAX_MS - MIN;
  const value = await webUser(start, { pannen: 4, updatedAt: start + HOUR });
  await db.ref('status/anna').set({ state: 'onDuty', since: start });
  await db.ref('shiftPush/anna').set({ start, half: true, lastHour: true, secondBreak: true });
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });

  const result = await relay.checkShift('anna', value);

  assert.deepStrictEqual(result, { sent: 2, autoEnded: true });
  assert.strictEqual((await db.ref('shift/anna').get()).exists(), false);
  assert.deepStrictEqual((await db.ref('history/anna').get()).val(), {
    [start]: { start, end: start + DUTY_MAX_MS, pannen: 4, auto: true },
  });
  assert.strictEqual((await db.ref('status/anna').get()).exists(), false);
  assert.strictEqual((await db.ref('shiftPush/anna').get()).exists(), false);
  assert.deepStrictEqual(messaging.sent.map((m) => m.data.type), ['shiftAutoEnded', 'shiftAutoEnded']);
  assert.deepStrictEqual(messaging.fids(), ['fid-anna-web', 'fid-anna-web2']);
  assert.strictEqual(relay.stats.autoEnded, 1);
});

test('Automatisches Dienstende: Unterkategorien, Mitgliedschaften und SEPA wandern in die Sicherung', async () => {
  const start = Date.now() - DUTY_MAX_MS - MIN;
  const tally = {
    pannen: 5,
    pannenDetail: { weiterfahrt: 3, batterien: 1 },
    mitglieder: 2,
    mitgliederDetail: { plusPartner: 2 },
    sepa: 1,
    batterien: 4,
  };
  const value = await webUser(start, { ...tally, updatedAt: start + HOUR });
  const messaging = fakeMessaging();

  await createRelay({ db, messaging, log: quiet }).checkShift('anna', value);

  assert.deepStrictEqual((await db.ref('history/anna/' + start).get()).val(), {
    start, end: start + DUTY_MAX_MS, ...tally, auto: true,
  });
});

test('Zaehler fuer die Sicherung: nur gueltige Werte, leere fallen weg', () => {
  assert.deepStrictEqual(tallyOf({ pannen: 0 }), {});
  assert.deepStrictEqual(tallyOf({ mitglieder: 0, sepa: 0, batterien: 0, pannenDetail: {}, mitgliederDetail: { kind: 0 } }), {});
  assert.deepStrictEqual(tallyOf({ batterien: 3 }), { batterien: 3 });
  assert.deepStrictEqual(tallyOf({ batterien: 1000 }), {});
  assert.deepStrictEqual(tallyOf({ batterien: '3' }), {});
  assert.deepStrictEqual(
    tallyOf({ pannenDetail: { fehlfahrt: 2, werkstatt: 4, phz: 1, batterien: 1.5 }, mitglieder: 1000, sepa: 2, mitgliederDetail: { kind: 1, weiterfahrt: 1 } }),
    { pannenDetail: { fehlfahrt: 2 }, sepa: 2, mitgliederDetail: { kind: 1 } },
  );
});

test('Automatisches Dienstende: laesst einen anderen Dienst und einen fremden Status in Ruhe', async () => {
  const start = Date.now() - DUTY_MAX_MS - MIN;
  const value = await webUser(start);
  // Der Nutzer hat inzwischen selbst beendet und neu begonnen; der Status gehoert zum neuen Dienst.
  const next = Date.now() - MIN;
  await db.ref('shift/anna').set({ start: next, pannen: 0, updatedAt: next });
  await db.ref('status/anna').set({ state: 'onDuty', since: next });
  const messaging = fakeMessaging();

  const result = await createRelay({ db, messaging, log: quiet }).checkShift('anna', value);

  assert.strictEqual(result.skipped, 'inzwischen geaendert');
  assert.strictEqual((await db.ref('shift/anna/start').get()).val(), next);
  assert.strictEqual((await db.ref('history/anna').get()).exists(), false);
  assert.strictEqual((await db.ref('status/anna/since').get()).val(), next);
  assert.strictEqual(messaging.sent.length, 0);
});

test('Automatisches Dienstende: ein schon gesicherter Eintrag des Nutzers bleibt unveraendert', async () => {
  const start = Date.now() - DUTY_MAX_MS - MIN;
  const value = await webUser(start, { pannen: 2 });
  // Der Nutzer hat kurz vorher selbst beendet: Sein Eintrag ist schon gesichert, nur der laufende
  // Dienst steht noch in der Datenbank.
  const own = { start, end: start + 9 * HOUR + 30 * MIN, pannen: 3 };
  await db.ref('history/anna/' + start).set(own);
  await db.ref('status/anna').set({ state: 'onDuty', since: start });
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });

  const result = await relay.checkShift('anna', value);

  assert.deepStrictEqual(result, { sent: 0, autoEnded: false, skipped: 'schon gesichert' });
  assert.deepStrictEqual((await db.ref('history/anna/' + start).get()).val(), own);
  assert.strictEqual((await db.ref('shift/anna').get()).exists(), false);
  assert.strictEqual((await db.ref('status/anna').get()).exists(), false);
  assert.strictEqual(messaging.sent.length, 0);
  assert.strictEqual(relay.stats.autoEnded, 0);
});

test('Automatisches Dienstende lange nach der Zeit: wird eingetragen, aber nicht mehr gemeldet', async () => {
  const start = Date.now() - 14 * HOUR;
  // So alte Eintraege nimmt die Datenbank von Apps nicht an - der Dienst war zwischendurch aus.
  await db.ref('users/anna/devices').set({ 'fid-anna-web': { platform: 'web' } });
  const value = { start, pannen: 1, updatedAt: start };
  await db.ref('shift/anna').set(value);
  const messaging = fakeMessaging();

  const result = await createRelay({ db, messaging, log: quiet }).checkShift('anna', value);

  assert.deepStrictEqual(result, { sent: 0, autoEnded: true });
  assert.strictEqual((await db.ref('history/anna/' + start + '/end').get()).val(), start + DUTY_MAX_MS);
  assert.strictEqual(messaging.sent.length, 0);
});

test('Laufender Dienst: beobachtet /shift und prueft im Takt', async () => {
  let clock = Date.now();
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet, now: () => clock });
  relay.start();
  try {
    const start = clock - HOUR;
    await webUser(start);
    await new Promise((resolve) => setTimeout(resolve, 300));
    await relay.tickShifts();
    assert.strictEqual(messaging.sent.length, 0, 'nach einer Stunde ist nichts faellig');

    clock = start + 4 * HOUR + 1000;
    await relay.tickShifts();
    assert.deepStrictEqual(messaging.sent.map((m) => m.data.type), ['shiftHalf', 'shiftHalf']);

    // Zaehler geaendert (child_changed) - kein neuer Hinweis, der neue Stand wird uebernommen
    await db.ref('shift/anna').update({ pannen: 3, updatedAt: start + 2 * HOUR });
    await new Promise((resolve) => setTimeout(resolve, 300));
    await relay.idle();
    assert.strictEqual(messaging.sent.length, 2);

    // 10 Stunden nach Beginn laeuft der Dienst noch (nur Abgelaufenes wird still abgehakt) ...
    clock = start + 10 * HOUR + 1000;
    await relay.tickShifts();
    assert.strictEqual(messaging.sent.length, 2);
    assert.strictEqual((await db.ref('shift/anna').get()).exists(), true);
    // ... beendet wird er 10:45 Stunden nach Beginn.
    clock = start + DUTY_MAX_MS + 1000;
    await relay.tickShifts();
    await waitFor(() => messaging.sent.length === 4, 'Meldung zum automatischen Dienstende');
    assert.strictEqual((await db.ref('history/anna/' + start + '/end').get()).val(), start + DUTY_MAX_MS);
    assert.strictEqual((await db.ref('history/anna/' + start + '/pannen').get()).val(), 3);
    assert.strictEqual((await db.ref('shift/anna').get()).exists(), false);

    // Dienstende von Hand: Merkliste verschwindet, es kommt nichts mehr
    const next = clock - 5 * HOUR;
    await db.ref('shift/anna').set({ start: next, pannen: 0, updatedAt: next });
    await new Promise((resolve) => setTimeout(resolve, 300));
    await relay.idle();
    assert.strictEqual(messaging.sent.length, 6, 'Halbzeit des neuen Dienstes');
    assert.strictEqual((await db.ref('shiftPush/anna/start').get()).val(), next);
    await db.ref('shift/anna').remove();
    await new Promise((resolve) => setTimeout(resolve, 300));
    await relay.idle();
    assert.strictEqual((await db.ref('shiftPush/anna').get()).exists(), false);
    clock = next + DUTY_MAX_MS + 1000;
    await relay.tickShifts();
    assert.strictEqual(messaging.sent.length, 6);
  } finally {
    await relay.stop();
  }
});

test('Aufraeumen: Merkzettel zu Diensten, die es nicht mehr gibt', async () => {
  const start = Date.now() - 5 * HOUR;
  await db.ref('shift/anna').set({ start, pannen: 0, updatedAt: start });
  await db.ref('shiftPush').set({
    anna: { start, half: true },
    ben: { start: start - HOUR, half: true },   // Dienst inzwischen beendet
  });
  await createRelay({ db, messaging: fakeMessaging(), log: quiet }).sweep();
  assert.deepStrictEqual(Object.keys((await db.ref('shiftPush').get()).val()), ['anna']);
});
