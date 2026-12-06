// Was die Web-App auf dem Gerät festhält – und die Regeln, nach denen sich dieser Stand ändert.
//
// Grundsatz („erst das Gerät, dann die Cloud“): Jede Eingabe wird sofort hier gespeichert, mit
// der Uhrzeit des Geräts im Moment der Eingabe. Was davon noch nicht im Konto angekommen ist,
// trägt einen Merker („dirty“); der Abgleich (sync.js) liefert es nach, sobald eine Verbindung
// besteht – auch wenn die Seite zwischendurch geschlossen war. Die Echtzeit-Datenbank von
// Firebase hat im Browser keinen eigenen dauerhaften Zwischenspeicher, deshalb übernimmt das
// dieser Stand im Speicher des Browsers (localStorage).
//
// Dieses Modul kennt weder Firebase noch die Oberfläche; so lässt es sich mit Node testen.
import {
  AUTO_END_MS, HALF_MS, LAST_HOUR_MS, SECOND_BREAK_MS, EC_CLOSE_MS, ecCloseDue, PANNEN_MAX, START_FUTURE_MS, evaluate, checkStart, canContinue,
} from './shiftmath.js';
import { desiredStatus, notifyMode } from './friendsmath.js';
import {
  readTally, cloudTally, sameTally, changeTally, readCategories, sameCategories, cloudCategories, emptyCategories,
} from './tally.js';

export const STORAGE_KEY = 'dz.state.v1';

export function emptyState() {
  return {
    v: 1,
    /**
     * Laufender Dienst: { start, pannen, pannenDetail, mitglieder, mitgliederDetail, sepa,
     * updatedAt } oder null. „start“ ist der offizielle (gegebenenfalls korrigierte) Dienstbeginn.
     */
    shift: null,
    /** Der laufende Dienst (oder sein Ende) ist noch nicht im Konto angekommen. */
    shiftDirty: false,
    /** Uhrzeit der letzten eigenen Änderung am laufenden Dienst (Beginn, Zähler, Ende). */
    shiftChangedAt: 0,
    /** Abgeschlossene Schichten: Dienstbeginn → { start, end, Zähler…, auto?, dirty? }. */
    history: {},
    /** Dienstbeginne, deren Sicherung im Konto wieder gelöscht werden muss (nach „Rückgängig“). */
    deletes: [],
    /** Welche Hinweise zum laufenden Dienst schon erledigt sind: { start, half, lastHour, secondBreak }. */
    hints: null,
    /** Konto, für das die Merker gelten (das zuletzt angemeldete). */
    uid: null,
    /** Schalter „Für Freunde sichtbar“. */
    visible: true,
    visibleDirty: false,
    /** Benachrichtigungs-Wunsch: always | onDuty | off. */
    notify: 'always',
    notifyDirty: false,
    /**
     * Welche Unterkategorien gezählt werden: { pannen: [...], mitglieder: [...], sepa,
     * updatedAt, dirty }. updatedAt = Moment der letzten Änderung auf diesem Gerät (0 = nie).
     */
    categories: { ...emptyCategories(), updatedAt: 0, dirty: false },
    /** Dienstbeginn, mit dem dieses Gerät zuletzt den Status „im Dienst“ gesetzt hat. */
    statusSince: null,
    /** Zuletzt gesehene Angaben des eigenen Kontos (für die Anzeige ohne Verbindung): { code, name }. */
    account: null,
    /** Dieses Gerät als Empfänger von Benachrichtigungen: { wanted, fid, uploaded }. */
    push: { wanted: false, fid: null, uploaded: null },
  };
}

function isEntry(key, value) {
  return !!value && typeof value === 'object' &&
    Number.isInteger(value.start) && String(value.start) === String(key) &&
    Number.isInteger(value.end) && value.end >= value.start && value.end - value.start <= AUTO_END_MS &&
    Number.isInteger(value.pannen) && value.pannen >= 0 && value.pannen <= PANNEN_MAX;
}

function isShift(value) {
  return !!value && typeof value === 'object' && Number.isInteger(value.start) && value.start > 0 &&
    Number.isInteger(value.pannen) && value.pannen >= 0 && value.pannen <= PANNEN_MAX &&
    Number.isInteger(value.updatedAt);
}

