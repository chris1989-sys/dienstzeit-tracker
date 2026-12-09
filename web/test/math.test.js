import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  MINUTE_MS, percent, barFraction, isOvertime, formatDuration, evaluate, isRunning,
  formatTime, formatDate, formatShortDate, isSameDay, ecCloseDue, ecCloseText, EC_CLOSE_MS,
} from '../src/shiftmath.js';
import {
  isValidCode, randomCode, normalizeCode, formatCode, cleanName, isValidName, isOnDuty,
  desiredStatus, sortForDisplay, notifyMode, dutyOutlook, dutyOutlookText,
} from '../src/friendsmath.js';

const min = (n) => n * MINUTE_MS;

test('Prozent: 480 Minuten sind 100 %, darüber geht es weiter', () => {
  assert.equal(percent(0), 0);
  assert.equal(percent(min(240)), 50);
  assert.equal(percent(min(479)), 99);
  assert.equal(percent(min(480)), 100);
  assert.equal(percent(min(540)), 112);
  assert.equal(percent(min(600)), 125);
  assert.equal(percent(-5), 0);
});

test('Balken bleibt bei 100 % stehen und wechselt dort die Farbe', () => {
  assert.equal(barFraction(min(240)), 0.5);
  assert.equal(barFraction(min(600)), 1);
  assert.equal(isOvertime(min(479)), false);
  assert.equal(isOvertime(min(480)), true);
});

test('Dauer als Stunden:Minuten', () => {
  assert.equal(formatDuration(0), '0:00');
  assert.equal(formatDuration(min(65)), '1:05');
  assert.equal(formatDuration(min(485) + 59_000), '8:05');
  assert.equal(formatDuration(min(600)), '10:00');
});

test('Hinweise: Halbzeit bei 240, letzte Stunde bei 420, zweite Pause bei 525, automatisches Ende bei 645 Minuten', () => {
  const none = {
    autoEnd: false, markHalf: false, sendHalf: false, markLastHour: false, sendLastHour: false,
    markSecondBreak: false, sendSecondBreak: false,
  };
  assert.deepEqual(evaluate(min(239), false, false), none);
  assert.equal(evaluate(min(240), false, false).sendHalf, true);
  assert.equal(evaluate(min(240), true, false).sendHalf, false);
  assert.equal(evaluate(min(420), true, false).sendLastHour, true);
  // Veraltet: nur abhaken, nicht mehr zeigen.
  assert.deepEqual(evaluate(min(430), false, false), { ...none, markHalf: true, markLastHour: true, sendLastHour: true });
  assert.deepEqual(evaluate(min(481), false, false), { ...none, markHalf: true, markLastHour: true });
  // Zweite Pause: 8:45 Stunden nach Dienstbeginn; ab 9:30 Stunden käme die Erinnerung zu spät.
  assert.deepEqual(evaluate(min(524), true, true, false), none);
  assert.deepEqual(evaluate(min(525), true, true, false), { ...none, markSecondBreak: true, sendSecondBreak: true });
  assert.deepEqual(evaluate(min(540), true, true, true), none);
  assert.deepEqual(evaluate(min(569), true, true, false), { ...none, markSecondBreak: true, sendSecondBreak: true });
  assert.deepEqual(evaluate(min(570), true, true, false), { ...none, markSecondBreak: true });
  // Automatisches Ende: 10 Stunden Arbeitszeit + 45 Minuten Pause = 10:45 Stunden nach Beginn.
  assert.equal(evaluate(min(600), true, true, true).autoEnd, false);
  assert.equal(evaluate(min(644), true, true, true).autoEnd, false);
  assert.equal(evaluate(min(645), true, true, true).autoEnd, true);
});

test('Datum und Uhrzeit in deutscher Schreibweise', () => {
  const t = new Date(2026, 10, 30, 6, 5).getTime();
  assert.equal(formatTime(t), '06:05');
  assert.equal(formatDate(t), 'Mo., 30.11.2026');
  assert.equal(formatShortDate(t), '30.11.');
  assert.equal(isSameDay(t, new Date(2026, 10, 30, 23, 59).getTime()), true);
  assert.equal(isSameDay(t, new Date(2026, 11, 1, 0, 0).getTime()), false);
});

test('Freunde im Dienst: voraussichtliches Ende und Restzeit, danach Überstunden', () => {
  const since = new Date(2026, 11, 3, 6, 10, 42).getTime(); // 06:10:42 Uhr
  const at = (h, m, s = 0) => new Date(2026, 11, 3, h, m, s).getTime();
  const plain = (text) => text.replace(/\u00a0/g, ' ');
  assert.equal(plain(dutyOutlookText(since, at(10, 50))), 'Voraussichtlich bis 14:10 Uhr (noch 3:20 Std.)');
  // Gerechnet wird mit den angezeigten Minuten: 10:50:59 Uhr zeigt dieselbe Restzeit wie 10:50:00 Uhr.
  assert.equal(plain(dutyOutlookText(since, at(10, 50, 59))), 'Voraussichtlich bis 14:10 Uhr (noch 3:20 Std.)');
  assert.equal(plain(dutyOutlookText(since, at(6, 10, 50))), 'Voraussichtlich bis 14:10 Uhr (noch 8:00 Std.)');
  assert.equal(plain(dutyOutlookText(since, at(14, 9, 30))), 'Voraussichtlich bis 14:10 Uhr (noch 0:01 Std.)');
  assert.equal(plain(dutyOutlookText(since, at(14, 10, 5))), 'Überstunden seit 14:10 Uhr (bisher 0:00 Std.)');
  assert.equal(plain(dutyOutlookText(since, at(15, 35))), 'Überstunden seit 14:10 Uhr (bisher 1:25 Std.)');
  assert.deepEqual(dutyOutlook(since, at(10, 50)), { end: since + min(480), overtime: false, minutes: 200 });
  // Umbruch nur vor der Klammer: innerhalb von Uhrzeit und Restzeit stehen geschützte Leerzeichen.
  assert.equal(dutyOutlookText(since, at(10, 50)), 'Voraussichtlich bis 14:10\u00a0Uhr (noch\u00a03:20\u00a0Std.)');
});

