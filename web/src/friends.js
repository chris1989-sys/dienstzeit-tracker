// Lese- und Schreibzugriffe der Funktion „Freunde im Dienst“. Aufbau der Daten und Regeln:
// docs/FREUNDE-BACKEND.md – hier steht nur die Web-Seite (das Gegenstück zur Android-Klasse
// FriendsRepository).
import { watch, rest } from './cloud.js';
import { OK, DENIED, SERVER_TIME } from './rest.js';
import { randomCode, notifyMode } from './friendsmath.js';

/** Der Server hat abgelehnt (z. B. gibt es den Code nicht). */
export class RejectedError extends Error {}
/** Netz oder Server nicht erreichbar. */
export class OfflineError extends Error {}

const CODE_ATTEMPTS = 5;

/** Schreibt mehrere Stellen in einem Schritt (alles oder nichts). */
async function write(changes) {
  const result = await rest.patch('', changes);
  if (result.outcome === OK) return;
  throw result.outcome === DENIED ? new RejectedError() : new OfflineError();
}

async function read(path) {
  const result = await rest.get(path);
  if (result.outcome === OK) return result.data;
  throw result.outcome === DENIED ? new RejectedError() : new OfflineError();
}

// ------------------------------------------------------------------ Beobachten

/**
 * Eigenes Konto, wie es in der Datenbank steht:
 * { uid, code, name, notify, visible, outgoing: [Codes], complete }
 */
export function watchAccount(uid, callback, onError) {
  let user;
  let name;
  const emit = () => {
    if (user === undefined || name === undefined) return;
    const data = user && typeof user === 'object' ? user : {};
    const code = typeof data.code === 'string' ? data.code : null;
    const shown = typeof name === 'string' ? name : null;
    callback({
      uid,
      code,
      name: shown,
      notify: typeof data.notify === 'string' ? notifyMode(data.notify) : null,
      visible: typeof data.visible === 'boolean' ? data.visible : null,
      outgoing: Object.keys(data.outgoing && typeof data.outgoing === 'object' ? data.outgoing : {}).sort(),
      complete: !!code && !!shown,
    });
  };
  const stops = [
    watch('users/' + uid, (value) => { user = value; emit(); }, onError),
    watch('profiles/' + uid + '/name', (value) => { name = value; emit(); }, onError),
  ];
  return () => stops.forEach((stop) => stop());
}

/** Eingang der Anfragen an meinen Code: [{ fromUid, name, code, ts }], älteste zuerst. */
export function watchIncoming(code, callback) {
  return watch('requests/' + code, (value) => {
    const list = [];
    for (const [fromUid, entry] of Object.entries(value && typeof value === 'object' ? value : {})) {
      if (!entry || typeof entry.name !== 'string' || typeof entry.code !== 'string') continue;
      list.push({ fromUid, name: entry.name, code: entry.code, ts: typeof entry.ts === 'number' ? entry.ts : 0 });
    }
    callback(list.sort((a, b) => a.ts - b.ts));
  });
}

/**
 * Freundesliste mit Name und Status: [{ uid, name, since }]. Die Liste liegt beim Nutzer selbst;
 * Name und Status jedes Freundes werden einzeln gelesen (einen Sammelzugriff gibt es bewusst nicht).
 */
export function watchFriends(uid, callback, onError) {
  const names = new Map();
  const since = new Map();
  const stops = new Map();
  let ids = [];
  const emit = () => callback(ids.map((id) => ({ uid: id, name: names.get(id) ?? null, since: since.get(id) ?? null })));

  const attach = (friend) => {
    // Fehler kommen hier, wenn die Freundschaft gerade gelöst wurde – die Liste räumt gleich auf.
    const stopName = watch('profiles/' + friend + '/name', (value) => {
      names.set(friend, typeof value === 'string' ? value : null);
      emit();
    });
    const stopStatus = watch('status/' + friend, (value) => {
      const onDuty = value && value.state === 'onDuty' && typeof value.since === 'number';
      since.set(friend, onDuty ? value.since : null);
      emit();
    });
    stops.set(friend, () => { stopName(); stopStatus(); });
  };
  const detach = (friend) => {
    const stop = stops.get(friend);
    if (stop) stop();
    stops.delete(friend);
    names.delete(friend);
    since.delete(friend);
  };

  const stopList = watch('friends/' + uid, (value) => {
    const now = Object.entries(value && typeof value === 'object' ? value : {})
      .filter(([, flag]) => flag === true).map(([id]) => id);
    for (const id of ids) if (!now.includes(id)) detach(id);
    const added = now.filter((id) => !ids.includes(id));
    ids = now;
    added.forEach(attach);
    emit();
  }, onError);

  return () => {
    stopList();
    for (const stop of stops.values()) stop();
    stops.clear();
  };
}

/**
 * Liegt meine Anfrage an `targetCode` noch vor? Sobald sie angenommen oder abgelehnt wurde,
 * gibt es sie nicht mehr (welches von beiden, erfährt man bewusst nicht).
 */
