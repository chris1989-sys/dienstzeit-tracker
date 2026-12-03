import { test } from 'node:test';
import assert from 'node:assert/strict';
import { fakeBackend, device, memoryStorage, T0, MIN, HOUR } from './helpers.js';

/** Zähler ohne Unterkategorien, Mitgliedschaften und SEPA (so sieht ein Dienst ohne diese Eingaben aus). */
const Z = { pannenDetail: {}, batterien: 0, mitglieder: 0, mitgliederDetail: {}, sepa: 0 };

const UID = 'anna';

/** Angemeldetes Gerät, erster Abgleich schon gelaufen. */
async function signedIn(backend, options = {}) {
  const d = device(backend, options);
  d.clock.now = options.now ?? T0;
  d.sync.setUser(options.uid ?? UID);
  await d.sync.flush();
  return d;
}

test('Mit Netz: Dienstbeginn, Pannen und Dienstende stehen sofort im Konto', async () => {
  const backend = fakeBackend();
  const d = await signedIn(backend);

  d.store.startShift(T0);
  assert.equal(await d.sync.flush(), true);
  assert.deepEqual(backend.read('shift/anna'), { start: T0, pannen: 0, updatedAt: T0 });
  assert.equal(d.sync.pending(), false);

  d.clock.now = T0 + 30 * MIN;
  d.store.changePannen(1, d.clock.now);
  await d.sync.flush();
  assert.deepEqual(backend.read('shift/anna'), { start: T0, pannen: 1, updatedAt: T0 + 30 * MIN });

  d.clock.now = T0 + 8 * HOUR;
  d.store.endShift(d.clock.now);
  await d.sync.flush();
  assert.equal(backend.read('shift/anna'), null, 'der laufende Dienst ist abgemeldet');
  assert.deepEqual(backend.read('history/anna'), { [String(T0)]: { start: T0, end: T0 + 8 * HOUR, pannen: 1 } });
  assert.equal(d.sync.pending(), false);
});

test('Ohne Netz: alles bleibt auf dem Gerät und wird später mit den echten Uhrzeiten nachgeliefert', async () => {
  const backend = fakeBackend();
  const d = await signedIn(backend);

  backend.online = false;
  d.store.startShift(T0);
  assert.equal(await d.sync.flush(), false);
  assert.equal(d.sync.pending(), true, 'Hinweis „wird synchronisiert“');
  assert.equal(d.sync.offline, true);
  assert.deepEqual(d.timers.delays(), [5000], 'neuer Versuch ist eingeplant');

  d.clock.now = T0 + 2 * HOUR;
  d.store.changePannen(1, d.clock.now);
  await d.sync.flush();
  d.clock.now = T0 + 8 * HOUR + 7 * MIN;
  d.store.endShift(d.clock.now);
  await d.sync.flush();
  assert.equal(backend.read('shift/anna'), null);
  assert.equal(backend.read('history/anna'), null);
  assert.equal(d.sync.pending(), true);

  // Verbindung erst 40 Minuten nach Dienstende wieder da.
  d.clock.now = T0 + 8 * HOUR + 47 * MIN;
  backend.online = true;
  assert.equal(await d.sync.flush(), true);
  assert.deepEqual(backend.read('history/anna'), {
    [String(T0)]: { start: T0, end: T0 + 8 * HOUR + 7 * MIN, pannen: 1 },
  }, 'Beginn und Ende sind die Zeiten der Eingabe, nicht der Übertragung');
  assert.equal(backend.read('shift/anna'), null);
  assert.equal(d.sync.pending(), false);
  assert.equal(d.sync.offline, false);
});