/** Laufender Dienst in seiner festen Form. */
function shiftOf(value, updatedAt = value.updatedAt) {
  return { start: value.start, ...readTally(value), updatedAt };
}

/** Abgeschlossene Schicht in ihrer festen Form (ohne den lokalen Merker). */
function entryOf(value) {
  const entry = { start: value.start, end: value.end, ...readTally(value) };
  if (value.auto === true) entry.auto = true;
  return entry;
}

/** Bringt einen gelesenen Stand in Ordnung (unbekannte oder kaputte Teile fallen weg). */
export function sanitize(raw) {
  const state = emptyState();
  if (!raw || typeof raw !== 'object' || raw.v !== 1) return state;
  if (isShift(raw.shift)) state.shift = shiftOf(raw.shift);
  state.shiftDirty = raw.shiftDirty === true;
  state.shiftChangedAt = Number.isInteger(raw.shiftChangedAt) ? raw.shiftChangedAt : 0;
  for (const [key, value] of Object.entries(raw.history && typeof raw.history === 'object' ? raw.history : {})) {
    if (!isEntry(key, value)) continue;
    const entry = entryOf(value);
    if (value.dirty === true) entry.dirty = true;
    state.history[key] = entry;
  }
  state.deletes = Array.isArray(raw.deletes) ? raw.deletes.filter(Number.isInteger) : [];
  if (raw.hints && typeof raw.hints === 'object' && Number.isInteger(raw.hints.start)) {
    state.hints = {
      start: raw.hints.start,
      half: raw.hints.half === true,
      lastHour: raw.hints.lastHour === true,
      secondBreak: raw.hints.secondBreak === true,
    };
    if (raw.hints.ecClose === true) state.hints.ecClose = true;
  }
  state.uid = typeof raw.uid === 'string' && raw.uid ? raw.uid : null;
  state.visible = raw.visible !== false;
  state.visibleDirty = raw.visibleDirty === true;
  state.notify = notifyMode(raw.notify);
  state.notifyDirty = raw.notifyDirty === true;
  if (raw.categories && typeof raw.categories === 'object') {
    state.categories = {
      ...readCategories(raw.categories),
      updatedAt: Number.isInteger(raw.categories.updatedAt) && raw.categories.updatedAt > 0 ? raw.categories.updatedAt : 0,
      dirty: raw.categories.dirty === true,
    };
  }
  state.statusSince = Number.isInteger(raw.statusSince) ? raw.statusSince : null;
  if (raw.account && typeof raw.account === 'object') {
    state.account = {
      code: typeof raw.account.code === 'string' ? raw.account.code : null,
      name: typeof raw.account.name === 'string' ? raw.account.name : null,
    };
  }
  if (raw.push && typeof raw.push === 'object') {
    state.push = {
      wanted: raw.push.wanted === true,
      fid: typeof raw.push.fid === 'string' ? raw.push.fid : null,
      uploaded: typeof raw.push.uploaded === 'string' ? raw.push.uploaded : null,
    };
  }
  return state;
}

/** Was in der Datenbank zu einer abgeschlossenen Schicht steht (ohne den lokalen Merker). */
export function cloudEntry(entry) {
  const value = { start: entry.start, end: entry.end, ...cloudTally(entry) };
  if (entry.auto) value.auto = true;
  return value;
}

/** Was in der Datenbank zum laufenden Dienst steht. */
export function cloudShift(shift) {
  return { start: shift.start, ...cloudTally(shift), updatedAt: shift.updatedAt };
}

function sameEntry(a, b) {
  return !!a && !!b && a.start === b.start && a.end === b.end && !!a.auto === !!b.auto && sameTally(a, b);
}

function sameShift(a, b) {
  if (!a || !b) return !a && !b;
  return a.start === b.start && a.updatedAt === b.updatedAt && sameTally(a, b);
}

/** Zeitpunkt einer Änderung am laufenden Dienst – nie mehr als 30 Minuten vor seinem Beginn. */
function changedAt(now, start) {
  return Math.max(now, start - START_FUTURE_MS);
}

/**
 * Der Stand samt Speicherung. `storage` braucht getItem/setItem (im Browser: localStorage).
 * Jede Änderung wird sofort gespeichert und allen Beobachtern gemeldet.
 */
