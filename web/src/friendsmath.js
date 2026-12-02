// Reine Regeln der Funktion „Freunde im Dienst“ – ohne Browser und ohne Firebase, damit sie
// testbar sind. Dieselben Regeln wie in der Android-App (friends/FriendsMath.kt).
import { isRunning } from './shiftmath.js';

export const NAME_MAX = 30;

export const NOTIFY_MODES = ['always', 'onDuty', 'off'];

export function notifyMode(key) {
  return NOTIFY_MODES.includes(key) ? key : 'always';
}

const CODE_PATTERN = /^[1-9][0-9]{5}$/;

/** Freundescode: sechs Ziffern, keine führende Null. */
export function isValidCode(code) {
  return typeof code === 'string' && CODE_PATTERN.test(code);
}

export function randomCode(random = Math.random) {
  return String(100000 + Math.floor(random() * 900000));
}

/** Eingabe aufräumen: nur Ziffern behalten („123 456“ oder „123-456“ werden zu „123456“). */
export function normalizeCode(input) {
  return String(input || '').replace(/[^0-9]/g, '');
}

/** „123456“ → „123 456“ (besser lesbar und diktierbar). */
export function formatCode(code) {
  return typeof code === 'string' && code.length === 6 ? code.slice(0, 3) + ' ' + code.slice(3) : String(code || '');
}

/** Anzeigename aufräumen: Leerraum außen weg, innen zusammenfassen, höchstens 30 Zeichen. */
export function cleanName(input) {
  return String(input || '').trim().replace(/\s+/g, ' ').slice(0, NAME_MAX).trim();
}

export function isValidName(name) {
  return typeof name === 'string' && name.length > 0 && name.length <= NAME_MAX;
}

/** Ist jemand mit Dienstbeginn `since` jetzt im Dienst? */
export function isOnDuty(since, now) {
  return isRunning(since, now);
}

/**
 * Was soll für mich unter /status stehen? Dienstbeginn der laufenden Schicht, wenn ich im
 * Dienst UND für Freunde sichtbar bin – sonst nichts (null = Eintrag entfernen).
 */
export function desiredStatus(visible, activeShiftStart, now) {
  if (!visible || activeShiftStart == null) return null;
  return isOnDuty(activeShiftStart, now) ? activeShiftStart : null;
}

/**
 * Freunde für die Anzeige ordnen: wer im Dienst ist zuerst (wer am längsten im Dienst ist ganz
 * oben), danach alle anderen nach Namen.
 */
export function sortForDisplay(friends, now) {
  const rank = (f) => (isOnDuty(f.since, now) ? 0 : 1);
  return [...friends].sort((a, b) => {
    const ra = rank(a);
    const rb = rank(b);
    if (ra !== rb) return ra - rb;
    if (ra === 0 && a.since !== b.since) return a.since - b.since;
    return String(a.name || '').toLowerCase().localeCompare(String(b.name || '').toLowerCase(), 'de');
  });
}
