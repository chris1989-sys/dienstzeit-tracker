'use strict';
/**
 * Push-Dienst des Dienstzeit Trackers - die eigentliche Logik, ohne Firebase-Anmeldung
 * (Datenbank und Versand werden hereingereicht, damit sie sich testen laesst).
 *
 * Zwei Aufgaben:
 *
 * 1. "Freunde im Dienst": Sobald unter /status/<uid> ein Dienst auftaucht, bekommen alle
 *    bestaetigten Freunde dieser Person eine Push-Nachricht (Firebase Cloud Messaging) - je
 *    Dienst genau eine.
 *
 *    Bei Android-Geraeten entscheidet der Dienst NICHT, ob "nur wenn ich selbst im Dienst bin"
 *    zutrifft: Das weiss nur das Handy des Empfaengers (wer dort unsichtbar im Dienst ist, steht
 *    nicht in der Datenbank). Deshalb geht eine reine Daten-Nachricht hinaus und die App zeigt
 *    sie an oder verwirft sie. Ein Browser muss dagegen jede Push-Nachricht anzeigen (sonst
 *    entzieht ihm z. B. Safari die Erlaubnis) - fuer Web-Geraete entscheidet deshalb der Dienst:
 *    Der laufende Dienst eines Web-Nutzers steht unter /shift/<uid>.
 *    Wer Benachrichtigungen ganz ausgeschaltet hat ("off"), bekommt gar nichts geschickt.
 *
 * 2. Hinweise zum eigenen Dienst fuer Nutzer der Web-App: Ein Browser kann sich nicht selbst
 *    wecken, wenn die Seite geschlossen ist. Deshalb prueft der Dienst die laufenden Dienste
 *    unter /shift regelmaessig und schickt bei 50 % ("Halbzeit"), eine Stunde vor Schluss,
 *    8:45 Stunden nach Dienstbeginn (Erinnerung an die zweite Pause) und beim automatischen
 *    Dienstende eine Nachricht an die Web-Geraete des Nutzers. Das automatische Dienstende
 *    traegt er dabei auch gleich in die Datenbank ein.
 *    (Die Android-App erledigt das alles selbst auf dem Handy.)
 */

const MINUTE = 60 * 1000;
const HOUR = 60 * MINUTE;
/**
 * Ein Dienst endet spaetestens nach 10 Stunden Arbeitszeit von selbst. Gezaehlt wird ab
 * Dienstbeginn, also samt Pausen: 10 Stunden + 45 Minuten Pause = 10:45 Stunden.
 */
const DUTY_MAX_MS = 10 * HOUR + 45 * MINUTE;
/** 100 % = 8 Stunden. */
const SHIFT_TARGET_MS = 8 * HOUR;
/** Hinweis "Die Haelfte ist geschafft". */
const SHIFT_HALF_MS = 4 * HOUR;
/** Hinweis "Nur noch 1 Stunde". */
const SHIFT_LAST_HOUR_MS = 7 * HOUR;
/** Erinnerung an die zweite Pause: 8:45 Stunden nach Dienstbeginn. */
const SHIFT_SECOND_BREAK_MS = 8 * HOUR + 45 * MINUTE;
/** Danach kaeme sie zu spaet: 9 Stunden Arbeitszeit sind 9:30 Stunden nach Dienstbeginn erreicht. */
const SHIFT_SECOND_BREAK_UNTIL_MS = 9 * HOUR + 30 * MINUTE;
/** 7:30 Stunden nach Dienstbeginn: Tagesabschluss am EC-Geraet (nur, wenn eine Batterie verkauft wurde). */
const SHIFT_EC_CLOSE_MS = 7 * HOUR + 30 * MINUTE;
/** Erst Service Worker ab dieser Geraete-Fassung kennen die Erinnerung (aeltere verwerfen sie still). */
const EC_CLOSE_MIN_DEVICE_VERSION = 3;
/** Uhren-Toleranz zwischen Handy und Server. */
const CLOCK_SKEW_MS = 15 * MINUTE;
/**
 * Den Dienstbeginn kann man beim Start auf die naechste volle oder halbe Stunde aufrunden - er
 * liegt dann bis zu 30 Minuten in der Zukunft.
 */
