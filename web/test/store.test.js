import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Store, STORAGE_KEY, sanitize, emptyState } from '../src/store.js';
import { memoryStorage, T0, MIN, HOUR } from './helpers.js';

/** Zähler ohne Unterkategorien, Mitgliedschaften und SEPA (so sieht ein Dienst ohne diese Eingaben aus). */
const Z = { pannenDetail: {}, batterien: 0, mitglieder: 0, mitgliederDetail: {}, sepa: 0 };

const fresh = () => new Store(memoryStorage());

test('Dienstbeginn merkt sich die Uhrzeit des Geräts und setzt den Pannen-Zähler auf 0', () => {
  const store = fresh();
  const shift = store.startShift(T0);
  assert.deepEqual(shift, { start: T0, pannen: 0, ...Z, updatedAt: T0 });
  assert.equal(store.state.shiftDirty, true);
  assert.equal(store.startShift(T0 + MIN), null, 'kein zweiter Dienst, solange einer läuft');
});

test('Pannen-Zähler: hoch, runter, nie unter 0, höchstens 999 – jede Änderung mit Uhrzeit', () => {
  const store = fresh();
  assert.equal(store.changePannen(1, T0), false, 'ohne Dienst kein Zähler');
  store.startShift(T0);
  assert.equal(store.changePannen(-1, T0 + MIN), false);
  assert.equal(store.changePannen(1, T0 + 5 * MIN), true);
  assert.equal(store.changePannen(1, T0 + 9 * MIN), true);
  assert.equal(store.changePannen(-1, T0 + 12 * MIN), true);
  assert.deepEqual(store.state.shift, { start: T0, pannen: 1, ...Z, updatedAt: T0 + 12 * MIN });
  store.state.shift.pannen = 999;
  assert.equal(store.changePannen(1, T0 + 13 * MIN), false);
});

test('Dienstende legt den Eintrag in die Historie; der nächste Dienst zählt Pannen wieder ab 0', () => {
  const store = fresh();
  store.startShift(T0);
  store.changePannen(1, T0 + HOUR);
  store.changePannen(1, T0 + 2 * HOUR);
  const entry = store.endShift(T0 + 8 * HOUR + 5 * MIN);
  assert.deepEqual(entry, { start: T0, end: T0 + 8 * HOUR + 5 * MIN, pannen: 2, ...Z, dirty: true });
  assert.equal(store.state.shift, null);
  assert.deepEqual(store.historyList(), [entry]);
  assert.equal(store.lastFinished().pannen, 2);
  const next = store.startShift(T0 + 24 * HOUR);
  assert.equal(next.pannen, 0);
  // Uhr des Geräts inzwischen zurückgestellt: Das Ende liegt trotzdem nie vor dem Beginn.
  assert.equal(store.endShift(T0).end, T0 + 24 * HOUR);
  assert.equal(store.state.history[String(T0 + 24 * HOUR)].end, T0 + 24 * HOUR);
});

test('Rückgängig nimmt das Dienstende zurück und merkt die Löschung der Sicherung vor', () => {
  const store = fresh();
  store.startShift(T0);
  store.changePannen(1, T0 + MIN);
  store.endShift(T0 + 3 * HOUR);
  assert.equal(store.undoEnd(T0, T0 + 3 * HOUR + 1000), true);
  assert.deepEqual(store.state.shift, { start: T0, pannen: 1, ...Z, updatedAt: T0 + 3 * HOUR + 1000 });
  assert.deepEqual(store.state.history, {});
  assert.deepEqual(store.state.deletes, [T0]);
  assert.equal(store.undoEnd(T0, T0 + 4 * HOUR), false, 'nur direkt nach dem Dienstende');
  // Erneutes Dienstende: Eintrag wieder da, Löschung nicht mehr nötig.
  store.endShift(T0 + 5 * HOUR);
  assert.deepEqual(store.state.deletes, []);
  assert.equal(store.state.history[String(T0)].end, T0 + 5 * HOUR);
});

