// Reine Rechenregeln der Schicht – ohne Browser und ohne Firebase, damit sie einfach testbar
// sind. Dieselben Regeln wie in der Android-App (core/ShiftMath.kt) und im Push-Dienst.

export const MINUTE_MS = 60_000;
export const HOUR_MS = 60 * MINUTE_MS;

/** 100 % = 8 Stunden (die 30 Minuten Pause sind darin schon enthalten). */
export const TARGET_MS = 480 * MINUTE_MS;
/** Hinweis „Die Hälfte hast du geschafft“. */
export const HALF_MS = 240 * MINUTE_MS;
/** Hinweis „Nur noch 1 Stunde“. */
export const LAST_HOUR_MS = 420 * MINUTE_MS;
/** Automatisches Dienstende nach 10 Stunden. */
export const AUTO_END_MS = 600 * MINUTE_MS;
/** Toleranz zwischen der Uhr des Geräts und der des Servers. */
export const CLOCK_SKEW_MS = 15 * MINUTE_MS;
export const PANNEN_MAX = 999;

export function elapsedMs(start, now) {
  return Math.max(0, now - start);
}

/** Prozent von 8 Stunden, abgerundet. Darf über 100 gehen (Überstunden). */
export function percent(elapsed) {
  return Math.floor((Math.max(0, elapsed) * 100) / TARGET_MS);
}

/** Füllstand des Balkens: 0..1, bleibt bei 100 % stehen. */
export function barFraction(elapsed) {
  return Math.min(1, Math.max(0, elapsed / TARGET_MS));
}

/** Ab 100 % wechselt der Balken die Farbe. */
export function isOvertime(elapsed) {
  return elapsed >= TARGET_MS;
}

/** Dauer als „8:05“ (Stunden:Minuten). */
export function formatDuration(ms) {
  const totalMin = Math.floor(Math.max(0, ms) / MINUTE_MS);
  return Math.floor(totalMin / 60) + ':' + String(totalMin % 60).padStart(2, '0');
}

/**
 * Entscheidet, was bei `elapsed` seit Dienstbeginn zu tun ist. „mark“ = Schwelle ist erreicht
 * und wird abgehakt, „send“ = der Hinweis wird auch wirklich gezeigt. Veraltete Hinweise (Seite
 * war lange zu) werden nur abgehakt: „Halbzeit“ nicht mehr ab 420 Minuten, „Nur noch 1 Stunde“
 * nicht mehr ab 100 %.
 */
export function evaluate(elapsed, notifiedHalf, notifiedLastHour) {
  if (elapsed >= AUTO_END_MS) {
    return { autoEnd: true, markHalf: false, sendHalf: false, markLastHour: false, sendLastHour: false };
  }
  const markHalf = !notifiedHalf && elapsed >= HALF_MS;
  const markLastHour = !notifiedLastHour && elapsed >= LAST_HOUR_MS;
  return {
    autoEnd: false,
    markHalf,
    sendHalf: markHalf && elapsed < LAST_HOUR_MS,
    markLastHour,
    sendLastHour: markLastHour && elapsed < TARGET_MS,
  };
}

/** Läuft ein Dienst mit Beginn `start` jetzt noch? (Nach 10 Stunden gilt er als beendet.) */
export function isRunning(start, now) {
  return typeof start === 'number' && start > now - AUTO_END_MS && start <= now + CLOCK_SKEW_MS;
}

// ------------------------------------------------------------------ Datum und Uhrzeit

const two = (n) => String(n).padStart(2, '0');
const WEEKDAYS = ['So.', 'Mo.', 'Di.', 'Mi.', 'Do.', 'Fr.', 'Sa.'];

/** „06:00“ */
export function formatTime(ms) {
  const d = new Date(ms);
  return two(d.getHours()) + ':' + two(d.getMinutes());
}

/** „Mo., 30.11.2026“ */
export function formatDate(ms) {
  const d = new Date(ms);
  return WEEKDAYS[d.getDay()] + ', ' + two(d.getDate()) + '.' + two(d.getMonth() + 1) + '.' + d.getFullYear();
}

/** „30.11.“ */
export function formatShortDate(ms) {
  const d = new Date(ms);
  return two(d.getDate()) + '.' + two(d.getMonth() + 1) + '.';
}

export function isSameDay(a, b) {
  const x = new Date(a);
  const y = new Date(b);
  return x.getFullYear() === y.getFullYear() && x.getMonth() === y.getMonth() && x.getDate() === y.getDate();
}
