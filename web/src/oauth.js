// Bausteine der Google-Anmeldung der Web-App – ohne Browser-Fenster und ohne Firebase, damit sie
// testbar sind. Der Ablauf selbst steht in login.js, die Begründung in docs/FREUNDE-BACKEND.md
// (Abschnitt 3): Es wird ausschließlich der Umfang „openid“ angefragt, und das Token wird
// geprüft, BEVOR es an Firebase geht (Firebase speichert, was darin steht).

const SCOPE = 'openid';

/**
 * Angaben zur Person, die nicht abgefragt werden – und nicht ankommen dürfen: alles, was der
 * Anmelde-Standard (OpenID Connect) über einen Menschen vorsieht, dazu „hd“ (bei Google die
 * Organisation eines Firmenkontos).
 */
export const PERSONAL_CLAIMS = [
  'email', 'name', 'given_name', 'family_name', 'middle_name', 'nickname', 'preferred_username',
  'picture', 'profile', 'website', 'gender', 'birthdate', 'zoneinfo', 'locale', 'phone_number',
  'address', 'hd',
];

function base64Url(bytes) {
  let text = '';
  for (const b of bytes) text += String.fromCharCode(b);
  return btoa(text).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** Zufallswert aus dem sicheren Zufallsgenerator des Browsers. */
export function randomToken(bytes = 16, source = globalThis.crypto) {
  const buffer = new Uint8Array(bytes);
  source.getRandomValues(buffer);
  return base64Url(buffer);
}

/**
 * Was sich die App merkt, bis der Browser von Google zurückkommt:
 * state = Erkennungszeichen dieser Anmeldung, nonce = wird von Google ins Token geschrieben.
 */
export function newRequest(source = globalThis.crypto) {
  return { state: randomToken(16, source), nonce: randomToken(16, source) };
}

/** Adresse der Google-Anmeldeseite für diese Anmeldung. Die Antwort ist nur ein ID-Token. */
export function authorizationUrl(endpoint, clientId, redirectUri, request) {
  const params = new URLSearchParams({
    client_id: clientId,
    redirect_uri: redirectUri,
    response_type: 'id_token',
    scope: SCOPE,
    state: request.state,
    nonce: request.nonce,
    // Immer die Kontoauswahl zeigen: nie stillschweigend irgendein Konto nehmen.
    prompt: 'select_account',
  });
  return endpoint + '?' + params.toString();
}

function sameText(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

/**
 * Wertet den Rücksprung aus. `fragment` ist der Teil der Adresse hinter dem #, `query` der
 * hinter dem Fragezeichen (Google schreibt die Antwort hinter das #; Fehler können auch hinter
 * dem Fragezeichen stehen).
 *   { kind: 'token', idToken }   Anmeldung bei Google abgeschlossen
 *   { kind: 'denied', error }    Google meldet einen Fehler; „access_denied“ = abgebrochen
 *   { kind: 'foreign' }          gehört nicht zur laufenden Anmeldung – ignorieren
 */
export function parseRedirect(fragment, query, expectedState) {
  const clean = (text) => String(text || '').replace(/^[#?]/, '');
  const params = new URLSearchParams(clean(fragment));
  for (const [key, value] of new URLSearchParams(clean(query))) {
    if (!params.has(key)) params.set(key, value);
  }
  const state = params.get('state');
  if (!state || !expectedState || !sameText(state, expectedState)) return { kind: 'foreign' };
  const error = params.get('error');
  if (error) return { kind: 'denied', error: error.slice(0, 60) };
  const idToken = params.get('id_token');
  if (!idToken) return { kind: 'denied', error: 'kein Token' };
  return { kind: 'token', idToken };
}

/** Sieht die Adresse nach einem Rücksprung von Google aus? (Dann darf nichts davon stehen bleiben.) */
export function looksLikeRedirect(fragment, query) {
  return /(^|[#?&])(id_token|access_token|error|state)=/.test(String(fragment || '') + '&' + String(query || ''));
}

/** Inhalt eines ID-Tokens; null, wenn es sich nicht lesen lässt. */
export function claims(idToken) {
  const parts = String(idToken || '').split('.');
  if (parts.length !== 3) return null;
  try {
    const base64 = parts[1].replace(/-/g, '+').replace(/_/g, '/');
    const binary = atob(base64 + '='.repeat((4 - (base64.length % 4)) % 4));
    const bytes = Uint8Array.from(binary, (c) => c.charCodeAt(0));
    const value = JSON.parse(new TextDecoder('utf-8').decode(bytes));
    return value && typeof value === 'object' && !Array.isArray(value) ? value : null;
  } catch (e) {
    return null;
  }
}

const ISSUERS = ['https://accounts.google.com', 'accounts.google.com'];

/**
 * Prüft ein Google-ID-Token, BEVOR es an Firebase geht: ausgestellt von Google für diese App,
 * passend zu dieser Anmeldung (nonce), nicht abgelaufen und ohne jede Angabe zur Person.
 *   { kind: 'ok', subject }
 *   { kind: 'personal', subject, personal }   enthält Angaben zur Person – nicht weitergeben
 *   { kind: 'bad', reason }                   unbrauchbar
 */
export function checkIdToken(idToken, clientId, nonce, nowMs = Date.now()) {
  const data = claims(idToken);
  if (!data) return { kind: 'bad', reason: 'Token unlesbar' };
  if (!ISSUERS.includes(data.iss)) return { kind: 'bad', reason: 'Token nicht von Google' };
  if (data.aud !== clientId) return { kind: 'bad', reason: 'Token für andere App' };
  if (typeof data.nonce !== 'string' || !sameText(data.nonce, nonce)) return { kind: 'bad', reason: 'Token passt nicht zur Anmeldung' };
  if (typeof data.exp !== 'number' || data.exp * 1000 < nowMs - 5 * 60_000) return { kind: 'bad', reason: 'Token abgelaufen' };
  if (typeof data.sub !== 'string' || !data.sub) return { kind: 'bad', reason: 'Token ohne Kennnummer' };
  const personal = PERSONAL_CLAIMS.filter((name) => Object.prototype.hasOwnProperty.call(data, name));
  return personal.length ? { kind: 'personal', subject: data.sub, personal } : { kind: 'ok', subject: data.sub };
}
