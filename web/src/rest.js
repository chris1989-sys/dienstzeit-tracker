// Einzelne Lese- und Schreibzugriffe über die REST-Schnittstelle der Datenbank. Anders als bei
// der Live-Verbindung der Firebase-Bibliothek gelingt oder scheitert hier jeder Aufruf eindeutig –
// genau das braucht der Abgleich (sync.js), der erst nach einer bestätigten Antwort des Servers
// abhakt, was übertragen ist. Dasselbe Vorgehen wie in der Android-App (CloudRest).

export const OK = 'ok';
/** Vom Server abgelehnt – ein neuer Versuch mit denselben Daten hilft nicht. */
export const DENIED = 'denied';
/** Netz oder Server gerade nicht erreichbar – später noch einmal versuchen. */
export const RETRY = 'retry';

/** Platzhalter, den der Server durch seine eigene Uhrzeit ersetzt (nur wo die Regeln das verlangen). */
export const SERVER_TIME = { '.sv': 'timestamp' };

/**
 * @param {object} options
 * @param {(path: string) => string} options.urlFor  Adresse zu einem Pfad (ohne Anmelde-Token)
 * @param {(force: boolean) => Promise<string|null>} options.getToken  Anmelde-Token des Nutzers
 */
export function createRest({ urlFor, getToken, fetchImpl = globalThis.fetch.bind(globalThis), timeoutMs = 15000 }) {
  async function send(method, path, body, token) {
    const base = urlFor(path);
    let url = base + (base.includes('?') ? '&' : '?') + 'auth=' + encodeURIComponent(token);
    if (method !== 'GET') url += '&print=silent';
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const init = { method, signal: controller.signal, cache: 'no-store' };
      if (body !== undefined) {
        init.body = JSON.stringify(body);
        init.headers = { 'Content-Type': 'application/json; charset=utf-8' };
      }
      // Kleine Schreibzugriffe dürfen zu Ende laufen, auch wenn die Seite gerade geschlossen wird.
      if (method !== 'GET' && (!init.body || init.body.length < 30000)) init.keepalive = true;
      const response = await fetchImpl(url, init);
      if (response.status >= 200 && response.status < 300) {
        let data = null;
        if (method === 'GET') {
          try {
            data = await response.json();
          } catch (e) {
            return { outcome: RETRY, data: null };
          }
        }
        return { outcome: OK, data };
      }
      if (response.status === 429 || response.status >= 500) return { outcome: RETRY, data: null };
      return { outcome: DENIED, data: null, status: response.status };
    } catch (e) {
      return { outcome: RETRY, data: null };
    } finally {
      clearTimeout(timer);
    }
  }

  async function request(method, path, body) {
    let result = { outcome: RETRY, data: null };
    // Zweiter Durchlauf nur, falls der Server das Anmelde-Token nicht (mehr) annimmt.
    for (let attempt = 0; attempt < 2; attempt++) {
      let token;
      try {
        token = await getToken(attempt === 1);
      } catch (e) {
        const code = String((e && e.code) || '');
        return { outcome: code.includes('network') || code.includes('timeout') || code.includes('internal') ? RETRY : DENIED, data: null };
      }
      if (!token) return { outcome: DENIED, data: null };
      result = await send(method, path, body, token);
      if (result.outcome !== DENIED || (result.status !== 401 && result.status !== 403)) break;
    }
    return result;
  }

  return {
    get: (path) => request('GET', path, undefined),
    put: (path, value) => request('PUT', path, value),
    /** Mehrere Stellen unterhalb von `path` in einem Schritt (alles oder nichts). */
    patch: (path, changes) => request('PATCH', path, changes),
    remove: (path) => request('DELETE', path, undefined),
  };
}