export class Store {
  constructor(storage) {
    this.storage = storage;
    this.listeners = new Set();
    this.state = emptyState();
    this.reload(false);
  }

  /** Stand neu aus dem Speicher lesen (z. B. wenn ein zweiter Reiter ihn geändert hat). */
  reload(notify = true) {
    let raw = null;
    try {
      raw = JSON.parse(this.storage.getItem(STORAGE_KEY) || 'null');
    } catch (e) {
      raw = null;
    }
    this.state = sanitize(raw);
    if (notify) this.emit();
  }

  subscribe(listener) {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  emit() {
    for (const listener of this.listeners) listener(this.state);
  }

  save() {
    try {
      this.storage.setItem(STORAGE_KEY, JSON.stringify(this.state));
    } catch (e) {
      // Speicher voll oder gesperrt (privater Modus): Der Stand gilt dann nur, solange die Seite offen ist.
      this.storageFailed = true;
    }
    this.emit();
  }

  // ---------------------------------------------------------------- Dienst

  /** Dienstbeginn. Liefert den neuen Dienst oder null, wenn schon einer läuft. */
  startShift(now) {
    const s = this.state;
    if (s.shift) return null;
    s.shift = shiftOf({ start: now }, now); // alle Zähler beginnen bei 0
    s.shiftDirty = true;
    s.shiftChangedAt = now;
    s.hints = { start: now, half: false, lastHour: false, secondBreak: false };
    this.save();
    return s.shift;
  }

  /**
   * Legt den offiziellen Dienstbeginn des laufenden Dienstes fest (Schnellauswahl oder freie
   * Eingabe). Liefert null, wenn es geklappt hat, sonst den Grund (siehe shiftmath.checkStart)
   * bzw. 'kein-dienst'. Hinweise, die zum neuen Beginn noch nicht fällig sind, kommen später
   * (wieder); was schon gemeldet und weiterhin fällig ist, wird nicht wiederholt.
   */
  correctStart(start, now) {
    const s = this.state;
    if (!s.shift) return 'kein-dienst';
    const last = this.lastFinished();
    const problem = checkStart(start, now, last ? last.end : null);
    if (problem) return problem;
    if (start === s.shift.start) return null;
    const old = s.hints && s.hints.start === s.shift.start ? s.hints : null;
    const elapsed = Math.max(0, now - start);
    s.hints = {
      start,
      half: !!old && old.half && elapsed >= HALF_MS,
      lastHour: !!old && old.lastHour && elapsed >= LAST_HOUR_MS,
      secondBreak: !!old && old.secondBreak && elapsed >= SECOND_BREAK_MS,
    };
    if (old && old.ecClose === true && elapsed >= EC_CLOSE_MS) s.hints.ecClose = true;
    s.shift = shiftOf({ ...s.shift, start }, changedAt(now, start));
    s.shiftDirty = true;
    s.shiftChangedAt = now;
    this.save();
    return null;
  }

  /** Dienstende. Liefert den Eintrag der abgeschlossenen Schicht oder null, wenn keine lief. */
  endShift(now, auto = false) {
    const s = this.state;
    const shift = s.shift;
    if (!shift) return null;
    // Nie vor dem Beginn und nie später als das automatische Dienstende (10:45 Stunden danach).
    const end = Math.min(Math.max(now, shift.start), shift.start + AUTO_END_MS);
    const entry = { start: shift.start, end, ...readTally(shift), dirty: true };
    if (auto || end - shift.start >= AUTO_END_MS) entry.auto = true;
    s.history[String(shift.start)] = entry;
    s.deletes = s.deletes.filter((start) => start !== shift.start);
    s.shift = null;
    s.shiftDirty = true;
    s.shiftChangedAt = end;
    s.hints = null;
    this.save();
    return entry;
  }

  /** Nimmt ein gerade ausgelöstes Dienstende zurück (Schaltfläche „Rückgängig“). */
  undoEnd(start, now) {
    const s = this.state;
    const entry = s.history[String(start)];
    if (s.shift || !entry || entry.auto) return false;
    delete s.history[String(start)];
    // Die Sicherung dieses Eintrags im Konto muss wieder weg (falls sie schon angekommen ist).
    if (!s.deletes.includes(start)) s.deletes.push(start);
    s.shift = shiftOf(entry, changedAt(now, start));
    s.shiftDirty = true;
    s.shiftChangedAt = now;
    // Was vor dem Dienstende schon fällig war, wird nicht noch einmal gemeldet – alles Spätere schon.
    const elapsed = Math.max(0, now - start);
    s.hints = { start, half: elapsed >= HALF_MS, lastHour: elapsed >= LAST_HOUR_MS, secondBreak: elapsed >= SECOND_BREAK_MS };
    if (elapsed >= EC_CLOSE_MS && s.shift.batterien > 0) s.hints.ecClose = true;
    this.tick(now); // falls inzwischen sogar das automatische Dienstende erreicht ist
    this.save();
    return true;
  }

  /**
   * Die zuletzt abgeschlossene Schicht, falls sie noch weiterlaufen könnte („Dienstende“
   * versehentlich getippt, siehe shiftmath.canContinue) – sonst null.
   */
  continuable(now) {
    const last = this.lastFinished();
    return last && canContinue(last.start, !!last.auto, now) ? last : null;
  }

  /**
   * Der eben begonnene Dienst gehört doch zum vorherigen (mit Beginn `previousStart`): Er fällt
   * weg, der vorherige läuft mit seinem Beginn und seinen Zählern weiter – wie nach
   * „Rückgängig“. Liefert false, wenn das nicht (mehr) geht; dann bleibt alles, wie es ist.
   */
  continuePrevious(previousStart, now) {
    const s = this.state;
    const entry = s.history[String(previousStart)];
    if (!s.shift || !entry || !canContinue(entry.start, !!entry.auto, now)) return false;
    s.shift = null;
    return this.undoEnd(previousStart, now);
  }

  /**
   * Einen Zähler des laufenden Dienstes um +1 / −1 ändern (siehe tally.changeTally):
   * `area` = 'pannen' | 'mitglieder' | 'sepa', `key` = Unterkategorie oder null.
   */
  changeCount(area, key, delta, now) {
    const s = this.state;
    if (!s.shift) return false;
    const next = changeTally(s.shift, area, key, delta);
    if (!next) return false;
    s.shift = { start: s.shift.start, ...next, updatedAt: changedAt(now, s.shift.start) };
    s.shiftDirty = true;
    s.shiftChangedAt = now;
    this.save();
    return true;
  }

  /** Pannen-Zähler ohne Unterkategorie (+1 / −1), nie unter 0. */
  changePannen(delta, now) {
    return this.changeCount('pannen', null, delta, now);
  }

  /**
   * Prüft den laufenden Dienst: 10:45 Stunden nach Beginn (10 Stunden Arbeitszeit + 45 Minuten
   * Pause) wird er automatisch beendet, fällige Hinweise werden gemeldet. Darf beliebig oft
   * aufgerufen werden.
   * Ergebnis: { autoEnded: Eintrag | null, half, lastHour, secondBreak } (true = jetzt anzeigen),
   * dazu ecClose (Zahl der Batterien), wenn die Erinnerung an den Tagesabschluss fällig ist.
   */
  tick(now) {
    const s = this.state;
    const result = { autoEnded: null, half: false, lastHour: false, secondBreak: false };
    if (!s.shift) return result;
    const elapsed = Math.max(0, now - s.shift.start);
    const hints = s.hints && s.hints.start === s.shift.start
      ? s.hints
      : { start: s.shift.start, half: false, lastHour: false, secondBreak: false };
    const tick = evaluate(elapsed, hints.half, hints.lastHour, hints.secondBreak === true);
    if (tick.autoEnd) {
      result.autoEnded = this.endShift(s.shift.start + AUTO_END_MS, true);
      return result;
    }
    const ecDue = ecCloseDue(elapsed, s.shift.batterien || 0, hints.ecClose === true);
    if (tick.markHalf || tick.markLastHour || tick.markSecondBreak || ecDue || s.hints !== hints) {
      s.hints = {
        start: s.shift.start,
        half: hints.half || tick.markHalf,
        lastHour: hints.lastHour || tick.markLastHour,
        secondBreak: hints.secondBreak === true || tick.markSecondBreak,
      };
      if (hints.ecClose === true || ecDue) s.hints.ecClose = true;
      result.half = tick.sendHalf;
      result.lastHour = tick.sendLastHour;
      result.secondBreak = tick.sendSecondBreak;
      if (ecDue) result.ecClose = s.shift.batterien;
      this.save();
    }
    return result;
  }

  /** Zuletzt abgeschlossene Schicht (für die Anzeige „Letzter Dienst“) oder null. */
  lastFinished() {
    let best = null;
    for (const entry of Object.values(this.state.history)) {
      if (!best || entry.start > best.start) best = entry;
    }
    return best;
  }

  /** Abgeschlossene Schichten, neueste zuerst. */
  historyList() {
    return Object.values(this.state.history).sort((a, b) => b.start - a.start);
  }

  // ---------------------------------------------------------------- Einstellungen: Unterkategorien

  /** Welche Unterkategorien gezählt werden (ohne Merker). */
  categories() {
    return readCategories(this.state.categories);
  }

  /** Neue Auswahl auf diesem Gerät (Zeitpunkt der Änderung = jetzt). */
  setCategories(value, now) {
    const s = this.state;
    const next = readCategories(value);
    if (sameCategories(next, s.categories)) return false;
    s.categories = { ...next, updatedAt: Math.max(now, s.categories.updatedAt + 1), dirty: true };
    this.save();
    return true;
  }

  /**
   * Stand aus dem Konto (Inhalt von /settings/<uid> oder null). Die jüngere Änderung gewinnt –
   * gemessen an der Uhr des Geräts, auf dem sie gemacht wurde. Fehlt der Eintrag im Konto, wird
   * die eigene Auswahl (falls es eine gibt) wieder gesichert.
   */
  applyRemoteCategories(remote) {
    const s = this.state;
    const local = s.categories;
    const at = remote && typeof remote === 'object' && Number.isInteger(remote.updatedAt) ? remote.updatedAt : 0;
    if (at === 0) {
      if (local.updatedAt > 0 && !local.dirty) {
        s.categories = { ...local, dirty: true };
        this.save();
      }
      return;
    }
    if (at > local.updatedAt || (at === local.updatedAt && !sameCategories(remote, local) && !local.dirty)) {
      s.categories = { ...readCategories(remote), updatedAt: at, dirty: false };
      this.save();
    } else if (at === local.updatedAt && local.dirty && sameCategories(remote, local)) {
      s.categories = { ...local, dirty: false };
      this.save();
    }
  }

  /** Diese Auswahl ist im Konto angekommen (nur abhaken, wenn sie seitdem gleich geblieben ist). */
  confirmCategories(sent) {
    const s = this.state;
    if (!s.categories.dirty || sent.updatedAt !== s.categories.updatedAt || !sameCategories(sent, s.categories)) return;
    s.categories = { ...s.categories, dirty: false };
    this.save();
  }

  /** Was unter /settings/<uid> stehen soll – oder null, wenn hier nie etwas gewählt wurde. */
  cloudCategories() {
    const c = this.state.categories;
    return c.updatedAt > 0 ? cloudCategories(c, c.updatedAt) : null;
  }

  // ---------------------------------------------------------------- Konto

  /**
   * Jemand hat sich angemeldet (uid) oder abgemeldet (null). Bei einem ANDEREN Konto als zuletzt
   * gilt alles auf diesem Gerät als noch nicht gesichert und wird in das neue Konto übertragen.
   */
  setUser(uid) {
    const s = this.state;
    if (!uid) {
      if (s.statusSince === null && !s.account && !s.push.uploaded) return;
      s.statusSince = null;
      s.account = null;
      s.push = { wanted: s.push.wanted, fid: s.push.fid, uploaded: null };
      this.save();
      return;
    }
    if (s.uid === uid) return;
    s.uid = uid;
    for (const entry of Object.values(s.history)) entry.dirty = true;
    s.deletes = [];
    s.shiftDirty = !!s.shift;
    s.categories = { ...s.categories, dirty: s.categories.updatedAt > 0 };
    s.statusSince = null;
    s.account = null;
    s.visibleDirty = false;
    s.notifyDirty = false;
    s.push = { wanted: s.push.wanted, fid: s.push.fid, uploaded: null };
    this.save();
  }

  /**
   * Das Konto wurde gelöscht: Beim nächsten Anmelden – auch mit demselben Google-Konto – gilt
   * alles auf diesem Gerät wieder als noch nicht gesichert.
   */
  forgetUser() {
    const s = this.state;
    s.uid = null;
    s.statusSince = null;
    s.account = null;
    s.visibleDirty = false;
    s.notifyDirty = false;
    s.push = { wanted: s.push.wanted, fid: null, uploaded: null };
    this.save();
  }

  setAccount(account) {
    const s = this.state;
    const next = account ? { code: account.code || null, name: account.name || null } : null;
    if (JSON.stringify(s.account) === JSON.stringify(next)) return;
    s.account = next;
    this.save();
  }

  /** Ist das Freunde-Konto eingerichtet (Code und Name vorhanden)? */
  accountComplete() {
    const a = this.state.account;
    return !!a && !!a.code && !!a.name;
  }

  setVisible(visible) {
    const s = this.state;
    if (s.visible === visible) return;
    s.visible = visible;
    s.visibleDirty = true;
    this.save();
  }

  setNotify(mode) {
    const s = this.state;
    const next = notifyMode(mode);
    if (s.notify === next) return;
    s.notify = next;
    s.notifyDirty = true;
    this.save();
  }

  /** Einstellungen, wie sie im Konto stehen – übernommen wird nur, was hier nicht gerade geändert wurde. */
  applyRemoteSettings(visible, notify) {
    const s = this.state;
    let changed = false;
    if (!s.visibleDirty && typeof visible === 'boolean' && s.visible !== visible) { s.visible = visible; changed = true; }
    if (!s.notifyDirty && typeof notify === 'string' && s.notify !== notifyMode(notify)) { s.notify = notifyMode(notify); changed = true; }
    if (changed) this.save();
  }

  confirmSettings(visible, notify) {
    const s = this.state;
    let changed = false;
    if (s.visibleDirty && s.visible === visible) { s.visibleDirty = false; changed = true; }
    if (s.notifyDirty && s.notify === notify) { s.notifyDirty = false; changed = true; }
    if (changed) this.save();
  }

  // ---------------------------------------------------------------- Abgleich: laufender Dienst

  /**
   * Gleicht den laufenden Dienst mit dem Stand im Konto ab (`remote` = Inhalt von /shift/<uid>
   * oder null). Ergebnis: was der Abgleich in die Datenbank schreiben soll.
   *   { action: 'none' } | { action: 'set', value } | { action: 'remove' }
   * Maßgeblich ist bei einem Widerspruch die jüngere Eingabe – gemessen an der Uhrzeit des
   * Geräts, auf dem sie gemacht wurde, nicht am Zeitpunkt der Übertragung.
   */
  reconcileShift(remote) {
    const s = this.state;
    const there = isShift(remote) ? shiftOf(remote) : null;
    const adopt = () => {
      const startChanged = !s.shift || !there || s.shift.start !== there.start;
      s.shift = there;
      s.shiftDirty = false;
      if (!there || startChanged) s.hints = null;
      // Läuft der Dienst (wieder), kann er nicht zugleich abgeschlossen in der Historie stehen:
      // Das Dienstende wurde auf einem anderen Gerät zurückgenommen.
      if (there) delete s.history[String(there.start)];
      this.save();
      return { action: 'none' };
    };

    if (!s.shiftDirty) {
      if (sameShift(s.shift, there)) return { action: 'none' };
      return adopt();
    }
    if (s.shift) {
      if (there && there.start !== s.shift.start && there.updatedAt > s.shiftChangedAt) return adopt(); // neuerer Dienst von einem anderen Gerät
      if (there && there.start === s.shift.start && there.updatedAt > s.shift.updatedAt) return adopt(); // neuere Änderung desselben Dienstes
      if (sameShift(s.shift, there)) {
        s.shiftDirty = false;
        this.save();
        return { action: 'none' };
      }
      return { action: 'set', value: cloudShift(s.shift) };
    }
    // Hier wurde der Dienst beendet.
    if (there && there.updatedAt > s.shiftChangedAt) return adopt(); // danach kam woanders noch eine Eingabe
    if (there) return { action: 'remove' };
    s.shiftDirty = false;
    this.save();
    return { action: 'none' };
  }

  // ---------------------------------------------------------------- Abgleich: Sicherung der Schichten

  /** Einträge, die noch ins Konto müssen: { "<start>": Eintrag }. */
  dirtyHistory() {
    const out = {};
    for (const [key, entry] of Object.entries(this.state.history)) {
      if (entry.dirty) out[key] = cloudEntry(entry);
    }
    return out;
  }

  /** Diese Einträge sind im Konto angekommen (nur abhaken, was sich seitdem nicht geändert hat). */
  confirmHistory(written) {
    const s = this.state;
    let changed = false;
    for (const [key, value] of Object.entries(written)) {
      const entry = s.history[key];
      if (entry && entry.dirty && sameEntry(entry, value)) {
        delete entry.dirty;
        changed = true;
      }
    }
    if (changed) this.save();
  }

  confirmDelete(start) {
    const s = this.state;
    if (!s.deletes.includes(start)) return;
    s.deletes = s.deletes.filter((value) => value !== start);
    this.save();
  }

  /**
   * Übernimmt die Sicherung aus dem Konto (`remote` = Inhalt von /history/<uid> oder null):
   * Was hier fehlt, kommt dazu (neues Gerät, Neuinstallation, zweites Gerät). Ein eigener, noch
   * nicht übertragener Eintrag hat Vorrang. Nichts wird hier gelöscht, nur weil es im Konto fehlt –
   * es wird stattdessen wieder gesichert.
   * `runningStart` = Beginn des Dienstes, der laut Konto gerade läuft (oder null).
   * Liefert die Zahl der neu hinzugekommenen Schichten.
   */
  mergeRemoteHistory(remote, runningStart = null) {
    const s = this.state;
    let added = 0;
    let changed = false;
    for (const [key, value] of Object.entries(remote && typeof remote === 'object' ? remote : {})) {
      if (!isEntry(key, value)) continue;
      if (s.deletes.includes(value.start)) continue; // wird gerade zurückgenommen
      // Dieser Dienst läuft laut Konto (wieder): Sein Ende wurde auf einem anderen Gerät
      // zurückgenommen, der Eintrag in der Sicherung verschwindet gleich.
      if (runningStart !== null && value.start === runningStart) continue;
      const local = s.history[key];
      if (local && (local.dirty || sameEntry(local, value))) continue;
      s.history[key] = entryOf(value);
      if (!local) added += 1;
      changed = true;
      // Der hier noch laufende Dienst wurde woanders beendet (anderes Gerät oder automatisches Dienstende).
      if (s.shift && s.shift.start === value.start) {
        s.shift = null;
        s.shiftDirty = false;
        s.hints = null;
      }
    }
    // Was hier als gesichert gilt, im Konto aber fehlt, wird erneut gesichert (zum Beispiel
    // nachdem das Konto gelöscht und neu angelegt wurde).
    const there = remote && typeof remote === 'object' ? remote : {};
    for (const [key, entry] of Object.entries(s.history)) {
      if (!entry.dirty && !isEntry(key, there[key])) {
        entry.dirty = true;
        changed = true;
      }
    }
    if (changed) this.save();
    return added;
  }

  // ---------------------------------------------------------------- Abgleich: Status für Freunde

  /** Dienstbeginn, der unter /status stehen soll, oder null. */
  wantedStatus(now) {
    const s = this.state;
    if (!this.accountComplete()) return null;
    return desiredStatus(s.visible, s.shift ? s.shift.start : null, now);
  }

  setStatusSince(since) {
    if (this.state.statusSince === since) return;
    this.state.statusSince = since;
    this.save();
  }

  setPush(push) {
    const s = this.state;
    const next = { ...s.push, ...push };
    if (JSON.stringify(next) === JSON.stringify(s.push)) return;
    s.push = next;
    this.save();
  }

  /**
   * Wartet noch etwas auf die Übertragung ins Konto? (Nur sinnvoll, wenn jemand angemeldet ist.)
   */
  hasPending(now) {
    const s = this.state;
    if (s.shiftDirty || s.deletes.length > 0 || s.visibleDirty || s.notifyDirty) return true;
    if (s.categories.dirty && s.categories.updatedAt > 0) return true;
    if (Object.values(s.history).some((entry) => entry.dirty)) return true;
    if (this.accountComplete() && this.wantedStatus(now) !== s.statusSince) return true;
    return false;
  }
}