test('Ohne Netz und Seite zwischendurch geschlossen: beim nächsten Öffnen wird nachgeliefert', async () => {
  const backend = fakeBackend();
  const storage = memoryStorage();
  const first = await signedIn(backend, { storage });
  backend.online = false;
  first.store.startShift(T0);
  first.store.changePannen(1, T0 + HOUR);
  await first.sync.flush();
  // Seite zu, später wieder auf (derselbe Speicher, alles andere neu) – weiterhin ohne Netz.
  const second = device(backend, { storage });
  second.clock.now = T0 + 3 * HOUR;
  second.sync.setUser(UID);
  await second.sync.flush();
  assert.deepEqual(second.store.state.shift, { start: T0, pannen: 1, ...Z, updatedAt: T0 + HOUR });
  second.store.endShift(T0 + 4 * HOUR);
  await second.sync.flush();
  // Wieder zu. Tags darauf mit Netz geöffnet.
  const third = device(backend, { storage });
  third.clock.now = T0 + 26 * HOUR;
  backend.online = true;
  third.sync.setUser(UID);
  assert.equal(await third.sync.flush(), true);
  assert.deepEqual(backend.read('history/anna'), { [String(T0)]: { start: T0, end: T0 + 4 * HOUR, pannen: 1 } });
  assert.equal(backend.read('shift/anna'), null);
  assert.equal(third.sync.pending(), false);
});

test('Dienstbeginn ohne Netz, Verbindung kommt während des Dienstes: laufender Dienst wird nachgetragen', async () => {
  const backend = fakeBackend();
  const d = await signedIn(backend);
  backend.online = false;
  d.store.startShift(T0);
  d.store.changePannen(1, T0 + 20 * MIN);
  await d.sync.flush();
  backend.online = true;
  d.clock.now = T0 + 45 * MIN;
  await d.sync.flush();
  assert.deepEqual(backend.read('shift/anna'), { start: T0, pannen: 1, updatedAt: T0 + 20 * MIN });
});

test('Neues Gerät: nach der Anmeldung kommt die gesicherte Historie von selbst zurück', async () => {
  const backend = fakeBackend();
  const old = await signedIn(backend);
  for (let day = 0; day < 3; day++) {
    const start = T0 + day * 24 * HOUR;
    old.store.startShift(start);
    old.store.changePannen(1, start + HOUR);
    old.store.endShift(start + 8 * HOUR);
  }
  old.clock.now = T0 + 3 * 24 * HOUR;
  await old.sync.flush();
  assert.equal(Object.keys(backend.read('history/anna')).length, 3);

  const fresh = await signedIn(backend, { now: T0 + 4 * 24 * HOUR });
  assert.equal(fresh.store.historyList().length, 3);
  assert.equal(fresh.sync.restored, 3);
  assert.deepEqual(fresh.store.historyList()[0], { start: T0 + 2 * 24 * HOUR, end: T0 + 2 * 24 * HOUR + 8 * HOUR, pannen: 1, ...Z });
  assert.equal(fresh.sync.pending(), false, 'nichts davon muss wieder hochgeladen werden');
  assert.equal(backend.log.filter((line) => line.startsWith('PATCH history')).length, 1);
});

test('Erst ohne Anmeldung benutzt, dann angemeldet: die Schichten des Geräts werden gesichert', async () => {
  const backend = fakeBackend();
  const d = device(backend);
  d.store.startShift(T0);
  d.store.endShift(T0 + 8 * HOUR);
  d.store.startShift(T0 + 24 * HOUR);
  d.clock.now = T0 + 25 * HOUR;
  assert.equal(d.sync.pending(), false, 'ohne Anmeldung wartet nichts auf Übertragung');
  d.sync.setUser(UID);
  await d.sync.flush();
  assert.deepEqual(Object.keys(backend.read('history/anna')), [String(T0)]);
  assert.equal(backend.read('shift/anna').start, T0 + 24 * HOUR);
});

test('Rückgängig nach dem Sichern: Eintrag verschwindet aus dem Konto, der Dienst läuft wieder', async () => {
  const backend = fakeBackend();
  const d = await signedIn(backend);
  d.store.startShift(T0);
  await d.sync.flush();
  d.clock.now = T0 + 5 * HOUR;
  d.store.endShift(d.clock.now);
  await d.sync.flush();
  assert.notEqual(backend.read('history/anna'), null);
  d.clock.now += 3000;
  assert.equal(d.store.undoEnd(T0, d.clock.now), true);
  await d.sync.flush();
  assert.equal(backend.read('history/anna'), null);
  assert.deepEqual(backend.read('shift/anna'), { start: T0, pannen: 0, updatedAt: T0 + 5 * HOUR + 3000 });
  assert.equal(d.sync.pending(), false);
});

