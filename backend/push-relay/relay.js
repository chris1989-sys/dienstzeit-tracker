'use strict';
/**
 * Push-Dienst der Funktion "Freunde im Dienst" - die eigentliche Logik, ohne Firebase-Anmeldung
 * (Datenbank und Versand werden hereingereicht, damit sie sich testen laesst).
 *
 * Aufgabe: Sobald unter /status/<uid> ein Dienst auftaucht, bekommen alle bestaetigten Freunde
 * dieser Person eine Push-Nachricht (Firebase Cloud Messaging) - je Dienst genau eine.
 *
 * Der Dienst entscheidet NICHT, ob "nur wenn ich selbst im Dienst bin" zutrifft: Das weiss nur
 * das Geraet des Empfaengers (wer unsichtbar im Dienst ist, steht nicht in der Datenbank).
 * Deshalb geht eine reine Daten-Nachricht hinaus und die App zeigt sie an oder verwirft sie.
 * Wer Benachrichtigungen ganz ausgeschaltet hat ("off"), bekommt gar nichts geschickt.
 */

const HOUR = 3600 * 1000;
/** Ein Dienst endet spaetestens nach 10 Stunden von selbst. */
const DUTY_MAX_MS = 10 * HOUR;
/** Uhren-Toleranz zwischen Handy und Server. */
const CLOCK_SKEW_MS = 15 * 60 * 1000;
/** So lange stellt Google eine Nachricht noch zu, wenn das Handy gerade nicht erreichbar ist. */
const PUSH_TTL_MS = 2 * HOUR;
/** Merkliste "fuer diesen Dienst wurde schon gemeldet" wird nach einem Tag aufgeraeumt. */
const PUSH_STATE_KEEP_MS = 24 * HOUR;

/**
 * Je Nutzer werden hoechstens so viele Geraete angeschrieben. Ueblich sind ein oder zwei; die
 * Grenze verhindert nur, dass jemand den Dienst mit Tausenden erfundener Eintraege aufhaelt.
 */
const MAX_DEVICES_PER_USER = 10;

/**
 * Fehler, bei denen ein Geraet endgueltig nicht mehr erreichbar ist (App geloescht, abgemeldet,
 * Kennung unbekannt oder aus einem fremden Projekt) - sein Eintrag wird dann entfernt.
 * "messaging/invalid-argument" gehoert bewusst NICHT dazu: Das meldet Google auch, wenn mit der
 * Nachricht selbst etwas nicht stimmt, und dann duerfen keine Geraete-Eintraege verschwinden.
 */
const DEAD_DEVICE_CODES = new Set([
  'messaging/installation-id-not-registered',
  'messaging/registration-token-not-registered',
  'messaging/mismatched-credential',
]);

function isValidStatus(value, nowMs) {
  return !!value &&
    value.state === 'onDuty' &&
    typeof value.since === 'number' &&
    value.since > nowMs - DUTY_MAX_MS &&
    value.since <= nowMs + CLOCK_SKEW_MS;
}

/**
 * Baut die Nachricht fuer ein Geraet. Nur Daten, keine fertige Anzeige (siehe oben).
 * 'to' nennt das Konto, fuer das sie bestimmt ist: Ist auf dem Geraet inzwischen niemand oder
 * jemand anderes angemeldet, verwirft die App sie.
 */
function buildMessage(fid, entry, toUid, friendUid, friendName, since) {
  const message = {
    // Zieladresse ist die Installations-Kennung des Geraets (loest die frueheren Geraete-Token ab).
    fid,
    data: {
      type: 'friendOnDuty',
      to: toUid,
      uid: friendUid,
      name: friendName,
      since: String(since),
    },
  };
  if (entry.platform === 'android') {
    message.android = { priority: 'high', ttl: PUSH_TTL_MS, collapseKey: 'duty_' + friendUid };
  } else if (entry.platform === 'web') {
    // Vorbereitet fuer eine spaetere Web-App: gleiche Daten, Zustellung ueber Web Push.
    message.webpush = { headers: { TTL: String(Math.floor(PUSH_TTL_MS / 1000)), Urgency: 'high' } };
  }
  return message;
}

