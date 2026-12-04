// Zähler mit Unterkategorien, Batterien, Mitgliedschaften, SEPA – und die Zeitkorrektur beim Dienstbeginn.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  readTally, cloudTally, changeTally, uncategorized, detailRows, detailMode, readCategories, cloudCategories,
  emptyTally, emptyCategories, shown, PANNEN_ARTEN, MITGLIEDER_ARTEN,
} from '../src/tally.js';
import {
  startChoices, roundToHour, resolveClock, parseClock, checkStart, formatTime, formatDate,
  canContinue, START_FUTURE_MS, AUTO_END_MS,
} from '../src/shiftmath.js';
import { Store } from '../src/store.js';
import { fakeBackend, device, memoryStorage, T0, MIN, HOUR } from './helpers.js';

const at = (h, m, s = 0, day = 3) => new Date(2026, 11, day, h, m, s).getTime();
const ALLE_MITGLIEDER = Object.fromEntries(MITGLIEDER_ARTEN.map((art) => [art.key, true]));

// ------------------------------------------------------------------ Zähler

test('Unterkategorien: jede Erfassung zählt in die Gesamtsumme', () => {
  let t = emptyTally();
  t = changeTally(t, 'pannen', 'weiterfahrt', 1);
  t = changeTally(t, 'pannen', 'weiterfahrt', 1);
  t = changeTally(t, 'pannen', 'blSchutzbrief', 1);
  assert.equal(t.pannen, 3);
  assert.deepEqual(t.pannenDetail, { weiterfahrt: 2, blSchutzbrief: 1 });
  t = changeTally(t, 'pannen', 'weiterfahrt', -1);
  assert.equal(t.pannen, 2);
  assert.deepEqual(t.pannenDetail, { weiterfahrt: 1, blSchutzbrief: 1 });
  assert.equal(changeTally(t, 'pannen', 'fehlfahrt', -1), null, 'nie unter 0');
  assert.equal(changeTally(t, 'pannen', 'kind', 1), null, 'Mitgliedschaft gehört nicht zu den Pannen');
  assert.equal(changeTally(t, 'pannen', 'batterien', 1), null, 'Batterien sind keine Pannen');
  assert.equal(changeTally(t, 'pannen', 'werkstatt', 1), null);
});

test('Batterien: eigene Zahl, keine Pannen', () => {
  let t = emptyTally();
  t = changeTally(t, 'batterien', null, 1);
  t = changeTally(t, 'batterien', null, 1);
  t = changeTally(t, 'pannen', null, 1);
  assert.deepEqual([t.pannen, t.batterien], [1, 2]);
  t = changeTally(t, 'batterien', null, -1);
  assert.equal(t.batterien, 1);
  assert.equal(changeTally(emptyTally(), 'batterien', null, -1), null);
  assert.equal(changeTally({ ...emptyTally(), batterien: 999 }, 'batterien', null, 1), null);
});

test('Version 1.7.0: Batterien unter den Pannen werden umgerechnet', () => {
  // 5 Pannen, davon 2 Batterien und 1 Fehlfahrt → 3 Pannen (1 Fehlfahrt, 2 ohne Unterkategorie) und 2 Batterien
  const old = { pannen: 5, pannenDetail: { batterien: 2, fehlfahrt: 1 } };
  assert.deepEqual(readTally(old), { pannen: 3, pannenDetail: { fehlfahrt: 1 }, batterien: 2, mitglieder: 0, mitgliederDetail: {}, sepa: 0 });
  assert.deepEqual(cloudTally(old), { pannen: 3, pannenDetail: { fehlfahrt: 1 }, batterien: 2 });
  assert.deepEqual(readTally(cloudTally(old)), readTally(old), 'einmal umgerechnet bleibt es dabei');
  assert.equal(readTally({ pannen: 1, pannenDetail: { batterien: 1 }, batterien: 2 }).batterien, 3);
  assert.equal(readTally({ pannen: 1, pannenDetail: { batterien: 1 } }).pannen, 0);
});