test('Zwei Geräte: Beginn auf dem einen, Ende auf dem anderen', async () => {
  const backend = fakeBackend();
  const phone = await signedIn(backend);
  const laptop = await signedIn(backend);

  phone.store.startShift(T0);
  await phone.sync.flush();
  laptop.clock.now = T0 + HOUR;
  await laptop.sync.flush();
  assert.equal(laptop.store.state.shift.start, T0, 'der Laptop zeigt den laufenden Dienst');

  laptop.store.changePannen(1, T0 + 2 * HOUR);
  laptop.clock.now = T0 + 6 * HOUR;
  laptop.store.endShift(laptop.clock.now);
  await laptop.sync.flush();

  phone.clock.now = T0 + 6 * HOUR + MIN;
  await phone.sync.flush();
  assert.equal(phone.store.state.shift, null, 'auch auf dem Handy ist der Dienst beendet');
  assert.deepEqual(phone.store.historyList(), [{ start: T0, end: T0 + 6 * HOUR, pannen: 1, ...Z }]);
  assert.equal(phone.sync.pending(), false);
});

test('Zwei Geräte: Der Eintrag der woanders beendeten Schicht fehlt noch – es wird nachgefragt', async () => {
  const backend = fakeBackend();
  const phone = await signedIn(backend);
  phone.store.startShift(T0);
  await phone.sync.flush();
  // Der Push-Dienst (oder ein zweites Gerät) hat den Dienst abgemeldet, die Sicherung folgt gleich.
  backend.write('shift/anna', null);
  phone.clock.now = T0 + 10 * HOUR - MIN;
  await phone.sync.flush();
  assert.equal(phone.store.state.shift, null);
  assert.equal(phone.store.historyList().length, 0);
  assert.ok(phone.timers.delays().includes(3000), 'Nachfrage ist eingeplant');
  backend.write('history/anna/' + T0, { start: T0, end: T0 + 9 * HOUR, pannen: 0 });
  await phone.timers.runAll();
  await phone.sync.flush();
  assert.equal(phone.store.historyList().length, 1);
});

test('Zwei Geräte ohne Netz: Die spätere Eingabe gewinnt, egal wer zuerst überträgt', async () => {
  const backend = fakeBackend();
  const a = await signedIn(backend);
  const b = await signedIn(backend);
  a.store.startShift(T0);
  await a.sync.flush();
  await b.sync.flush();
  backend.online = false;
  a.store.changePannen(1, T0 + 10 * MIN); // früher
  b.store.changePannen(1, T0 + 20 * MIN);
  b.store.changePannen(1, T0 + 21 * MIN); // später: Stand 2
  backend.online = true;
  b.clock.now = a.clock.now = T0 + 30 * MIN;
  await b.sync.flush(); // das Gerät mit der späteren Eingabe überträgt zuerst
  await a.sync.flush();
  assert.equal(backend.read('shift/anna').pannen, 2);
  assert.equal(a.store.state.shift.pannen, 2);
  assert.equal(a.sync.pending(), false);
});

test('Nach 10 Stunden beendet auch der Push-Dienst – der Eintrag des Geräts hat Vorrang', async () => {
  const backend = fakeBackend();
  const d = await signedIn(backend);
  d.store.startShift(T0);
  await d.sync.flush();
  backend.online = false;
  d.clock.now = T0 + 7 * HOUR;
  d.store.changePannen(1, d.clock.now);
  d.clock.now = T0 + 8 * HOUR;
  d.store.endShift(d.clock.now); // kommt mangels Netz nicht an
  await d.sync.flush();
  // Der Push-Dienst sieht nur den alten Stand und beendet nach 10 Stunden von sich aus.
  backend.write('shift/anna', null);
  backend.write('history/anna/' + T0, { start: T0, end: T0 + 10 * HOUR, pannen: 0, auto: true });
  backend.online = true;
  d.clock.now = T0 + 11 * HOUR;
  await d.sync.flush();
  assert.deepEqual(backend.read('history/anna/' + T0), { start: T0, end: T0 + 8 * HOUR, pannen: 1 });
  assert.equal(d.sync.pending(), false);
});