const START_FUTURE_MS = 30 * MINUTE;
/**
 * Ein neuer Dienstbeginn wird Freunden erst gemeldet, wenn der Status so lange unveraendert
 * besteht. Wer die Uhrzeit gleich nach dem Tipp auf "Dienstbeginn" korrigiert, loest so nur eine
 * Meldung aus - mit dem korrigierten Beginn.
 */
const STATUS_SETTLE_MS = 2 * MINUTE;

/**
 * Unterkategorien, wie sie unter /shift und /history stehen duerfen (siehe database.rules.json).
 * "batterien" kommt dort nur noch von Version 1.7.0 (seither eine eigene Zahl) und wird
 * unveraendert uebernommen - die Apps rechnen es beim Lesen um.
 */
const PANNEN_ARTEN = ['weiterfahrt', 'weiterfahrtBeschraenkt', 'keineAktion', 'selbstGeschleppt', 'fehlfahrt', 'abschleppenPhz', 'blSchutzbrief', 'batterien'];
const MITGLIEDER_ARTEN = ['kind', 'basisEinzel', 'basisPartner', 'plusEinzel', 'plusPartner', 'premiumEinzel', 'premiumPartner', 'upgradePlus', 'upgradePremium'];
/**
 * Web-Geraete bekommen "ist nicht mehr im Dienst" erst, wenn ihre App diese Nachricht kennt (ab
 * Version 1.7.3 tragen sie v: 2 ein). Aeltere Service Worker zeigen unbekannte Nachrichten nicht
 * an - und Safari entzieht einer Seite, die Push-Nachrichten still verschluckt, die Erlaubnis.
 * Android-Apps verwerfen unbekannte Nachrichten ohne Folgen.
 */
const OFF_DUTY_MIN_DEVICE_VERSION = 2;
/** So lange stellt Google eine Nachricht noch zu, wenn das Geraet gerade nicht erreichbar ist. */
const PUSH_TTL_MS = 2 * HOUR;
/** Hinweise zum eigenen Dienst veralten schneller. */
const SHIFT_PUSH_TTL_MS = 45 * MINUTE;
/** Das automatische Dienstende wird nur gemeldet, wenn es nicht schon lange her ist. */
const AUTO_END_NOTIFY_MAX_LATE_MS = 2 * HOUR;
/** Merkliste "fuer diesen Dienst wurde schon gemeldet" wird nach einem Tag aufgeraeumt. */
const PUSH_STATE_KEEP_MS = 24 * HOUR;
/**
 * Googles Push-Dienst kennt eine neue Kennung manchmal erst einige Sekunden nach der Anmeldung
 * und meldet sie bis dahin als "nicht registriert". Ein frisch eingetragenes Geraet wird deshalb
 * nicht gleich wieder entfernt.
 */
const NEW_DEVICE_GRACE_MS = 10 * MINUTE;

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
    value.since <= nowMs + START_FUTURE_MS + CLOCK_SKEW_MS;
}

const isCount = (n, min) => Number.isInteger(n) && n >= min && n <= 999;

function detailOf(value, keys) {
  const out = {};
  if (!value || typeof value !== 'object') return out;
  for (const key of keys) if (isCount(value[key], 1)) out[key] = value[key];
  return out;
}

/**
 * Die Zaehler eines laufenden Dienstes, wie sie in die Sicherung uebernommen werden: nur gueltige
 * Werte, leere Zaehler fallen weg (so schreiben es auch die Apps).
 */
function tallyOf(value) {
  const out = {};
  const pannenDetail = detailOf(value.pannenDetail, PANNEN_ARTEN);
  if (Object.keys(pannenDetail).length) out.pannenDetail = pannenDetail;
  if (isCount(value.batterien, 1)) out.batterien = value.batterien;
  if (isCount(value.mitglieder, 1)) out.mitglieder = value.mitglieder;
  const mitgliederDetail = detailOf(value.mitgliederDetail, MITGLIEDER_ARTEN);
  if (Object.keys(mitgliederDetail).length) out.mitgliederDetail = mitgliederDetail;
  if (isCount(value.sepa, 1)) out.sepa = value.sepa;
  return out;
}