test('Hinweise kommen je Dienst genau einmal; veraltete werden nur abgehakt', () => {
  const store = fresh();
  store.startShift(T0);
  assert.deepEqual(store.tick(T0 + 239 * MIN), { autoEnded: null, half: false, lastHour: false, secondBreak: false });
  assert.equal(store.tick(T0 + 240 * MIN).half, true);
  assert.equal(store.tick(T0 + 241 * MIN).half, false, 'nicht zweimal');
  assert.equal(store.tick(T0 + 420 * MIN).lastHour, true);
  assert.equal(store.tick(T0 + 421 * MIN).lastHour, false);
  // Zweite Pause: 8:45 Stunden nach Dienstbeginn, genau einmal – auch über ein Schließen der Seite hinweg.
  assert.equal(store.tick(T0 + 524 * MIN).secondBreak, false);
  assert.deepEqual(store.tick(T0 + 525 * MIN), { autoEnded: null, half: false, lastHour: false, secondBreak: true });
  assert.equal(store.tick(T0 + 526 * MIN).secondBreak, false, 'nicht zweimal');
  const reopened = new Store(store.storage);
  assert.equal(reopened.tick(T0 + 530 * MIN).secondBreak, false, 'auch nicht nach dem erneuten Öffnen');
  assert.equal(reopened.state.shift.start, T0, 'der Dienst läuft nach 10 Stunden noch');
  assert.equal(reopened.tick(T0 + 601 * MIN).autoEnded, null);

  const late = fresh();
  late.startShift(T0);
  // Seite war lange zu: Halbzeit ist längst vorbei, die letzte Stunde hat gerade begonnen.
  assert.deepEqual(late.tick(T0 + 430 * MIN), { autoEnded: null, half: false, lastHour: true, secondBreak: false });
  const later = fresh();
  later.startShift(T0);
  assert.deepEqual(later.tick(T0 + 500 * MIN), { autoEnded: null, half: false, lastHour: false, secondBreak: false });
  // Seite erst 9:20 Stunden nach Dienstbeginn geöffnet: Die Erinnerung an die Pause kommt noch ...
  const breakLate = fresh();
  breakLate.startShift(T0);
  assert.deepEqual(breakLate.tick(T0 + 560 * MIN), { autoEnded: null, half: false, lastHour: false, secondBreak: true });
  // ... ab 9:30 Stunden nicht mehr (9 Stunden Arbeitszeit sind dann schon vorbei).
  const breakTooLate = fresh();
  breakTooLate.startShift(T0);
  assert.deepEqual(breakTooLate.tick(T0 + 571 * MIN), { autoEnded: null, half: false, lastHour: false, secondBreak: false });
  assert.equal(breakTooLate.state.hints.secondBreak, true);
});

test('Rückgängig: schon fällige Hinweise kommen nicht noch einmal, spätere weiterhin', () => {
  const store = fresh();
  store.startShift(T0);
  assert.equal(store.tick(T0 + 240 * MIN).half, true);
  store.endShift(T0 + 5 * HOUR);
  assert.equal(store.undoEnd(T0, T0 + 5 * HOUR + 2000), true);
  assert.deepEqual(store.state.hints, { start: T0, half: true, lastHour: false, secondBreak: false });
  assert.deepEqual(store.tick(T0 + 5 * HOUR + 3000), { autoEnded: null, half: false, lastHour: false, secondBreak: false });
  assert.equal(store.tick(T0 + 420 * MIN).lastHour, true);
  assert.equal(store.tick(T0 + 525 * MIN).secondBreak, true);

  // Versehentlich früh beendet und zurückgenommen: Halbzeit kommt später ganz normal.
  const early = fresh();
  early.startShift(T0);
  early.endShift(T0 + 3 * HOUR);
  early.undoEnd(T0, T0 + 3 * HOUR + 1000);
  assert.equal(early.tick(T0 + 240 * MIN).half, true);
});

test('Automatisches Dienstende: 10:45 Stunden nach Beginn – mit Ende genau dann', () => {
  const store = fresh();
  store.startShift(T0);
  store.changePannen(1, T0 + HOUR);
  assert.equal(store.tick(T0 + 10 * HOUR + 44 * MIN).autoEnded, null, 'vorher läuft der Dienst weiter');
  const result = store.tick(T0 + 13 * HOUR); // Seite erst Stunden später wieder geöffnet
  assert.deepEqual(result.autoEnded, { start: T0, end: T0 + 645 * MIN, pannen: 1, ...Z, dirty: true, auto: true });
  assert.equal(store.state.shift, null);
  assert.equal(store.undoEnd(T0, T0 + 13 * HOUR), false, 'ein automatisches Ende lässt sich nicht zurücknehmen');
});