test('Mitgliedschaften: Unterkategorien inklusive Upgrades zählen mit, SEPA nicht', () => {
  let t = emptyTally();
  for (const key of ['kind', 'plusPartner', 'upgradePlus', 'upgradePremium']) t = changeTally(t, 'mitglieder', key, 1);
  t = changeTally(t, 'sepa', null, 1);
  t = changeTally(t, 'sepa', null, 1);
  assert.equal(t.mitglieder, 4);
  assert.equal(t.sepa, 2);
  assert.equal(t.pannen, 0);
  assert.equal(changeTally(emptyTally(), 'sepa', null, -1), null);
});

test('Ohne Unterkategorie: einfacher Zähler wie bisher; abziehen hält die Summe stimmig', () => {
  let t = emptyTally();
  t = changeTally(t, 'pannen', null, 1);
  t = changeTally(t, 'pannen', 'fehlfahrt', 1);
  t = changeTally(t, 'pannen', 'abschleppenPhz', 1);
  assert.equal(uncategorized(t, 'pannen'), 1);
  t = changeTally(t, 'pannen', null, -1); // zuerst das ohne Unterkategorie
  assert.deepEqual([t.pannen, t.pannenDetail], [2, { fehlfahrt: 1, abschleppenPhz: 1 }]);
  t = changeTally(t, 'pannen', null, -1); // dann von der letzten Unterkategorie mit Inhalt
  assert.deepEqual([t.pannen, t.pannenDetail], [1, { fehlfahrt: 1 }]);
  assert.equal(changeTally(emptyTally(), 'pannen', null, -1), null);
  let full = { ...emptyTally(), pannen: 999 };
  assert.equal(changeTally(full, 'pannen', null, 1), null, 'höchstens 999');
  assert.equal(changeTally(full, 'pannen', 'fehlfahrt', 1), null);
  full = changeTally(full, 'pannen', null, -1);
  assert.equal(full.pannen, 998);
});

test('Gelesene Zähler werden aufgeräumt; in die Datenbank kommen nur echte Werte', () => {
  assert.deepEqual(readTally({ pannen: 2 }), { pannen: 2, pannenDetail: {}, batterien: 0, mitglieder: 0, mitgliederDetail: {}, sepa: 0 });
  assert.deepEqual(readTally({ pannen: 1, pannenDetail: { fehlfahrt: 3, werkstatt: 2, keineAktion: 0 }, sepa: -4, batterien: 1.5 }),
    { pannen: 3, pannenDetail: { fehlfahrt: 3 }, batterien: 0, mitglieder: 0, mitgliederDetail: {}, sepa: 0 });
  assert.deepEqual(cloudTally({ pannen: 0, batterien: 0 }), { pannen: 0 });
  assert.deepEqual(cloudTally({ pannen: 2, pannenDetail: { fehlfahrt: 1 }, batterien: 4, mitglieder: 1, mitgliederDetail: { kind: 1 }, sepa: 3 }),
    { pannen: 2, pannenDetail: { fehlfahrt: 1 }, batterien: 4, mitglieder: 1, mitgliederDetail: { kind: 1 }, sepa: 3 });
});

test('Einstellungen: Pannen einzeln, Batterien und Mitgliedschaften mit je einem Haken', () => {
  assert.deepEqual(readCategories(null), { pannen: [], batterien: false, mitglieder: false, mitgliederArten: false });
  assert.deepEqual(readCategories({ pannen: ['fehlfahrt', 'weiterfahrt', 'werkstatt'], batterien: true, mitglieder: true, mitgliederArten: true }),
    { pannen: ['weiterfahrt', 'fehlfahrt'], batterien: true, mitglieder: true, mitgliederArten: true });
  assert.equal(readCategories({ mitglieder: false, mitgliederArten: true }).mitgliederArten, false, 'Unterkategorien nur mit Mitgliedschaften');
  const cloud = cloudCategories({ pannen: ['fehlfahrt'], batterien: true, mitglieder: true, mitgliederArten: true }, 5);
  assert.deepEqual(cloud, { pannen: { fehlfahrt: true }, zaehler: { batterien: true, mitglieder: true }, mitglieder: ALLE_MITGLIEDER, sepa: true, updatedAt: 5 });
  assert.deepEqual(readCategories(cloud), { pannen: ['fehlfahrt'], batterien: true, mitglieder: true, mitgliederArten: true });
  assert.deepEqual(cloudCategories({ mitglieder: true }, 6), { zaehler: { mitglieder: true }, updatedAt: 6 });
  assert.deepEqual(readCategories({ zaehler: { mitglieder: true }, updatedAt: 6 }), { pannen: [], batterien: false, mitglieder: true, mitgliederArten: false });
  assert.deepEqual(cloudCategories({}, 7), { updatedAt: 7 });
  assert.equal(PANNEN_ARTEN.length, 7);
  assert.equal(MITGLIEDER_ARTEN.length, 9);
});