export function watchRequestOpen(uid, targetCode, callback) {
  return watch('requests/' + targetCode + '/' + uid, (value) => callback(value !== null));
}

// ------------------------------------------------------------------ Konto

/**
 * Richtet das Konto ein: zufälligen freien Freundescode reservieren, Name und Einstellungen
 * speichern – alles in einem Schritt. Ist der gewürfelte Code vergeben, lehnt die Datenbank ab
 * und es wird neu gewürfelt.
 */
export async function createAccount(uid, name, visible, notify) {
  let last = new RejectedError();
  for (let attempt = 0; attempt < CODE_ATTEMPTS; attempt++) {
    const code = randomCode();
    try {
      await write({
        ['codes/' + code]: uid,
        ['users/' + uid + '/code']: code,
        ['users/' + uid + '/notify']: notify,
        ['users/' + uid + '/visible']: visible,
        ['profiles/' + uid + '/name']: name,
      });
      return code;
    } catch (e) {
      if (!(e instanceof RejectedError)) throw e;
      last = e;
    }
  }
  throw last;
}

export const setName = (uid, name) => write({ ['profiles/' + uid + '/name']: name });

// ------------------------------------------------------------------ Anfragen und Freunde

/**
 * Schickt eine Anfrage an den Inhaber von `targetCode`. Wem der Code gehört, erfährt man dabei
 * nicht. RejectedError: Den Code gibt es nicht oder man ist mit dem Inhaber schon befreundet.
 */
export function sendRequest(account, targetCode) {
  const uid = account.uid;
  return write({
    ['requests/' + targetCode + '/' + uid]: { name: account.name, code: account.code, ts: SERVER_TIME },
    ['users/' + uid + '/outgoing/' + targetCode]: SERVER_TIME,
  });
}

/** Eigene, noch offene Anfrage zurückziehen. */
export function cancelRequest(uid, targetCode) {
  return write({
    ['requests/' + targetCode + '/' + uid]: null,
    ['users/' + uid + '/outgoing/' + targetCode]: null,
  });
}

/** Anfrage annehmen: Die Freundschaft entsteht in beide Richtungen zugleich. */
export function accept(account, request) {
  const uid = account.uid;
  const changes = {
    ['friends/' + uid + '/' + request.fromUid]: true,
    ['friends/' + request.fromUid + '/' + uid]: true,
    ['requests/' + account.code + '/' + request.fromUid]: null,
  };
  // Hatte ich derselben Person auch eine Anfrage geschickt, ist die damit erledigt.
  if (account.outgoing.includes(request.code)) {
    changes['requests/' + request.code + '/' + uid] = null;
    changes['users/' + uid + '/outgoing/' + request.code] = null;
  }
  return write(changes);
}

export const decline = (account, request) => write({ ['requests/' + account.code + '/' + request.fromUid]: null });

/** Freundschaft lösen – verschwindet auf beiden Seiten. */
export function removeFriend(uid, friendUid) {
  return write({
    ['friends/' + uid + '/' + friendUid]: null,
    ['friends/' + friendUid + '/' + uid]: null,
  });
}

/** Eintrag aus der Merkliste eigener Anfragen streichen (die Anfrage ist erledigt). */
export const forgetOutgoing = (uid, targetCode) => write({ ['users/' + uid + '/outgoing/' + targetCode]: null });

// ------------------------------------------------------------------ Konto löschen

/**
 * Entfernt alles, was dem Nutzer in der Datenbank gehört: Status, Name, Einstellungen samt
 * Geräte-Einträgen, Freundescode, alle Freundschaften (auf beiden Seiten), offene Anfragen in
 * beide Richtungen, den laufenden Dienst und die Sicherung der Schichten. Das Anmeldekonto
 * selbst löscht der Aufrufer danach.
 */
export async function deleteAccountData(uid) {
  const user = (await read('users/' + uid)) || {};
  const code = typeof user.code === 'string' ? user.code : null;
  const outgoing = Object.keys(user.outgoing && typeof user.outgoing === 'object' ? user.outgoing : {});
  const friendIds = async () => Object.keys((await read('friends/' + uid)) || {});

  const changes = {
    ['status/' + uid]: null,
    ['profiles/' + uid]: null,
    ['users/' + uid]: null,
    ['shift/' + uid]: null,
    ['history/' + uid]: null,
    ['settings/' + uid]: null,
  };
  if (code) {
    changes['codes/' + code] = null;
    changes['requests/' + code] = null;
  }
  for (const target of outgoing) changes['requests/' + target + '/' + uid] = null;
  for (const friend of await friendIds()) {
    changes['friends/' + uid + '/' + friend] = null;
    changes['friends/' + friend + '/' + uid] = null;
  }
  await write(changes);

  // Falls genau in diesem Moment jemand eine meiner Anfragen angenommen hat.
  const late = await friendIds();
  if (late.length) {
    const more = {};
    for (const friend of late) {
      more['friends/' + uid + '/' + friend] = null;
      more['friends/' + friend + '/' + uid] = null;
    }
    await write(more);
  }
}