test('Der Stand übersteht das Schließen der Seite', () => {
  const storage = memoryStorage();
  const first = new Store(storage);
  first.startShift(T0);
  first.changePannen(1, T0 + MIN);
  const second = new Store(storage);
  assert.deepEqual(second.state.shift, { start: T0, pannen: 1, ...Z, updatedAt: T0 + MIN });
  assert.equal(second.state.shiftDirty, true);
  second.endShift(T0 + HOUR);
  const third = new Store(storage);
  assert.equal(third.state.shift, null);
  assert.equal(third.historyList().length, 1);
  assert.equal(third.historyList()[0].dirty, true);
});

test('Kaputte oder fremde Daten im Speicher werden verworfen', () => {
  assert.deepEqual(sanitize(null), emptyState());
  assert.deepEqual(sanitize({ v: 2, shift: { start: 1, pannen: 0, updatedAt: 1 } }), emptyState());
  const state = sanitize({
    v: 1,
    shift: { start: 'gestern', pannen: 0, updatedAt: 1 },
    history: {
      [String(T0)]: { start: T0, end: T0 + HOUR, pannen: 1, dirty: true, fremd: 'x' },
      falsch: { start: T0, end: T0 + HOUR, pannen: 1 },
      [String(T0 + 1)]: { start: T0 + 1, end: T0, pannen: 1 },
      [String(T0 + 2)]: { start: T0 + 2, end: T0 + 11 * HOUR, pannen: 1 },
      [String(T0 + 3)]: { start: T0 + 3, end: T0 + HOUR, pannen: -1 },
    },
    deletes: [T0, 'x'],
    notify: 'laut',
    push: { wanted: true, fid: 5 },
  });
  assert.equal(state.shift, null);
  assert.deepEqual(state.history, { [String(T0)]: { start: T0, end: T0 + HOUR, pannen: 1, ...Z, dirty: true } });
  assert.deepEqual(state.deletes, [T0]);
  assert.equal(state.notify, 'always');
  assert.deepEqual(state.push, { wanted: true, fid: null, uploaded: null });

  const storage = memoryStorage({ [STORAGE_KEY]: '{kein json' });
  assert.deepEqual(new Store(storage).state, emptyState());
});

test('Abgleich des laufenden Dienstes: die jüngere Eingabe gewinnt (Uhrzeit des Geräts)', () => {
  // Nichts Eigenes offen: der Stand im Konto wird übernommen.
  let store = fresh();
  assert.deepEqual(store.reconcileShift({ start: T0, pannen: 2, updatedAt: T0 + MIN }), { action: 'none' });
  assert.deepEqual(store.state.shift, { start: T0, pannen: 2, ...Z, updatedAt: T0 + MIN });
  assert.deepEqual(store.reconcileShift(null), { action: 'none' });
  assert.equal(store.state.shift, null);

  // Eigener Dienstbeginn, im Konto steht noch nichts: hochladen, danach abhaken.
  store = fresh();
  store.startShift(T0);
  const action = store.reconcileShift(null);
  assert.deepEqual(action, { action: 'set', value: { start: T0, pannen: 0, updatedAt: T0 } });
  assert.deepEqual(store.reconcileShift(action.value), { action: 'none' });
  assert.equal(store.state.shiftDirty, false);

  // Derselbe Dienst wurde woanders später geändert: übernehmen.
  store.changePannen(1, T0 + 10 * MIN);
  assert.deepEqual(store.reconcileShift({ start: T0, pannen: 3, updatedAt: T0 + 20 * MIN }), { action: 'none' });
  assert.equal(store.state.shift.pannen, 3);
  // ... oder früher: die eigene Änderung gilt.
  store.changePannen(1, T0 + 30 * MIN);
  assert.equal(store.reconcileShift({ start: T0, pannen: 3, updatedAt: T0 + 20 * MIN }).action, 'set');

  // Hier beendet, im Konto läuft er noch: entfernen.
  store.endShift(T0 + HOUR);
  assert.deepEqual(store.reconcileShift({ start: T0, pannen: 4, updatedAt: T0 + 30 * MIN }), { action: 'remove' });
  assert.deepEqual(store.reconcileShift(null), { action: 'none' });
  assert.equal(store.state.shiftDirty, false);

  // Hier beendet, danach wurde woanders ein neuer Dienst begonnen: den übernehmen.
  store = fresh();
  store.startShift(T0);
  store.endShift(T0 + HOUR);
  assert.deepEqual(store.reconcileShift({ start: T0 + 2 * HOUR, pannen: 0, updatedAt: T0 + 2 * HOUR }), { action: 'none' });
  assert.equal(store.state.shift.start, T0 + 2 * HOUR);
  assert.equal(store.historyList().length, 1, 'der eigene abgeschlossene Dienst bleibt');
});