test('Einstellungen von Version 1.7.0 werden verstanden', () => {
  assert.deepEqual(readCategories({ pannen: ['batterien', 'weiterfahrt'], mitglieder: ['kind'], sepa: false }),
    { pannen: ['weiterfahrt'], batterien: true, mitglieder: true, mitgliederArten: true });
  assert.deepEqual(readCategories({ pannen: [], mitglieder: [], sepa: true }),
    { pannen: [], batterien: false, mitglieder: true, mitgliederArten: true });
  assert.deepEqual(readCategories({ pannen: [], mitglieder: [], sepa: false }), emptyCategories(), 'ohne Haken: keine Mitgliedschaften');
  assert.deepEqual(readCategories({ pannen: { batterien: true }, mitglieder: { plusEinzel: true }, updatedAt: 1 }),
    { pannen: [], batterien: true, mitglieder: true, mitgliederArten: true });
});

test('Startseite und Aufschlüsselung richten sich nach den Haken', () => {
  const none = readCategories(null);
  assert.deepEqual(['pannen', 'batterien', 'mitglieder'].map((c) => shown(none, c)), [true, false, false]);
  assert.equal(detailMode(none, 'pannen'), false);
  assert.equal(detailMode(none, 'mitglieder'), false);
  const gesamt = { pannen: [], batterien: true, mitglieder: true, mitgliederArten: false };
  assert.deepEqual(['pannen', 'batterien', 'mitglieder'].map((c) => shown(gesamt, c)), [true, true, true]);
  assert.equal(detailMode(gesamt, 'mitglieder'), false, 'nur Gesamtzahl: nichts zum Antippen');
  assert.equal(detailMode(gesamt, 'batterien'), false);
  const categories = { pannen: ['weiterfahrt', 'fehlfahrt'], batterien: false, mitglieder: true, mitgliederArten: true };
  const t = { pannen: 4, pannenDetail: { weiterfahrt: 1, blSchutzbrief: 1 }, mitglieder: 3, mitgliederDetail: { kind: 1 }, sepa: 1 };
  assert.deepEqual(detailRows(t, categories, 'pannen').map((r) => [r.label, r.value, r.off]), [
    ['Weiterfahrt möglich', 1, false],
    ['Fehlfahrt', 0, false],
    ['B&L Schutzbrief', 1, true], // ausgeschaltet, aber in dieser Schicht gezählt
    ['Ohne Unterkategorie', 2, false],
  ]);
  const rows = detailRows(t, categories, 'mitglieder');
  assert.equal(rows.filter((r) => r.kind === 'art').length, 9, 'alle neun auf einmal');
  assert.deepEqual(rows.slice(-2).map((r) => [r.kind, r.value]), [['ohne', 2], ['sepa', 1]]);
  // Mitgliedschaften wieder ohne Unterkategorien: in alten Schichten bleibt alles sichtbar
  const old = detailRows(t, { mitglieder: true }, 'mitglieder');
  assert.deepEqual(old.map((r) => [r.kind, r.value, r.off]), [['art', 1, true], ['ohne', 2, false], ['sepa', 1, true]]);
});

// ------------------------------------------------------------------ Zeitkorrektur