test('Status für Freunde: nur mit eingerichtetem Konto, sichtbar und im Dienst', async () => {
  const backend = fakeBackend();
  const d = await signedIn(backend);
  d.store.startShift(T0);
  await d.sync.flush();
  assert.equal(backend.read('status/anna'), null, 'ohne Freunde-Konto kein Status');

  backend.write('users/anna', { code: '123456', notify: 'onDuty', visible: true });
  backend.write('profiles/anna/name', 'Anna');
  const again = await signedIn(backend, { storage: d.storage, now: T0 + MIN });
  assert.deepEqual(again.store.state.account, { code: '123456', name: 'Anna' });
  assert.equal(again.store.state.notify, 'onDuty', 'Einstellungen des Kontos übernommen');
  assert.deepEqual(backend.read('status/anna'), { state: 'onDuty', since: T0 });

  again.store.setVisible(false);
  await again.sync.flush();
  assert.equal(backend.read('status/anna'), null, 'unsichtbar: Status ist weg');
  assert.equal(backend.read('users/anna/visible'), false);
  again.store.setVisible(true);
  await again.sync.flush();
  assert.deepEqual(backend.read('status/anna'), { state: 'onDuty', since: T0 });

  again.clock.now = T0 + 8 * HOUR;
  again.store.endShift(again.clock.now);
  await again.sync.flush();
  assert.equal(backend.read('status/anna'), null);
  assert.equal(again.sync.pending(), false);
});

test('Status: der eines anderen Dienstes (Android-Handy desselben Kontos) bleibt stehen', async () => {
  const backend = fakeBackend();
  backend.write('users/anna', { code: '123456', notify: 'always', visible: true });
  backend.write('profiles/anna/name', 'Anna');
  const d = await signedIn(backend);
  d.store.startShift(T0);
  await d.sync.flush();
  // Das Android-Handy beginnt später seinen eigenen Dienst und setzt den Status neu.
  backend.write('status/anna', { state: 'onDuty', since: T0 + HOUR });
  d.clock.now = T0 + 2 * HOUR;
  d.store.endShift(d.clock.now);
  await d.sync.flush();
  assert.deepEqual(backend.read('status/anna'), { state: 'onDuty', since: T0 + HOUR });
  assert.equal(d.store.state.statusSince, null);
});

test('Zweites Gerät beendet den Dienst: Der Status für Freunde verschwindet trotzdem', async () => {
  const backend = fakeBackend();
  backend.write('users/anna', { code: '123456', notify: 'always', visible: true });
  backend.write('profiles/anna/name', 'Anna');
  const phone = await signedIn(backend);
  const laptop = await signedIn(backend);
  phone.store.startShift(T0);
  await phone.sync.flush();
  laptop.clock.now = T0 + HOUR;
  await laptop.sync.flush();
  laptop.clock.now = T0 + 2 * HOUR;
  laptop.store.endShift(laptop.clock.now);
  await laptop.sync.flush();
  assert.equal(backend.read('status/anna'), null);
});

test('Lehnt der Server einen Eintrag ab, hält das die anderen nicht auf', async () => {
  const backend = fakeBackend();
  const d = await signedIn(backend);
  const bad = String(T0 + 24 * HOUR);
  // Wie die Regeln der Datenbank: ein Schreibzugriff über mehrere Einträge scheitert als Ganzes.
  backend.deny = (method, path, value) =>
    (method === 'PATCH' && Object.keys(value).includes(bad)) || (method === 'PUT' && path.endsWith('/' + bad));
  d.store.startShift(T0);
  d.store.endShift(T0 + 8 * HOUR);
  d.store.startShift(T0 + 24 * HOUR);
  d.store.endShift(T0 + 32 * HOUR);
  d.store.startShift(T0 + 48 * HOUR);
  d.store.endShift(T0 + 56 * HOUR);
  d.clock.now = T0 + 57 * HOUR;
  assert.equal(await d.sync.flush(), true, 'kein endloses Wiederholen');
  assert.deepEqual(Object.keys(backend.read('history/anna')), [String(T0), String(T0 + 48 * HOUR)]);
  assert.equal(d.sync.problem, 'denied');
  const before = backend.log.length;
  await d.sync.flush();
  assert.equal(backend.log.slice(before).filter((line) => line.includes(bad)).length, 0, 'abgelehnter Eintrag wird nicht dauernd neu geschickt');
});