test('Wird das Dienstende woanders zurückgenommen, läuft der Dienst auch hier wieder', () => {
  const store = fresh();
  store.mergeRemoteHistory({ [String(T0)]: { start: T0, end: T0 + HOUR, pannen: 1 } });
  assert.equal(store.historyList().length, 1);
  store.reconcileShift({ start: T0, pannen: 1, updatedAt: T0 + HOUR + 5000 });
  assert.equal(store.state.shift.start, T0);
  assert.deepEqual(store.state.history, {}, 'läuft wieder – steht nicht mehr als abgeschlossen in der Historie');
  // Der Eintrag in der Sicherung ist noch nicht gelöscht: nicht wieder hereinholen.
  assert.equal(store.mergeRemoteHistory({ [String(T0)]: { start: T0, end: T0 + HOUR, pannen: 1 } }, T0), 0);
  assert.equal(store.state.shift.start, T0);
});

test('Sicherung übernehmen: Fehlendes kommt dazu, Eigenes hat Vorrang, nichts wird gelöscht', () => {
  const store = fresh();
  store.startShift(T0);
  store.endShift(T0 + 2 * HOUR); // noch nicht gesichert
  const added = store.mergeRemoteHistory({
    [String(T0)]: { start: T0, end: T0 + 10 * HOUR, pannen: 0, auto: true },
    [String(T0 - 24 * HOUR)]: { start: T0 - 24 * HOUR, end: T0 - 16 * HOUR, pannen: 3 },
    kaputt: { start: 1, end: 2, pannen: 0 },
  });
  assert.equal(added, 1);
  assert.equal(store.state.history[String(T0)].end, T0 + 2 * HOUR, 'eigener, noch nicht gesicherter Eintrag bleibt');
  assert.equal(store.historyList().length, 2);
  assert.equal(store.mergeRemoteHistory(null), 0);
  assert.equal(store.historyList().length, 2, 'eine leere Sicherung löscht nichts');
});

test('Sicherung übernehmen: Was im Konto fehlt, wird erneut gesichert', () => {
  const store = fresh();
  const remote = {
    [String(T0)]: { start: T0, end: T0 + 8 * HOUR, pannen: 1 },
    [String(T0 + 24 * HOUR)]: { start: T0 + 24 * HOUR, end: T0 + 32 * HOUR, pannen: 0 },
  };
  assert.equal(store.mergeRemoteHistory(remote), 2);
  assert.deepEqual(store.dirtyHistory(), {}, 'frisch geholt: nichts hochzuladen');
  // Das Konto wurde inzwischen gelöscht und neu angelegt: Die Sicherung ist leer.
  assert.equal(store.mergeRemoteHistory(null), 0);
  assert.equal(Object.keys(store.dirtyHistory()).length, 2);
  store.confirmHistory(store.dirtyHistory());
  // Ein einzelner Eintrag fehlt.
  store.mergeRemoteHistory({ [String(T0)]: remote[String(T0)] });
  assert.deepEqual(Object.keys(store.dirtyHistory()), [String(T0 + 24 * HOUR)]);
});

test('Konto gelöscht: beim nächsten Anmelden mit demselben Konto wird wieder alles gesichert', () => {
  const store = fresh();
  store.setUser('anna');
  store.startShift(T0);
  store.endShift(T0 + HOUR);
  store.confirmHistory(store.dirtyHistory());
  store.setAccount({ code: '123456', name: 'Anna' });
  store.forgetUser();
  assert.equal(store.state.account, null);
  store.setUser('anna');
  assert.equal(Object.keys(store.dirtyHistory()).length, 1);
});

test('Sicherung meldet: der hier noch laufende Dienst wurde woanders beendet', () => {
  const store = fresh();
  store.reconcileShift({ start: T0, pannen: 0, updatedAt: T0 });
  assert.equal(store.state.shift.start, T0);
  store.mergeRemoteHistory({ [String(T0)]: { start: T0, end: T0 + 10 * HOUR, pannen: 0, auto: true } });
  assert.equal(store.state.shift, null);
  assert.equal(store.lastFinished().auto, true);
});

