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
/** Erinnerung an die zweite Pause: 8:45 Stunden nach Dienstbeginn. */
export const SECOND_BREAK_MS = 525 * MINUTE_MS;
/** Danach käme sie zu spät: 9 Stunden Arbeitszeit sind 9:30 Stunden nach Dienstbeginn erreicht. */
export const SECOND_BREAK_UNTIL_MS = 570 * MINUTE_MS;
/** 7:30 Stunden nach Dienstbeginn: Erinnerung an den Tagesabschluss am EC-Gerät. */
export const EC_CLOSE_MS = 450 * MINUTE_MS;
export const EC_CLOSE_TITLE = 'Tagesabschluss am EC-Gerät';

/** Text der Erinnerung an den Tagesabschluss (n = verkaufte Batterien). */
export function ecCloseText(n) {
  return n === 1
    ? 'Heute wurde eine Batterie verkauft – denk an den Tagesabschluss am EC-Gerät.'
    : 'Heute wurden ' + n + ' Batterien verkauft – denk an den Tagesabschluss am EC-Gerät.';
}

/**
 * Erinnerung an den Tagesabschluss am EC-Gerät: ab 7:30 Stunden nach Dienstbeginn, aber nur, wenn
 * in diesem Dienst eine Batterie verkauft wurde – wird die erste Batterie erst später gezählt,
 * kommt sie sofort. Einmal je Dienst (wie in der Android-App, ShiftMath.ecCloseDue).
 */
export function ecCloseDue(elapsed, batterien, notified) {
  return !notified && batterien > 0 && elapsed >= EC_CLOSE_MS && elapsed < AUTO_END_MS;
}
/**
 * Automatisches Dienstende nach 10 Stunden Arbeitszeit. Gezählt wird ab Dienstbeginn, also samt
 * Pausen (30 Minuten bis 9 Stunden Arbeitszeit, 45 Minuten darüber): 10:00 + 0:45 = 10:45 Stunden.
 */
export const AUTO_END_MS = 645 * MINUTE_MS;
/** Toleranz zwischen der Uhr des Geräts und der des Servers. */
export const CLOCK_SKEW_MS = 15 * MINUTE_MS;
/**
 * Den Dienstbeginn kann man beim Start auf die nächstgelegene volle Stunde runden – er liegt dann
 * bis zu 30 Minuten in der Zukunft (09:30 Uhr wird 10:00 Uhr).
 */
export const START_FUTURE_MS = 30 * MINUTE_MS;
/** So weit zurück lässt sich der Dienstbeginn höchstens legen – sonst wäre der Dienst schon vorbei. */
export const START_PAST_MS = AUTO_END_MS - MINUTE_MS;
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
 * nicht mehr ab 100 %, die zweite Pause nicht mehr ab 9:30 Stunden.
 */
export function evaluate(elapsed, notifiedHalf, notifiedLastHour, notifiedSecondBreak = false) {
  if (elapsed >= AUTO_END_MS) {
    return {
      autoEnd: true, markHalf: false, sendHalf: false, markLastHour: false, sendLastHour: false,
      markSecondBreak: false, sendSecondBreak: false,
    };
  }
  const markHalf = !notifiedHalf && elapsed >= HALF_MS;
  const markLastHour = !notifiedLastHour && elapsed >= LAST_HOUR_MS;
  const markSecondBreak = !notifiedSecondBreak && elapsed >= SECOND_BREAK_MS;
  return {
    autoEnd: false,
    markHalf,
    sendHalf: markHalf && elapsed < LAST_HOUR_MS,
    markLastHour,
    sendLastHour: markLastHour && elapsed < TARGET_MS,
    markSecondBreak,
    sendSecondBreak: markSecondBreak && elapsed < SECOND_BREAK_UNTIL_MS,
  };
}

/**
 * Läuft ein Dienst mit Beginn `start` jetzt noch? (10:45 Stunden nach Beginn gilt er als beendet.)
 * Ein aufgerundeter Beginn darf noch bevorstehen.
 */
export function isRunning(start, now) {
  return typeof start === 'number' && start > now - AUTO_END_MS && start <= now + START_FUTURE_MS + CLOCK_SKEW_MS;
}

// ------------------------------------------------------------------ Dienstbeginn korrigieren

export function floorMinute(ms) {
  return Math.floor(ms / MINUTE_MS) * MINUTE_MS;
}

/** Nächstgelegene volle Stunde (Ortszeit): 09:30 bis 10:29 Uhr wird 10:00 Uhr. */
export function roundToHour(t) {
  const d = new Date(floorMinute(t));
  d.setMinutes(d.getMinutes() >= 30 ? 60 : 0, 0, 0);
  return d.getTime();
}

/**
 * Die Schnellauswahl zum Dienstbeginn `t`: zuerst die nächstgelegene volle Stunde, dann genau so.
 * Liegt `t` schon auf der vollen Stunde, gibt es nur „genau so“.
 */
export function startChoices(t) {
  const hour = roundToHour(t);
  const exact = { kind: 'exact', time: t };
  return hour === floorMinute(t) ? [exact] : [{ kind: 'hour', time: hour }, exact];
}

/**
 * Uhrzeit der freien Eingabe → Zeitpunkt: der Tag (gestern, heute, morgen), an dem diese Uhrzeit
 * `now` am nächsten liegt. So wird nach Mitternacht aus „22:00“ der Abend davor.
 */
export function resolveClock(hours, minutes, now) {
  let best = null;
  for (const offset of [-1, 0, 1]) {
    const d = new Date(now);
    d.setDate(d.getDate() + offset);
    d.setHours(hours, minutes, 0, 0);
    const t = d.getTime();
    if (best === null || Math.abs(t - now) < Math.abs(best - now)) best = t;
  }
  return best;
}

/** „06:30“ → { hours: 6, minutes: 30 } oder null. */
export function parseClock(text) {
  const m = /^\s*([01]?\d|2[0-3])[:.]([0-5]\d)\s*$/.exec(String(text || ''));
  return m ? { hours: Number(m[1]), minutes: Number(m[2]) } : null;
}

/**
 * Könnte ein beendeter Dienst mit Beginn `start` noch weiterlaufen? Nur wenn er nicht
 * automatisch beendet wurde und seit seinem Beginn weniger als 10:45 Stunden vergangen sind.
 * Dann fragt die App beim nächsten Dienstbeginn, ob er zum vorherigen Dienst gehört.
 */
export function canContinue(start, autoEnded, now) {
  return !autoEnded && now - start < AUTO_END_MS;
}

/**
 * Darf `start` der Dienstbeginn sein? null = ja, sonst der Grund:
 *  'zukunft'          mehr als 30 Minuten nach jetzt
 *  'zu-frueh'         so lange her, dass der Dienst schon automatisch beendet wäre
 *  'ueberschneidung'  vor dem Ende des letzten Dienstes
 */
export function checkStart(start, now, previousEnd = null) {
  if (start > now + START_FUTURE_MS) return 'zukunft';
  if (start < now - START_PAST_MS) return 'zu-frueh';
  if (typeof previousEnd === 'number' && start < previousEnd) return 'ueberschneidung';
  return null;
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