/** Laufender Dienst eines Web-Nutzers, wie er unter /shift/<uid> steht. */
function isShift(value) {
  return !!value && typeof value === 'object' && typeof value.start === 'number' && value.start > 0;
}

/**
 * Entscheidet, was bei einem laufenden Dienst zu tun ist - dieselben Regeln wie in der
 * Android-App (ShiftMath.evaluate). "mark" = Schwelle ist erreicht und wird abgehakt,
 * "send" = der Hinweis wird auch wirklich verschickt. Veraltete Hinweise (Dienst war lange
 * nicht erreichbar) werden nur abgehakt: "Halbzeit" nicht mehr ab 7 Stunden, "nur noch
 * 1 Stunde" nicht mehr ab 100 %, die zweite Pause nicht mehr ab 9:30 Stunden.
 */
function evaluateShift(elapsedMs, notifiedHalf, notifiedLastHour, notifiedSecondBreak = false) {
  if (elapsedMs >= DUTY_MAX_MS) {
    return {
      autoEnd: true, markHalf: false, sendHalf: false, markLastHour: false, sendLastHour: false,
      markSecondBreak: false, sendSecondBreak: false,
    };
  }
  const markHalf = !notifiedHalf && elapsedMs >= SHIFT_HALF_MS;
  const markLastHour = !notifiedLastHour && elapsedMs >= SHIFT_LAST_HOUR_MS;
  const markSecondBreak = !notifiedSecondBreak && elapsedMs >= SHIFT_SECOND_BREAK_MS;
  return {
    autoEnd: false,
    markHalf,
    sendHalf: markHalf && elapsedMs < SHIFT_LAST_HOUR_MS,
    markLastHour,
    sendLastHour: markLastHour && elapsedMs < SHIFT_TARGET_MS,
    markSecondBreak,
    sendSecondBreak: markSecondBreak && elapsedMs < SHIFT_SECOND_BREAK_UNTIL_MS,
  };
}

function webpush(ttlMs) {
  return { headers: { TTL: String(Math.floor(ttlMs / 1000)), Urgency: 'high' } };
}

/**
 * Baut die Nachricht "Freund ist im Dienst" fuer ein Geraet. Nur Daten, keine fertige Anzeige
 * (siehe oben). 'to' nennt das Konto, fuer das sie bestimmt ist: Ist auf dem Geraet inzwischen
 * niemand oder jemand anderes angemeldet, verwirft die Android-App sie.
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
    // Web-App: gleiche Daten, Zustellung ueber Web Push.
    message.webpush = webpush(PUSH_TTL_MS);
  }
  return message;
}

/**
 * Baut die Nachricht "Freund ist nicht mehr im Dienst" (Status verschwunden: Dienstende,
 * unsichtbar geschaltet oder abgemeldet). since = gemeldeter Dienstbeginn, until = Zeitpunkt, zu
 * dem der Status verschwand.
 */
function buildOffDutyMessage(fid, entry, toUid, friendUid, friendName, since, until) {
  const message = buildMessage(fid, entry, toUid, friendUid, friendName, since);
  message.data.type = 'friendOffDuty';
  message.data.until = String(until);
  return message;
}

/**
 * Baut den Hinweis zum eigenen Dienst fuer ein Web-Geraet.
 * type: "shiftHalf" | "shiftLastHour" | "shiftSecondBreak" | "shiftAutoEnded".
 */
function buildShiftMessage(fid, type, toUid, start, extra = {}) {
  return {
    fid,
    data: { type, to: toUid, start: String(start), ...extra },
    webpush: webpush(type === 'shiftAutoEnded' ? PUSH_TTL_MS : SHIFT_PUSH_TTL_MS),
  };
}