test('Dienstbeginn: zuerst die nächstgelegene volle Stunde, dann genau so', () => {
  const show = (t) => startChoices(t).map((c) => c.kind + ' ' + formatTime(c.time));
  assert.deepEqual(show(at(6, 12, 40)), ['hour 06:00', 'exact 06:12']);
  assert.deepEqual(show(at(5, 47)), ['hour 06:00', 'exact 05:47']);
  assert.deepEqual(show(at(9, 30)), ['hour 10:00', 'exact 09:30'], 'ab halb: nächste Stunde');
  assert.deepEqual(show(at(10, 29, 59)), ['hour 10:00', 'exact 10:29'], 'bis 29: diese Stunde');
  assert.deepEqual(show(at(6, 0, 20)), ['exact 06:00'], 'genau zur vollen Stunde: nichts zu runden');
  assert.equal(formatDate(roundToHour(at(23, 45))), 'Fr., 04.12.2026', 'über Mitternacht');
  assert.equal(formatTime(roundToHour(at(0, 20, 0, 4))), '00:00');
  for (let m = 0; m < 60; m++) for (const choice of startChoices(at(6, m))) assert.ok(choice.time - at(6, m) <= START_FUTURE_MS);
});

test('Freie Eingabe: Uhrzeit lesen und dem richtigen Tag zuordnen', () => {
  assert.deepEqual(parseClock('6:05'), { hours: 6, minutes: 5 });
  assert.deepEqual(parseClock(' 18.30 '), { hours: 18, minutes: 30 });
  assert.equal(parseClock('24:00'), null);
  assert.equal(parseClock('6 Uhr'), null);
  const now = at(0, 30, 0, 4);
  assert.equal(formatDate(resolveClock(22, 0, now)) + ' ' + formatTime(resolveClock(22, 0, now)), 'Do., 03.12.2026 22:00');
  assert.equal(formatDate(resolveClock(0, 50, now)), 'Fr., 04.12.2026');
  assert.equal(formatTime(resolveClock(4, 10, at(6, 20))), '04:10', 'zwei Stunden zu spät angemeldet');
});

test('Erlaubter Dienstbeginn: höchstens 30 Minuten voraus, nicht vor dem letzten Dienst', () => {
  const now = at(8, 0);
  assert.equal(checkStart(now - 2 * HOUR, now), null);
  assert.equal(checkStart(now + 29 * MIN, now), null);
  assert.equal(checkStart(now + 31 * MIN, now), 'zukunft');
  assert.equal(checkStart(now - AUTO_END_MS + 2 * MIN, now), null);
  assert.equal(checkStart(now - AUTO_END_MS, now), 'zu-frueh');
  assert.equal(checkStart(now - HOUR, now, now - 30 * MIN), 'ueberschneidung');
  assert.equal(checkStart(now - HOUR, now, now - HOUR), null);
});

test('Korrigierter Dienstbeginn gilt für alles; der Status ist sofort aktiv', () => {
  const store = new Store(memoryStorage());
  const tap = at(6, 12);
  store.startShift(tap);
  assert.equal(store.correctStart(at(6, 0), tap + 5000), null);
  assert.equal(store.state.shift.start, at(6, 0));
  assert.equal(store.state.shift.updatedAt, tap + 5000, 'Zeitpunkt der Eingabe, nicht des Abgleichs');
  assert.equal(store.state.hints.start, at(6, 0));
  // zwei Stunden zu spät angemeldet: auf 04:10 legen → Prozent, Hinweise und Automatik zählen ab 04:10
  assert.equal(store.correctStart(at(4, 10), tap + 9000), null);
  assert.equal(store.tick(at(8, 11)).half, true, 'Halbzeit zählt vom korrigierten Beginn');
  assert.equal(store.correctStart(tap + 31 * MIN, tap + 10_000), 'zukunft');
  assert.equal(store.tick(at(14, 55)).autoEnded.end, at(4, 10) + AUTO_END_MS);
  assert.equal(store.correctStart(at(6, 0), at(15, 0)), 'kein-dienst');
});