test('Benachrichtigungen: Gerät wird eingetragen, beim Ausschalten wieder ausgetragen', async () => {
  const backend = fakeBackend();
  backend.serverNow = 4711;
  let allowed = true;
  let fid = 'fid-1';
  const push = { wanted: () => allowed, fid: async () => fid };
  const d = await signedIn(backend, { push });
  assert.deepEqual(backend.read('users/anna/devices'), { 'fid-1': { platform: 'web', v: 2, updatedAt: 4711 } });
  assert.deepEqual(d.store.state.push, { wanted: false, fid: 'fid-1', uploaded: 'anna/fid-1' });

  // Der Browser bekommt eine neue Kennung: neuer Eintrag, der alte verschwindet.
  fid = 'fid-2';
  const reopened = await signedIn(backend, { push, storage: d.storage });
  assert.deepEqual(Object.keys(backend.read('users/anna/devices')), ['fid-2']);

  allowed = false;
  await reopened.sync.flush();
  assert.equal(backend.read('users/anna/devices'), null);
  assert.equal(reopened.store.state.push.uploaded, null);
});

test('Abmelden nimmt Status und Geräte-Eintrag zurück – ohne Netz bleibt man angemeldet', async () => {
  const backend = fakeBackend();
  backend.write('users/anna', { code: '123456', notify: 'always', visible: true });
  backend.write('profiles/anna/name', 'Anna');
  const d = await signedIn(backend, { push: { wanted: () => true, fid: async () => 'fid-1' } });
  d.store.startShift(T0);
  await d.sync.flush();
  assert.notEqual(backend.read('status/anna'), null);
  backend.online = false;
  assert.equal(await d.sync.retire(), false);
  backend.online = true;
  assert.equal(await d.sync.retire(), true);
  assert.equal(backend.read('status/anna'), null);
  assert.equal(backend.read('users/anna/devices'), null);
  assert.notEqual(backend.read('shift/anna'), null, 'der Dienst des Kontos läuft weiter');
  d.sync.setUser(null);
  assert.equal(d.store.state.shift.start, T0, 'und auf dem Gerät ebenfalls');
});

test('Anderes Konto am selben Gerät: Die Historie des Geräts wird dorthin gesichert', async () => {
  const backend = fakeBackend();
  const d = await signedIn(backend);
  d.store.startShift(T0);
  d.store.endShift(T0 + 8 * HOUR);
  d.clock.now = T0 + 9 * HOUR;
  await d.sync.flush();
  d.sync.setUser(null);
  d.sync.setUser('bernd');
  await d.sync.flush();
  assert.deepEqual(Object.keys(backend.read('history/bernd')), [String(T0)]);
});

test('Viele Schichten gehen in mehreren Schritten hoch', async () => {
  const backend = fakeBackend();
  const d = device(backend);
  for (let i = 0; i < 450; i++) {
    const start = T0 - (i + 1) * 24 * HOUR;
    d.store.state.history[String(start)] = { start, end: start + 8 * HOUR, pannen: i % 5, dirty: true };
  }
  d.clock.now = T0;
  d.sync.setUser(UID);
  assert.equal(await d.sync.flush(), true);
  assert.equal(Object.keys(backend.read('history/anna')).length, 450);
  assert.equal(backend.log.filter((line) => line.startsWith('PATCH history')).length, 3);
  assert.equal(d.sync.pending(), false);
});