function createRelay({ db, messaging, log = console.log, now = Date.now, statusSettleMs = STATUS_SETTLE_MS, timers = globalThis }) {
  let queue = Promise.resolve();
  let started = false;
  let statusRef = null;
  let shiftRef = null;
  /** Laufende Dienste der Web-Nutzer, wie sie gerade in der Datenbank stehen: uid -> Eintrag. */
  const shifts = new Map();
  /** Zu welchem Dienst wurde was schon gemeldet: uid -> { start, half, lastHour, secondBreak }. */
  const memos = new Map();
  /** Wartende Meldungen eines Dienstbeginns oder -endes: uid -> Zeitgeber (siehe STATUS_SETTLE_MS). */
  const statusTimers = new Map();
  /** Status, die der Dienst selbst aufraeumt (abgelaufen) - deren Verschwinden wird nicht gemeldet. */
  const sweptStatus = new Set();
  const stats = { pushes: 0, duties: 0, offDuties: 0, deadDevices: 0, errors: 0, shiftHints: 0, autoEnded: 0 };

  /** Ereignisse nacheinander abarbeiten, damit sich zwei Aenderungen nicht ueberholen. */
  function enqueue(job) {
    queue = queue.then(job).catch((err) => {
      stats.errors += 1;
      log('FEHLER ' + (err && err.message ? err.message : err));
    });
    return queue;
  }

  /**
   * Schickt eine Nachricht an ein Geraet. Liefert true, wenn Google sie angenommen hat. Ist das
   * Geraet endgueltig nicht mehr erreichbar, wird sein Eintrag entfernt.
   */
  async function sendToDevice(ownerUid, fid, entry, message) {
    try {
      await messaging.send(message);
      return true;
    } catch (err) {
      const code = (err && (err.code || (err.errorInfo && err.errorInfo.code))) || '';
      const fresh = typeof entry.updatedAt === 'number' && now() - entry.updatedAt < NEW_DEVICE_GRACE_MS;
      if (DEAD_DEVICE_CODES.has(code) && !fresh) {
        await db.ref(`users/${ownerUid}/devices/${fid}`).remove();
        stats.deadDevices += 1;
        log('Nicht mehr erreichbares Geraet entfernt (' + code + ')');
      } else {
        stats.errors += 1;
        log('Versand fehlgeschlagen: ' + (code || (err && err.message) || err));
      }
      return false;
    }
  }

  /** Die Geraete eines Nutzers - gelesen wird nie mehr als die Obergrenze. */
  async function devicesOf(uid) {
    const snap = await db.ref(`users/${uid}/devices`).orderByKey().limitToLast(MAX_DEVICES_PER_USER).get();
    return Object.entries(snap.val() || {}).filter(([, entry]) => entry && typeof entry === 'object');
  }

  // ------------------------------------------------------------- Freunde im Dienst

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

  /**
   * Ein Freund ist nicht mehr im Dienst: Sein Status ist verschwunden - Dienstende, unsichtbar
   * geschaltet oder abgemeldet (fuer die App dasselbe). Gemeldet wird nur, was vorher als "im
   * Dienst" gemeldet war (mit dem gemeldeten Beginn), und nicht, wenn der Status inzwischen
   * zurueck ist ("Rueckgaengig", "Gehoert dazu"). Danach wird ein Wiederauftauchen desselben
   * Dienstes wieder als "im Dienst" gemeldet.
   */
  async function handleOffDuty(uid, at) {
    if ((await db.ref('status/' + uid).get()).exists()) return { sent: 0, skipped: 'wieder im Dienst' };
    const stateRef = db.ref('pushState/' + uid);
    const since = (await stateRef.get()).val();
    if (typeof since !== 'number' || since <= at - DUTY_MAX_MS - CLOCK_SKEW_MS) {
      return { sent: 0, skipped: 'Dienstbeginn war nicht gemeldet' };
    }
    const result = await notifyFriends(uid, since, at);
    await stateRef.remove();
    stats.offDuties += 1;
    log(`Dienstende gemeldet: ${result.sent} Nachricht(en) an ${result.friends} Freund(e)`);
    return result;
  }

  /** Meldet allen bestaetigten Freunden "im Dienst" (until = null) oder "nicht mehr im Dienst". */
  async function notifyFriends(uid, since, until = null) {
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
      const notify = notifySnap.val();
      if (notify === 'off') continue;

      const devices = await devicesOf(friendId);
      // "Nur wenn ich selbst im Dienst bin": Bei Web-Geraeten entscheidet der Dienst (siehe oben).
      let webAllowed = true;
      if (notify === 'onDuty' && devices.some(([, entry]) => entry.platform === 'web')) {
        const own = (await db.ref('shift/' + friendId).get()).val();
        webAllowed = isShift(own) && own.start > now() - DUTY_MAX_MS && own.start <= now() + START_FUTURE_MS + CLOCK_SKEW_MS;
      }

      let any = false;
      for (const [fid, entry] of devices) {
        if (entry.platform === 'web' && !webAllowed) continue;
        if (until !== null && entry.platform === 'web' && !(Number(entry.v) >= OFF_DUTY_MIN_DEVICE_VERSION)) continue;
        const message = until === null
          ? buildMessage(fid, entry, friendId, uid, name, since)
          : buildOffDutyMessage(fid, entry, friendId, uid, name, since, until);
        if (await sendToDevice(friendId, fid, entry, message)) {
          sent += 1;
          any = true;
        }
      }
      if (any) reached += 1;
    }
    stats.pushes += sent;
    return { sent, friends: reached };
  }

  // ------------------------------------------------- Hinweise zum eigenen Dienst (Web-App)

  /** Schickt einen Hinweis an alle Web-Geraete des Nutzers. Liefert die Zahl der Nachrichten. */
  async function notifyOwn(uid, type, start, extra = {}, minVersion = 0) {
    let sent = 0;
    for (const [fid, entry] of await devicesOf(uid)) {
      if (entry.platform !== 'web') continue; // die Android-App meldet sich selbst
      if (minVersion && !(Number(entry.v) >= minVersion)) continue;
      if (await sendToDevice(uid, fid, entry, buildShiftMessage(fid, type, uid, start, extra))) sent += 1;
    }
    stats.pushes += sent;
    stats.shiftHints += sent;
    return sent;
  }

  async function memoFor(uid, start) {
    let memo = memos.get(uid);
    if (!memo) {
      const stored = (await db.ref('shiftPush/' + uid).get()).val();
      memo = stored && typeof stored === 'object' ? stored : {};
    }
    if (memo.start !== start) memo = { start };
    memos.set(uid, memo);
    return memo;
  }

  /**
   * Prueft einen laufenden Dienst: faellige Hinweise verschicken, 10:45 Stunden nach Beginn beenden.
   * Darf beliebig oft aufgerufen werden.
   */
  async function checkShift(uid, value = shifts.get(uid)) {
    if (!isShift(value)) return { skipped: 'kein laufender Dienst' };
    const elapsed = now() - value.start;
    // Solange nichts faellig sein kann, wird die Datenbank gar nicht erst gefragt.
    if (elapsed < SHIFT_HALF_MS) return { sent: 0 };

    const memo = await memoFor(uid, value.start);
    const tick = evaluateShift(elapsed, memo.half === true, memo.lastHour === true, memo.secondBreak === true);
    if (tick.autoEnd) return autoEnd(uid, value, elapsed);
    const batterien = Number.isInteger(value.batterien) ? value.batterien : 0;
    const ecClose = memo.ecClose !== true && batterien > 0 && elapsed >= SHIFT_EC_CLOSE_MS;
    if (!tick.markHalf && !tick.markLastHour && !tick.markSecondBreak && !ecClose) return { sent: 0 };

    let sent = 0;
    const hints = [];
    if (tick.sendHalf) { sent += await notifyOwn(uid, 'shiftHalf', value.start); hints.push('Halbzeit'); }
    if (tick.sendLastHour) { sent += await notifyOwn(uid, 'shiftLastHour', value.start); hints.push('noch 1 Stunde'); }
    if (tick.sendSecondBreak) { sent += await notifyOwn(uid, 'shiftSecondBreak', value.start); hints.push('zweite Pause'); }
    if (ecClose) {
      sent += await notifyOwn(uid, 'shiftEcClose', value.start, { count: String(batterien) }, EC_CLOSE_MIN_DEVICE_VERSION);
      hints.push('Tagesabschluss EC-Geraet');
    }
    // Erst nach dem Versand abhaken (wie oben): lieber nach einem Ausfall nachholen als verlieren.
    const next = {
      start: value.start,
      half: memo.half === true || tick.markHalf,
      lastHour: memo.lastHour === true || tick.markLastHour,
      secondBreak: memo.secondBreak === true || tick.markSecondBreak,
    };
    if (memo.ecClose === true || ecClose) next.ecClose = true;
    memos.set(uid, next);
    await db.ref('shiftPush/' + uid).set(next);
    if (hints.length) log(`Hinweis zum Dienst (${hints.join(', ')}): ${sent} Nachricht(en)`);
    return { sent, half: tick.markHalf, lastHour: tick.markLastHour, secondBreak: tick.markSecondBreak, ecClose };
  }

  /** Automatisches Dienstende (10:45 Stunden nach Beginn) - samt Eintrag in die Sicherung der Schichten. */
  async function autoEnd(uid, value, elapsed) {
    const ref = db.ref('shift/' + uid);
    // Nur beenden, wenn der Dienst noch genau so in der Datenbank steht: Der Nutzer koennte ihn
    // in diesem Moment selbst beendet oder einen neuen begonnen haben.
    let removed = false;
    const result = await ref.transaction((current) => {
      removed = false;
      // null heisst hier auch "noch nicht vom Server geladen": Dann entscheidet der Server und
      // ruft diese Funktion mit dem echten Stand noch einmal auf.
      if (current === null) return null;
      if (current.start !== value.start) return undefined;
      removed = true;
      return null;
    });
    shifts.delete(uid);
    memos.delete(uid);
    if (!result.committed || !removed) return { sent: 0, skipped: 'inzwischen geaendert' };

    const pannen = Number.isInteger(value.pannen) && value.pannen >= 0 && value.pannen <= 999 ? value.pannen : 0;
    // Hat der Nutzer diese Schicht gerade selbst beendet und gesichert (nur der laufende Dienst
    // stand noch da), bleibt sein Eintrag unveraendert.
    const entry = { start: value.start, end: value.start + DUTY_MAX_MS, pannen, ...tallyOf(value), auto: true };
    const saved = await db.ref(`history/${uid}/${value.start}`).transaction((current) => (current === null ? entry : undefined));
    // Der Status fuer Freunde gehoert zu diesem Dienst - dann endet er mit ihm.
    const status = (await db.ref('status/' + uid).get()).val();
    if (status && status.since === value.start) await db.ref('status/' + uid).remove();
    await db.ref('shiftPush/' + uid).remove();
    if (!saved.committed) {
      log('Dienst war schon vom Nutzer beendet und gesichert: nur aufgeraeumt');
      return { sent: 0, autoEnded: false, skipped: 'schon gesichert' };
    }

    let sent = 0;
    if (elapsed < DUTY_MAX_MS + AUTO_END_NOTIFY_MAX_LATE_MS) sent = await notifyOwn(uid, 'shiftAutoEnded', value.start);
    stats.autoEnded += 1;
    log(`Dienst automatisch beendet (10:45 Stunden nach Beginn): ${sent} Nachricht(en)`);
    return { sent, autoEnded: true };
  }

  /** Regelmaessige Pruefung aller laufenden Dienste (index.js ruft das im Abstand weniger Sekunden auf). */
  function tickShifts() {
    for (const uid of shifts.keys()) enqueue(() => checkShift(uid));
    return queue;
  }

  // ------------------------------------------------------------------ Aufraeumen

  /** Aufraeumen: abgelaufene Status (Handy war beim Dienstende aus) und alte Merkzettel. */
  async function sweep() {
    const nowMs = now();
    let removedStatus = 0;
    let removedState = 0;
    const status = (await db.ref('status').get()).val() || {};
    for (const [uid, value] of Object.entries(status)) {
      const since = value && typeof value.since === 'number' ? value.since : 0;
      if (!value || value.state !== 'onDuty' || since <= nowMs - DUTY_MAX_MS - CLOCK_SKEW_MS) {
        if (started) sweptStatus.add(uid);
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
    // Merkzettel zu Diensten, die es nicht mehr gibt (beendet, waehrend der Dienst nicht lief).
    const shiftState = (await db.ref('shiftPush').get()).val() || {};
    for (const [uid, memo] of Object.entries(shiftState)) {
      const current = (await db.ref(`shift/${uid}/start`).get()).val();
      if (!memo || typeof memo !== 'object' || memo.start !== current) {
        await db.ref('shiftPush/' + uid).remove();
        memos.delete(uid);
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
    const onError = (err) => { stats.errors += 1; log('FEHLER Datenbank-Verbindung: ' + (err && err.message ? err.message : err)); };

    statusRef = db.ref('status');
    // Erst melden, wenn sich der Status eine Weile nicht mehr geaendert hat (siehe STATUS_SETTLE_MS) -
    // dann mit dem Stand, der in diesem Moment in der Datenbank steht.
    const onStatus = (snap) => {
      const uid = snap.key;
      if (statusTimers.has(uid)) timers.clearTimeout(statusTimers.get(uid));
      if (statusSettleMs <= 0) {
        enqueue(() => handleStatus(uid, snap.val()));
        return;
      }
      statusTimers.set(uid, timers.setTimeout(() => {
        statusTimers.delete(uid);
        enqueue(async () => handleStatus(uid, (await db.ref('status/' + uid).get()).val()));
      }, statusSettleMs));
    };
    statusRef.on('child_added', onStatus, onError);
    statusRef.on('child_changed', onStatus, onError);
    // Status verschwunden: ebenfalls erst nach der Wartezeit melden - kommt er bis dahin zurueck
    // (versehentliches Dienstende), geht nichts hinaus.
    statusRef.on('child_removed', (snap) => {
      const uid = snap.key;
      if (statusTimers.has(uid)) {
        timers.clearTimeout(statusTimers.get(uid));
        statusTimers.delete(uid);
      }
      if (sweptStatus.delete(uid)) return;
      const at = now();
      if (statusSettleMs <= 0) {
        enqueue(() => handleOffDuty(uid, at));
        return;
      }
      statusTimers.set(uid, timers.setTimeout(() => {
        statusTimers.delete(uid);
        enqueue(() => handleOffDuty(uid, at));
      }, statusSettleMs));
    }, onError);

    shiftRef = db.ref('shift');
    const onShift = (snap) => {
      const uid = snap.key;
      shifts.set(uid, snap.val());
      enqueue(() => checkShift(uid));
    };
    shiftRef.on('child_added', onShift, onError);
    shiftRef.on('child_changed', onShift, onError);
    shiftRef.on('child_removed', (snap) => {
      const uid = snap.key;
      shifts.delete(uid);
      enqueue(async () => {
        if (shifts.has(uid)) return; // inzwischen laeuft schon der naechste Dienst
        const had = memos.delete(uid);
        if (had) await db.ref('shiftPush/' + uid).remove();
      });
    }, onError);
  }

  function stop() {
    for (const timer of statusTimers.values()) timers.clearTimeout(timer);
    statusTimers.clear();
    if (statusRef) statusRef.off();
    if (shiftRef) shiftRef.off();
    statusRef = null;
    shiftRef = null;
    started = false;
    sweptStatus.clear();
    shifts.clear();
    memos.clear();
    return queue;
  }

  return {
    start,
    stop,
    sweep: () => enqueue(sweep),
    tickShifts,
    /** Wartet, bis alle bisher eingegangenen Ereignisse abgearbeitet sind (fuer Tests). */
    idle: () => queue,
    handleStatus,
    handleOffDuty,
    checkShift,
    stats,
  };
}

module.exports = {
  createRelay, buildMessage, buildOffDutyMessage, buildShiftMessage, isValidStatus, isShift, evaluateShift, tallyOf,
  START_FUTURE_MS, STATUS_SETTLE_MS, PANNEN_ARTEN, MITGLIEDER_ARTEN, OFF_DUTY_MIN_DEVICE_VERSION,
  SHIFT_EC_CLOSE_MS, EC_CLOSE_MIN_DEVICE_VERSION,
  DUTY_MAX_MS, CLOCK_SKEW_MS, PUSH_TTL_MS, SHIFT_PUSH_TTL_MS, PUSH_STATE_KEEP_MS, MAX_DEVICES_PER_USER,
  SHIFT_HALF_MS, SHIFT_LAST_HOUR_MS, SHIFT_TARGET_MS, NEW_DEVICE_GRACE_MS, AUTO_END_NOTIFY_MAX_LATE_MS,
  SHIFT_SECOND_BREAK_MS, SHIFT_SECOND_BREAK_UNTIL_MS,
};