test('Aufgerundeter Beginn: der Dienst steht schon im Status, die Zeit zählt ab dem Beginn', () => {
  const store = new Store(memoryStorage());
  store.setAccount({ code: '123456', name: 'Anna' });
  const tap = at(5, 47);
  store.startShift(tap);
  assert.equal(store.correctStart(at(6, 0), tap + 3000), null);
  assert.equal(store.wantedStatus(tap + 4000), at(6, 0), 'Freunde sehen den offiziellen Beginn sofort');
  assert.equal(store.tick(tap + 4000).half, false);
  // Beginn erst nach der letzten Schicht
  const ended = store.endShift(tap + 5000);
  assert.equal(ended.end, at(6, 0), 'Ende nie vor dem Beginn');
  store.startShift(tap + 6000);
  assert.equal(store.correctStart(at(5, 30), tap + 7000), 'ueberschneidung');
});

test('„Dienstende“ versehentlich: der vorherige Dienst kann samt Zählern weiterlaufen', () => {
  assert.equal(canContinue(at(6, 0), false, at(9, 0)), true);
  assert.equal(canContinue(at(6, 0), true, at(9, 0)), false, 'nicht nach einem automatischen Dienstende');
  assert.equal(canContinue(at(6, 0), false, at(6, 0) + AUTO_END_MS), false, 'nicht mehr nach 10:45 Stunden');
  const store = new Store(memoryStorage());
  store.startShift(at(6, 0));
  store.changeCount('pannen', null, 1, at(7, 0));
  store.changeCount('batterien', null, 1, at(7, 1));
  store.endShift(at(9, 0));
  assert.equal(store.continuable(at(10, 0)).start, at(6, 0));
  assert.equal(store.continuable(at(6, 0) + AUTO_END_MS), null);
  assert.equal(store.continuePrevious(at(6, 0), at(10, 0)), false, 'ohne neu begonnenen Dienst nichts zu tun');
  store.startShift(at(10, 0));
  assert.equal(store.continuePrevious(at(6, 0), at(10, 0) + 5000), true);
  assert.equal(store.state.shift.start, at(6, 0));
  assert.deepEqual([store.state.shift.pannen, store.state.shift.batterien], [1, 1]);
  assert.equal(store.historyList().length, 0, 'die Schicht steht nicht mehr in der Historie');
  assert.ok(store.state.deletes.includes(at(6, 0)), 'ihre Sicherung im Konto wird wieder entfernt');
  assert.equal(store.tick(at(16, 46)).autoEnded.end, at(6, 0) + AUTO_END_MS, 'automatisches Ende vom ursprünglichen Beginn');
});

test('Später korrigiert: Hinweise, die zum neuen Beginn noch nicht fällig sind, kommen wieder', () => {
  const store = new Store(memoryStorage());
  store.startShift(at(6, 0));
  assert.equal(store.tick(at(10, 1)).half, true);
  // Eigentlich erst um 07:00 begonnen
  assert.equal(store.correctStart(at(7, 0), at(10, 2)), null);
  assert.equal(store.tick(at(10, 3)).half, false);
  assert.equal(store.tick(at(11, 1)).half, true, 'Halbzeit jetzt zum richtigen Zeitpunkt');
});

test('Dienstende und „Rückgängig“ behalten alle Zähler', () => {
  const store = new Store(memoryStorage());
  store.startShift(T0);
  store.changeCount('pannen', 'fehlfahrt', 1, T0 + MIN);
  store.changeCount('mitglieder', 'premiumPartner', 1, T0 + 2 * MIN);
  store.changeCount('sepa', null, 1, T0 + 3 * MIN);
  store.changeCount('batterien', null, 1, T0 + 4 * MIN);
  const entry = store.endShift(T0 + 5 * HOUR);
  assert.deepEqual([entry.pannen, entry.pannenDetail, entry.batterien, entry.mitglieder, entry.mitgliederDetail, entry.sepa],
    [1, { fehlfahrt: 1 }, 1, 1, { premiumPartner: 1 }, 1]);
  assert.deepEqual(store.dirtyHistory()[String(T0)], {
    start: T0, end: T0 + 5 * HOUR, pannen: 1, pannenDetail: { fehlfahrt: 1 }, batterien: 1, mitglieder: 1, mitgliederDetail: { premiumPartner: 1 }, sepa: 1,
  });
  store.undoEnd(T0, T0 + 5 * HOUR + 1000);
  assert.equal(store.state.shift.mitglieder, 1);
  assert.deepEqual(store.state.shift.pannenDetail, { fehlfahrt: 1 });
});

