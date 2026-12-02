// Tests fuer den Push-Dienst (push-relay/relay.js) gegen den Datenbank-Emulator.
// Der Versand ist durch eine Attrappe ersetzt - es geht keine echte Nachricht hinaus.
const test = require('node:test');
const assert = require('node:assert');
const { initializeApp, deleteApp } = require('firebase-admin/app');
const { getDatabase } = require('firebase-admin/database');
const { createRelay, DUTY_MAX_MS, PUSH_TTL_MS, MAX_DEVICES_PER_USER } = require('../push-relay/relay');

// Eigener Datenbank-Namensraum, damit sich diese Tests und die Regel-Tests nicht stoeren.
const app = initializeApp(
  { projectId: 'demo-dienstzeit', databaseURL: 'https://demo-dienstzeit-relay.firebaseio.com' },
  'relay-test',
);
const db = getDatabase(app);
const HOUR = 3600 * 1000;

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

test('Ungueltige oder abgelaufene Status loesen nichts aus', async () => {
  const messaging = fakeMessaging();
  const relay = createRelay({ db, messaging, log: quiet });
  await relay.handleStatus('anna', null);
  await relay.handleStatus('anna', { state: 'frei', since: Date.now() });
  await relay.handleStatus('anna', { state: 'onDuty', since: 'gestern' });
  await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() - DUTY_MAX_MS - 1000 });
  await relay.handleStatus('anna', { state: 'onDuty', since: Date.now() + 2 * HOUR });
  assert.strictEqual(messaging.sent.length, 0);
  assert.strictEqual((await db.ref('pushState/anna').get()).val(), null);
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
    ben: { state: 'onDuty', since: now - 11 * HOUR },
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
  const relay = createRelay({ db, messaging, log: quiet });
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

    // Dienstende und neuer Dienstbeginn von Ben -> Anna wird benachrichtigt
    await db.ref('status/ben').remove();
    const next = Date.now();
    await db.ref('status/ben').set({ state: 'onDuty', since: next });
    await waitFor(() => messaging.sent.length === 4, 'Meldung nach neuem Dienstbeginn von Ben');
    await relay.idle();
    assert.strictEqual(messaging.sent[3].fid, 'fid-anna');
    assert.strictEqual(messaging.sent[3].data.name, 'Ben');
    assert.strictEqual((await db.ref('pushState/ben').get()).val(), next);
  } finally {
    await relay.stop();
  }
});
