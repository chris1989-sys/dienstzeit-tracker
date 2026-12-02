// Anmeldung mit Google in der Web-App (Ablauf). Die Bausteine und ihre Tests: oauth.js.
//
// Abgefragt wird ausschließlich der Umfang „openid“. Die Seite springt zu Googles Anmeldeseite
// und von dort zurück zur Adresse <Web-App>/__/auth/handler – das ist die Rücksprung-Adresse, die
// für den Web-Zugang des Firebase-Projekts bei Google hinterlegt ist. Ausgeliefert wird sie vom
// eigenen Service Worker (sw.js): Er beantwortet jeden Seitenaufruf mit der App selbst. Die App
// liest das Token aus der Adresse, entfernt es dort sofort, prüft es (nur für diese App, passend
// zu dieser Anmeldung, ohne jede Angabe zur Person) und gibt es erst dann an Firebase.
//
// Hinweis-Codes für Rückmeldungen (stehen in der Fehlermeldung):
//   G0  Browser kann die Rücksprung-Seite nicht ausliefern (kein Service Worker)
//   G1  Google meldet einen Fehler
//   G2  Rücksprung passt nicht zu einer hier begonnenen Anmeldung (oder ist zu alt)
//   G4  Token unbrauchbar oder enthält Angaben zur Person
//   G5  Firebase nimmt das Token nicht an
import {
  GoogleAuthProvider, signInWithCredential, reauthenticateWithCredential, signInWithCustomToken,
} from '@firebase/auth';
import { auth } from './cloud.js';
import { GOOGLE_CLIENT_ID, GOOGLE_AUTHORIZE, REDIRECT_PATH, DEV } from './config.js';
import { newRequest, authorizationUrl, parseRedirect, looksLikeRedirect, checkIdToken } from './oauth.js';

const PENDING_KEY = 'dz.login.v1';
/** So lange darf zwischen dem Absprung zu Google und dem Rücksprung liegen. */
const PENDING_MAX_MS = 15 * 60_000;

export class LoginError extends Error {
  constructor(code, detail, kind = 'failed') {
    super(code + (detail ? ' ' + detail : ''));
    this.code = code;
    /** 'failed' | 'cancelled' | 'network' | 'mismatch' */
    this.kind = kind;
  }
}

function withTimeout(promise, ms) {
  return Promise.race([promise, new Promise((resolve) => setTimeout(() => resolve(null), ms))]);
}

/** Wartet, bis der Service Worker diese Seite steuert (erst dann kann er den Rücksprung ausliefern). */
async function serviceWorkerReady() {
  if (!('serviceWorker' in navigator)) return false;
  const registration = await withTimeout(navigator.serviceWorker.ready, 10_000);
  if (!registration) return false;
  if (navigator.serviceWorker.controller) return true;
  await withTimeout(new Promise((resolve) => {
    navigator.serviceWorker.addEventListener('controllerchange', resolve, { once: true });
  }), 4_000);
  return !!navigator.serviceWorker.controller;
}

/**
 * Startet die Anmeldung: merkt sich die Erkennungszeichen und verlässt die Seite Richtung Google.
 * `purpose`: 'signin' (anmelden) oder 'delete' (Identität bestätigen, danach Konto löschen).
 */
export async function startLogin(purpose = 'signin') {
  if (!navigator.onLine) throw new LoginError('', '', 'network');
  if (!(await serviceWorkerReady())) throw new LoginError('G0', 'Service Worker nicht bereit');
  const request = newRequest();
  try {
    localStorage.setItem(PENDING_KEY, JSON.stringify({ ...request, purpose, at: Date.now() }));
  } catch (e) {
    throw new LoginError('G0', 'Speicher des Browsers gesperrt');
  }
  const endpoint = DEV ? DEV.authorize : GOOGLE_AUTHORIZE;
  location.assign(authorizationUrl(endpoint, GOOGLE_CLIENT_ID, location.origin + REDIRECT_PATH, request));
}