test('Einstellungen: jüngere Änderung gewinnt, fehlende im Konto werden wieder gesichert', () => {
  const store = new Store(memoryStorage());
  assert.equal(store.cloudCategories(), null, 'nie etwas gewählt: nichts hochzuladen');
  store.setCategories({ pannen: ['fehlfahrt'] }, 1000);
  assert.deepEqual(store.cloudCategories(), { pannen: { fehlfahrt: true }, updatedAt: 1000 });
  store.applyRemoteCategories({ zaehler: { batterien: true }, updatedAt: 900 }); // älter: bleibt
  assert.deepEqual(store.categories(), { pannen: ['fehlfahrt'], batterien: false, mitglieder: false, mitgliederArten: false });
  store.confirmCategories(store.cloudCategories());
  assert.equal(store.state.categories.dirty, false);
  store.applyRemoteCategories({ zaehler: { mitglieder: true }, mitglieder: ALLE_MITGLIEDER, sepa: true, updatedAt: 2000 }); // jünger: gewinnt
  assert.deepEqual(store.categories(), { pannen: [], batterien: false, mitglieder: true, mitgliederArten: true });
  assert.equal(store.state.categories.dirty, false);
  store.applyRemoteCategories(null); // im Konto verschwunden (z. B. Konto neu angelegt)
  assert.equal(store.state.categories.dirty, true);
});

// ------------------------------------------------------------------ Abgleich

test('Abgleich: Zähler stehen im laufenden Dienst und in der Sicherung; Einstellungen wandern mit', async () => {
  const backend = fakeBackend();
  const phone = device(backend);
  phone.clock.now = T0;
  phone.sync.setUser('anna');
  await phone.sync.flush();

  phone.store.setCategories({ pannen: ['weiterfahrt'], batterien: true, mitglieder: true, mitgliederArten: true }, T0);
  phone.store.startShift(T0);
  phone.store.correctStart(T0 - 30 * MIN, T0 + 1000);
  phone.store.changeCount('pannen', 'weiterfahrt', 1, T0 + MIN);
  phone.store.changeCount('batterien', null, 1, T0 + MIN + 1000);
  phone.store.changeCount('mitglieder', 'kind', 1, T0 + 2 * MIN);
  phone.store.changeCount('sepa', null, 1, T0 + 3 * MIN);
  phone.clock.now = T0 + 3 * MIN;
  await phone.sync.flush();
  assert.deepEqual(backend.read('settings/anna'), { pannen: { weiterfahrt: true }, zaehler: { batterien: true, mitglieder: true }, mitglieder: ALLE_MITGLIEDER, sepa: true, updatedAt: T0 });
  assert.deepEqual(backend.read('shift/anna'), {
    start: T0 - 30 * MIN, pannen: 1, pannenDetail: { weiterfahrt: 1 }, batterien: 1, mitglieder: 1, mitgliederDetail: { kind: 1 }, sepa: 1, updatedAt: T0 + 3 * MIN,
  });

  // zweites Gerät: bekommt Einstellungen und den laufenden Dienst samt Zählern
  const laptop = device(backend);
  laptop.clock.now = T0 + 4 * MIN;
  laptop.sync.setUser('anna');
  await laptop.sync.flush();
  assert.deepEqual(laptop.store.categories(), { pannen: ['weiterfahrt'], batterien: true, mitglieder: true, mitgliederArten: true });
  assert.equal(laptop.store.state.shift.start, T0 - 30 * MIN);
  assert.equal(laptop.store.state.shift.sepa, 1);
  assert.equal(laptop.store.state.shift.batterien, 1);

  phone.store.endShift(T0 + 7 * HOUR);
  phone.clock.now = T0 + 7 * HOUR;
  await phone.sync.flush();
  assert.deepEqual(backend.read('history/anna/' + (T0 - 30 * MIN)), {
    start: T0 - 30 * MIN, end: T0 + 7 * HOUR, pannen: 1, pannenDetail: { weiterfahrt: 1 }, batterien: 1, mitglieder: 1, mitgliederDetail: { kind: 1 }, sepa: 1,
  });
  // neues Gerät nach Neuinstallation: Historie samt Aufschlüsselung kommt zurück
  const fresh = device(backend);
  fresh.clock.now = T0 + 8 * HOUR;
  fresh.sync.setUser('anna');
  await fresh.sync.flush();
  assert.deepEqual(fresh.store.historyList()[0].mitgliederDetail, { kind: 1 });
  assert.equal(fresh.store.historyList()[0].batterien, 1);
  assert.equal(fresh.store.categories().mitgliederArten, true);
});