test('Anderes Konto angemeldet: alles auf dem Gerät gilt als noch nicht gesichert', () => {
  const store = fresh();
  store.setUser('anna');
  store.startShift(T0);
  store.endShift(T0 + HOUR);
  store.confirmHistory(store.dirtyHistory());
  assert.deepEqual(store.dirtyHistory(), {});
  store.setStatusSince(T0);
  store.setUser('anna');
  assert.deepEqual(store.dirtyHistory(), {}, 'dasselbe Konto: nichts ändert sich');
  store.setUser(null);
  assert.equal(store.state.statusSince, null);
  store.setUser('bernd');
  assert.equal(Object.keys(store.dirtyHistory()).length, 1);
});

test('Einstellungen: was hier gerade geändert wurde, überschreibt das Konto nicht', () => {
  const store = fresh();
  store.applyRemoteSettings(false, 'onDuty');
  assert.equal(store.state.visible, false);
  assert.equal(store.state.notify, 'onDuty');
  store.setVisible(true);
  store.applyRemoteSettings(false, 'off');
  assert.equal(store.state.visible, true, 'eigene, noch nicht übertragene Änderung bleibt');
  assert.equal(store.state.notify, 'off');
  store.confirmSettings(true, null);
  assert.equal(store.state.visibleDirty, false);
});

test('Wartet etwas auf Übertragung?', () => {
  const store = fresh();
  assert.equal(store.hasPending(T0), false);
  store.startShift(T0);
  assert.equal(store.hasPending(T0), true);
  store.reconcileShift({ start: T0, pannen: 0, updatedAt: T0 });
  assert.equal(store.hasPending(T0), false);
  store.setAccount({ code: '123456', name: 'Anna' });
  assert.equal(store.hasPending(T0), true, 'Status für Freunde steht noch aus');
  store.setStatusSince(T0);
  assert.equal(store.hasPending(T0), false);
  store.setVisible(false);
  assert.equal(store.hasPending(T0), true);
});

test('Tagesabschluss am EC-Gerät: 7:45 Std. nach Beginn, nur mit verkaufter Batterie, einmal je Dienst', () => {
  const store = fresh();
  store.startShift(T0);
  assert.equal(store.tick(T0 + 465 * MIN).ecClose, undefined, 'ohne Batterie nichts');
  store.changeCount('batterien', null, 1, T0 + 470 * MIN);
  assert.equal(store.tick(T0 + 470 * MIN).ecClose, 1, 'erste Batterie erst nach 7:45: sofort');
  assert.equal(store.tick(T0 + 471 * MIN).ecClose, undefined, 'nicht zweimal');
  const reopened = new Store(store.storage);
  reopened.changeCount('batterien', null, 1, T0 + 480 * MIN);
  assert.equal(reopened.tick(T0 + 480 * MIN).ecClose, undefined, 'auch nicht nach dem erneuten Öffnen oder mit der zweiten Batterie');

  // nächster Dienst: Batterien schon vorher verkauft – genau 7:45 Std. nach Beginn
  const T1 = T0 + 14 * HOUR;
  reopened.endShift(T0 + 9 * HOUR);
  reopened.startShift(T1);
  reopened.changeCount('batterien', null, 1, T1 + 60 * MIN);
  reopened.changeCount('batterien', null, 1, T1 + 61 * MIN);
  assert.equal(reopened.tick(T1 + 464 * MIN).ecClose, undefined, 'eine Minute vorher noch nicht');
  assert.equal(reopened.tick(T1 + 465 * MIN).ecClose, 2, 'mit der Zahl der Batterien');
  assert.equal(reopened.tick(T1 + 466 * MIN).ecClose, undefined);
});

test('Tagesabschluss: später korrigierter Beginn wiederholt nichts, was schon fällig war', () => {
  const store = fresh();
  store.startShift(T0 + 470 * MIN);
  store.changeCount('batterien', null, 1, T0 + 470 * MIN);
  assert.equal(store.correctStart(T0, T0 + 470 * MIN), null, 'Beginn 7:50 Std. früher');
  assert.equal(store.tick(T0 + 470 * MIN).ecClose, 1, 'jetzt fällig');
  assert.equal(store.correctStart(T0 + 5 * MIN, T0 + 471 * MIN), null, 'noch einmal leicht verschoben');
  assert.equal(store.tick(T0 + 471 * MIN).ecClose, undefined, 'weiter fällig: nicht noch einmal');
});