function takePending() {
  let pending = null;
  try {
    pending = JSON.parse(localStorage.getItem(PENDING_KEY) || 'null');
    localStorage.removeItem(PENDING_KEY);
  } catch (e) {
    pending = null;
  }
  if (!pending || typeof pending.state !== 'string' || typeof pending.nonce !== 'string') return null;
  if (typeof pending.at !== 'number' || Date.now() - pending.at > PENDING_MAX_MS) return null;
  return pending;
}

/** Wurde eine Anmeldung begonnen, von der noch kein Rücksprung kam? (Dann einfach vergessen.) */
export function forgetPending() {
  try {
    localStorage.removeItem(PENDING_KEY);
  } catch (e) {
    // nichts zu tun
  }
}

/**
 * Beim Laden der Seite aufrufen. Ist die Seite der Rücksprung von Google, wird die Anmeldung
 * abgeschlossen. Ergebnis:
 *   null                              kein Rücksprung – ganz normaler Start
 *   { purpose, uid }                  angemeldet bzw. Identität bestätigt
 * Wirft LoginError (kind 'cancelled' = im Browser abgebrochen, keine Meldung nötig).
 */
export async function completeLogin() {
  const fragment = location.hash;
  const query = location.search;
  const onReturnPath = location.pathname === REDIRECT_PATH;
  if (!onReturnPath && !looksLikeRedirect(fragment, query)) return null;

  // Zuerst die Adresse säubern: Das Token soll weder in der Adresszeile noch im Verlauf stehen.
  history.replaceState(null, '', '/');
  if (!looksLikeRedirect(fragment, query)) {
    forgetPending();
    return null; // Rücksprung-Adresse ohne Angaben aufgerufen
  }
  const pending = takePending();
  if (!pending) throw new LoginError('G2', 'keine offene Anmeldung');
  const redirect = parseRedirect(fragment, query, pending.state);
  if (redirect.kind === 'foreign') throw new LoginError('G2', 'fremder Rücksprung');
  if (redirect.kind === 'denied') {
    if (redirect.error === 'access_denied') throw new LoginError('', '', 'cancelled');
    throw new LoginError('G1', redirect.error);
  }

  const check = checkIdToken(redirect.idToken, GOOGLE_CLIENT_ID, pending.nonce);
  if (check.kind === 'bad') throw new LoginError('G4', check.reason);
  if (check.kind === 'personal') {
    // Nur die Namen der Felder nennen, nie ihren Inhalt.
    throw new LoginError('G4', 'Token mit Angaben zur Person: ' + check.personal.join(', '));
  }

  const credential = GoogleAuthProvider.credential(redirect.idToken);
  try {
    if (pending.purpose === 'delete') {
      await auth.authStateReady(); // die gespeicherte Anmeldung ist beim Laden der Seite noch nicht gelesen
      const user = auth.currentUser;
      if (!user) throw new LoginError('G2', 'nicht mehr angemeldet');
      await reauthenticateWithCredential(user, credential);
      return { purpose: 'delete', uid: user.uid };
    }
    const result = await signInWithCredential(auth, credential);
    return { purpose: 'signin', uid: result.user.uid };
  } catch (e) {
    if (e instanceof LoginError) throw e;
    const code = String((e && e.code) || '');
    if (code === 'auth/network-request-failed') throw new LoginError('', '', 'network');
    if (code === 'auth/user-mismatch') throw new LoginError('', '', 'mismatch');
    throw new LoginError('G5', code || String((e && e.message) || '').slice(0, 80));
  }
}

/** Nur im Test-Bau: Anmeldung mit einem Token der Testumgebung (ohne Google). */
export async function devSignIn(customToken) {
  if (!DEV) throw new Error('nur im Test-Bau');
  const result = await signInWithCustomToken(auth, customToken);
  return result.user.uid;
}