test('Im Dienst ist, wer vor weniger als 10:45 Stunden begonnen hat', () => {
  const now = 1_800_000_000_000;
  assert.equal(isRunning(now - min(600), now), true);
  assert.equal(isRunning(now - min(644), now), true);
  assert.equal(isRunning(now - min(645), now), false);
  assert.equal(isRunning(now + min(14), now), true, 'Uhren dürfen etwas abweichen');
  assert.equal(isRunning(now + min(44), now), true, 'aufgerundeter Dienstbeginn (30 Minuten) plus Uhren-Toleranz');
  assert.equal(isRunning(now + min(46), now), false);
  assert.equal(isRunning(null, now), false);
  assert.equal(isOnDuty(now - min(5), now), true);
});

test('Freundescode: sechs Ziffern ohne führende Null', () => {
  assert.equal(isValidCode('123456'), true);
  assert.equal(isValidCode('012345'), false);
  assert.equal(isValidCode('12345'), false);
  assert.equal(isValidCode(123456), false);
  assert.equal(normalizeCode(' 123-456 '), '123456');
  assert.equal(formatCode('123456'), '123 456');
  for (let i = 0; i < 200; i++) assert.equal(isValidCode(randomCode()), true);
  assert.equal(randomCode(() => 0), '100000');
  assert.equal(randomCode(() => 0.999999), '999999');
});

test('Anzeigename: aufgeräumt, höchstens 30 Zeichen', () => {
  assert.equal(cleanName('  Anna   Maria '), 'Anna Maria');
  assert.equal(cleanName('x'.repeat(40)).length, 30);
  assert.equal(isValidName('Anna'), true);
  assert.equal(isValidName(''), false);
  assert.equal(isValidName('x'.repeat(31)), false);
});

test('Status für Freunde nur im Dienst UND sichtbar', () => {
  const now = 1_800_000_000_000;
  assert.equal(desiredStatus(true, now - min(30), now), now - min(30));
  assert.equal(desiredStatus(false, now - min(30), now), null);
  assert.equal(desiredStatus(true, null, now), null);
  assert.equal(desiredStatus(true, now - min(601), now), now - min(601), '10 Stunden nach Beginn läuft der Dienst noch');
  assert.equal(desiredStatus(true, now - min(646), now), null);
});

test('Freundesliste: wer im Dienst ist zuerst, sonst nach Namen', () => {
  const now = 1_800_000_000_000;
  const sorted = sortForDisplay([
    { uid: '1', name: 'Zoe', since: null },
    { uid: '2', name: 'bernd', since: now - min(30) },
    { uid: '3', name: 'Anna', since: null },
    { uid: '4', name: 'Chris', since: now - min(90) },
    { uid: '5', name: 'Alt', since: now - min(700) },
  ], now);
  assert.deepEqual(sorted.map((f) => f.name), ['Chris', 'bernd', 'Alt', 'Anna', 'Zoe']);
});

test('Benachrichtigungs-Einstellung: Unbekanntes wird zu „immer“', () => {
  assert.equal(notifyMode('onDuty'), 'onDuty');
  assert.equal(notifyMode('off'), 'off');
  assert.equal(notifyMode('quatsch'), 'always');
  assert.equal(notifyMode(undefined), 'always');
});

test('Tagesabschluss am EC-Gerät: ab 7:30 Std., nur mit Batterie, bis zum automatischen Ende', () => {
  assert.equal(EC_CLOSE_MS, min(450));
  assert.equal(ecCloseDue(min(449), 1, false), false);
  assert.equal(ecCloseDue(min(450), 1, false), true);
  assert.equal(ecCloseDue(min(465), 0, false), false, 'ohne Batterie nie');
  assert.equal(ecCloseDue(min(500), 3, true), false, 'schon gemeldet');
  assert.equal(ecCloseDue(min(644), 1, false), true, 'kurz vor dem automatischen Dienstende noch');
  assert.equal(ecCloseDue(min(645), 1, false), false);
  assert.equal(ecCloseText(1), 'Heute wurde eine Batterie verkauft – denk an den Tagesabschluss am EC-Gerät.');
  assert.equal(ecCloseText(3), 'Heute wurden 3 Batterien verkauft – denk an den Tagesabschluss am EC-Gerät.');
});