function createRelay({ db, messaging, log = console.log, now = Date.now }) {
  let queue = Promise.resolve();
  let started = false;
  let statusRef = null;
  const stats = { pushes: 0, duties: 0, deadDevices: 0, errors: 0 };

  /** Ereignisse nacheinander abarbeiten, damit sich zwei Aenderungen nicht ueberholen. */
  function enqueue(job) {
    queue = queue.then(job).catch((err) => {
      stats.errors += 1;
      log('FEHLER ' + (err && err.message ? err.message : err));
    });
    return queue;
  }

  async function handleStatus(uid, value) {
    if (!isValidStatus(value, now())) return { sent: 0, skipped: 'ungueltig oder abgelaufen' };
    const stateRef = db.ref('pushState/' + uid);
    const already = (await stateRef.get()).val();
    if (already === value.since) return { sent: 0, skipped: 'schon gemeldet' };

    const result = await notifyFriends(uid, value.since);
    // Erst nach dem Versand merken: Faellt der Dienst mittendrin aus, wird nachgeholt
    // (die App zeigt dieselbe Meldung nie zweimal an).
    await stateRef.set(value.since);
    stats.duties += 1;
    log(`Dienstbeginn gemeldet: ${result.sent} Nachricht(en) an ${result.friends} Freund(e)`);
    return result;
  }

  async function notifyFriends(uid, since) {
    const [friendsSnap, nameSnap] = await Promise.all([
      db.ref('friends/' + uid).get(),
      db.ref('profiles/' + uid + '/name').get(),
    ]);
    const friends = friendsSnap.val() || {};
    const name = typeof nameSnap.val() === 'string' && nameSnap.val() ? nameSnap.val() : 'Ein Freund';
    let sent = 0;
    let reached = 0;

    for (const friendId of Object.keys(friends)) {
      if (friends[friendId] !== true) continue;
      const [backSnap, notifySnap] = await Promise.all([
        db.ref(`friends/${friendId}/${uid}`).get(),
        db.ref(`users/${friendId}/notify`).get(),
      ]);
      // Nur bestaetigte Freundschaften (beide Richtungen).
      if (backSnap.val() !== true) continue;
      if (notifySnap.val() === 'off') continue;
      // Gelesen wird nur, was gebraucht wird - und nie mehr als die Obergrenze an Geraeten.
      const devicesSnap = await db.ref(`users/${friendId}/devices`)
        .orderByKey().limitToLast(MAX_DEVICES_PER_USER).get();

      let any = false;
      for (const [fid, entry] of Object.entries(devicesSnap.val() || {})) {
        if (!entry || typeof entry !== 'object') continue;
        try {
          await messaging.send(buildMessage(fid, entry, friendId, uid, name, since));
          sent += 1;
          any = true;
        } catch (err) {
          const code = (err && (err.code || (err.errorInfo && err.errorInfo.code))) || '';
          if (DEAD_DEVICE_CODES.has(code)) {
            await db.ref(`users/${friendId}/devices/${fid}`).remove();
            stats.deadDevices += 1;
            log('Nicht mehr erreichbares Geraet entfernt (' + code + ')');
          } else {
            stats.errors += 1;
            log('Versand fehlgeschlagen: ' + (code || (err && err.message) || err));
          }
        }
      }
      if (any) reached += 1;
    }
    stats.pushes += sent;
    return { sent, friends: reached };
  }

  /** Aufraeumen: abgelaufene Status (Handy war beim Dienstende aus) und alte Merkzettel. */
  async function sweep() {
    const nowMs = now();
    let removedStatus = 0;
    let removedState = 0;
    const status = (await db.ref('status').get()).val() || {};
    for (const [uid, value] of Object.entries(status)) {
      const since = value && typeof value.since === 'number' ? value.since : 0;
      if (!value || value.state !== 'onDuty' || since <= nowMs - DUTY_MAX_MS - CLOCK_SKEW_MS) {
        await db.ref('status/' + uid).remove();
        removedStatus += 1;
      }
    }
    const state = (await db.ref('pushState').get()).val() || {};
    for (const [uid, since] of Object.entries(state)) {
      let remove = typeof since !== 'number' || since <= nowMs - PUSH_STATE_KEEP_MS;
      if (!remove) {
        // Konto inzwischen geloescht: Dann soll auch dieser Merkzettel nicht liegen bleiben.
        remove = !(await db.ref(`users/${uid}/code`).get()).exists();
      }
      if (remove) {
        await db.ref('pushState/' + uid).remove();
        removedState += 1;
      }
    }
    if (removedStatus || removedState) {
      log(`Aufgeraeumt: ${removedStatus} abgelaufene Status, ${removedState} alte Merkzettel`);
    }
    return { removedStatus, removedState };
  }

  function start() {
    if (started) return;
    started = true;
    statusRef = db.ref('status');
    const onChange = (snap) => { enqueue(() => handleStatus(snap.key, snap.val())); };
    const onError = (err) => { stats.errors += 1; log('FEHLER Datenbank-Verbindung: ' + (err && err.message ? err.message : err)); };
    statusRef.on('child_added', onChange, onError);
    statusRef.on('child_changed', onChange, onError);
  }

  function stop() {
    if (statusRef) statusRef.off();
    statusRef = null;
    started = false;
    return queue;
  }

  return {
    start,
    stop,
    sweep: () => enqueue(sweep),
    /** Wartet, bis alle bisher eingegangenen Ereignisse abgearbeitet sind (fuer Tests). */
    idle: () => queue,
    handleStatus,
    stats,
  };
}

module.exports = {
  createRelay, buildMessage, isValidStatus,
  DUTY_MAX_MS, CLOCK_SKEW_MS, PUSH_TTL_MS, PUSH_STATE_KEEP_MS, MAX_DEVICES_PER_USER,
};
