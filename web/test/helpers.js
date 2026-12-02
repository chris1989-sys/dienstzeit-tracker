// Hilfen für die Tests: ein Speicher wie localStorage und eine nachgebaute Datenbank, die sich
// wie die REST-Schnittstelle verhält (samt „kein Netz“ und „vom Server abgelehnt“).
import { Store } from '../src/store.js';
import { Sync } from '../src/sync.js';

export function memoryStorage(initial = {}) {
  const data = new Map(Object.entries(initial));
  return {
    getItem: (key) => (data.has(key) ? data.get(key) : null),
    setItem: (key, value) => data.set(key, String(value)),
    removeItem: (key) => data.delete(key),
    dump: () => Object.fromEntries(data),
  };
}

const parts = (path) => String(path).split('/').filter(Boolean);

export function fakeBackend() {
  const backend = {
    data: {},
    online: true,
    /** (method, path, value) => true, wenn der Server ablehnen soll */
    deny: null,
    serverNow: 0,
    log: [],
    read(path) {
      let node = backend.data;
      for (const part of parts(path)) {
        if (node === null || typeof node !== 'object' || !(part in node)) return null;
        node = node[part];
      }
      return node === undefined ? null : JSON.parse(JSON.stringify(node));
    },
    write(path, value) {
      const keys = parts(path);
      const resolved = resolve(value);
      if (keys.length === 0) {
        backend.data = resolved === null ? {} : resolved;
        return;
      }
      const trail = [backend.data];
      for (const part of keys.slice(0, -1)) {
        const node = trail[trail.length - 1];
        if (node[part] === null || typeof node[part] !== 'object') node[part] = {};
        trail.push(node[part]);
      }
      const last = keys[keys.length - 1];
      if (resolved === null) delete trail[trail.length - 1][last];
      else trail[trail.length - 1][last] = resolved;
      // leere Zweige gibt es in der Datenbank nicht
      for (let i = keys.length - 2; i >= 0; i--) {
        if (Object.keys(trail[i + 1]).length === 0) delete trail[i][keys[i]];
      }
    },
    rest() {
      const call = async (method, path, value) => {
        backend.log.push(method + ' ' + path);
        await Promise.resolve();
        if (!backend.online) return { outcome: 'retry', data: null };
        if (backend.deny && backend.deny(method, path, value)) return { outcome: 'denied', data: null, status: 401 };
        if (method === 'GET') return { outcome: 'ok', data: backend.read(path) };
        if (method === 'PUT') backend.write(path, value);
        if (method === 'DELETE') backend.write(path, null);
        if (method === 'PATCH') {
          for (const [key, child] of Object.entries(value)) backend.write(path + '/' + key, child);
        }
        return { outcome: 'ok', data: null };
      };
      return {
        get: (path) => call('GET', path),
        put: (path, value) => call('PUT', path, value),
        patch: (path, value) => call('PATCH', path, value),
        remove: (path) => call('DELETE', path),
      };
    },
  };

  function resolve(value) {
    if (value === null || value === undefined) return null;
    if (typeof value !== 'object') return value;
    if (value['.sv'] === 'timestamp') return backend.serverNow;
    const out = {};
    for (const [key, child] of Object.entries(value)) {
      const resolved = resolve(child);
      if (resolved !== null) out[key] = resolved;
    }
    return Object.keys(out).length ? out : null;
  }

  return backend;
}

/** Zeitgeber, die nicht von selbst ablaufen – die Tests stoßen den Abgleich selbst an. */
export function manualTimers() {
  const pending = new Map();
  let next = 1;
  return {
    setTimeout(fn, ms) {
      const id = next++;
      pending.set(id, { fn, ms });
      return id;
    },
    clearTimeout(id) {
      pending.delete(id);
    },
    count: () => pending.size,
    delays: () => [...pending.values()].map((entry) => entry.ms),
    async runAll() {
      const entries = [...pending.values()];
      pending.clear();
      for (const entry of entries) await entry.fn();
    },
  };
}

/** Ein „Gerät“: eigener Speicher, eigener Abgleich, gemeinsame Datenbank. */
export function device(backend, { storage = memoryStorage(), clock = { now: 0 }, push = null } = {}) {
  const store = new Store(storage);
  const timers = manualTimers();
  const sync = new Sync({ store, rest: backend.rest(), now: () => clock.now, device: push, timers });
  return { store, sync, storage, timers, clock };
}

export const MIN = 60_000;
export const HOUR = 60 * MIN;
/** Ein fester Zeitpunkt: Mittwoch, 2. Dezember 2026, 06:00 Uhr Ortszeit. */
export const T0 = new Date(2026, 11, 2, 6, 0, 0).getTime();