test('Abgleich: Schichten und Einstellungen von Version 1.7.0 (Batterien unter den Pannen)', async () => {
  const backend = fakeBackend();
  const start = T0 - 30 * HOUR;
  backend.write('history/anna/' + start, { start, end: start + 8 * HOUR, pannen: 4, pannenDetail: { batterien: 1, fehlfahrt: 2 } });
  backend.write('settings/anna', { pannen: { batterien: true, fehlfahrt: true }, updatedAt: T0 - HOUR });
  const d = device(backend);
  d.clock.now = T0;
  d.sync.setUser('anna');
  await d.sync.flush();
  const entry = d.store.historyList()[0];
  assert.deepEqual([entry.pannen, entry.pannenDetail, entry.batterien], [3, { fehlfahrt: 2 }, 1]);
  assert.deepEqual(d.store.categories(), { pannen: ['fehlfahrt'], batterien: true, mitglieder: false, mitgliederArten: false });
  assert.equal(d.sync.pending(), false, 'nichts erneut hochzuladen');
});

test('Abgleich: vorherigen Dienst fortgesetzt – Sicherung weg, laufender Dienst wieder im Konto', async () => {
  const backend = fakeBackend();
  const d = device(backend);
  d.clock.now = T0;
  d.sync.setUser('anna');
  await d.sync.flush();
  d.store.startShift(T0);
  d.store.changeCount('pannen', null, 1, T0 + MIN);
  d.store.endShift(T0 + HOUR);
  d.clock.now = T0 + HOUR;
  await d.sync.flush();
  assert.equal(backend.read('history/anna/' + T0).pannen, 1);
  d.store.startShift(T0 + 2 * HOUR);
  assert.equal(d.store.continuePrevious(T0, T0 + 2 * HOUR + 1000), true);
  d.clock.now = T0 + 2 * HOUR + 2000;
  await d.sync.flush();
  assert.equal(backend.read('history/anna/' + T0) ?? null, null);
  assert.equal(backend.read('shift/anna').start, T0);
  assert.equal(backend.read('shift/anna').pannen, 1);
  assert.equal(d.sync.pending(), false);
});

test('Abgleich: Einstellungen ohne Netz geändert – werden mit der Uhrzeit der Änderung nachgeliefert', async () => {
  const backend = fakeBackend();
  const d = device(backend);
  d.clock.now = T0;
  d.sync.setUser('anna');
  await d.sync.flush();
  backend.online = false;
  d.store.setCategories({ pannen: ['fehlfahrt'] }, T0 + MIN);
  assert.equal(await d.sync.flush(), false);
  assert.equal(d.sync.pending(), true);
  backend.online = true;
  d.clock.now = T0 + HOUR;
  await d.sync.flush();
  assert.deepEqual(backend.read('settings/anna'), { pannen: { fehlfahrt: true }, updatedAt: T0 + MIN });
  assert.equal(d.sync.pending(), false);
});
