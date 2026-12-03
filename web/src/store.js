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
import { AUTO_END_MS, HALF_MS, LAST_HOUR_MS, SECOND_BREAK_MS, PANNEN_MAX, evaluate } from './shiftmath.js';
import { desiredStatus, notifyMode } from './friendsmath.js';

export const STORAGE_KEY = 'dz.state.v1';

export function emptyState() {
  return {
    v: 1,
    /** Laufender Dienst: { start, pannen, updatedAt } oder null. */
    shift: null,
    /** Der laufende Dienst (oder sein Ende) ist noch nicht im Konto angekommen. */
    shiftDirty: false,
    /** Uhrzeit der letzten eigenen Änderung am laufenden Dienst (Beginn, Zähler, Ende). */
    shiftChangedAt: 0,
    /** Abgeschlossene Schichten: Dienstbeginn → { start, end, pannen, auto?, dirty? }. */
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

/** Bringt einen gelesenen Stand in Ordnung (unbekannte oder kaputte Teile fallen weg). */
export function sanitize(raw) {
  const state = emptyState();
  if (!raw || typeof raw !== 'object' || raw.v !== 1) return state;
  if (isShift(raw.shift)) state.shift = { start: raw.shift.start, pannen: raw.shift.pannen, updatedAt: raw.shift.updatedAt };
  state.shiftDirty = raw.shiftDirty === true;
  state.shiftChangedAt = Number.isInteger(raw.shiftChangedAt) ? raw.shiftChangedAt : 0;
  for (const [key, value] of Object.entries(raw.history && typeof raw.history === 'object' ? raw.history : {})) {
    if (!isEntry(key, value)) continue;
    const entry = { start: value.start, end: value.end, pannen: value.pannen };
    if (value.auto === true) entry.auto = true;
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
  }
  state.uid = typeof raw.uid === 'string' && raw.uid ? raw.uid : null;
  state.visible = raw.visible !== false;
  state.visibleDirty = raw.visibleDirty === true;
  state.notify = notifyMode(raw.notify);
  state.notifyDirty = raw.notifyDirty === true;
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
  const value = { start: entry.start, end: entry.end, pannen: entry.pannen };
  if (entry.auto) value.auto = true;
  return value;
}

function sameEntry(a, b) {
  return !!a && !!b && a.start === b.start && a.end === b.end && a.pannen === b.pannen && !!a.auto === !!b.auto;
}

function sameShift(a, b) {
  if (!a || !b) return !a && !b;
  return a.start === b.start && a.pannen === b.pannen && a.updatedAt === b.updatedAt;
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
    s.shift = { start: now, pannen: 0, updatedAt: now }; // Pannen-Zähler beginnt bei 0
    s.shiftDirty = true;
    s.shiftChangedAt = now;
    s.hints = { start: now, half: false, lastHour: false, secondBreak: false };
    this.save();
    return s.shift;
  }

  /** Dienstende. Liefert den Eintrag der abgeschlossenen Schicht oder null, wenn keine lief. */
  endShift(now, auto = false) {
    const s = this.state;
    const shift = s.shift;
    if (!shift) return null;
    // Nie vor dem Beginn und nie später als das automatische Dienstende (10:45 Stunden danach).
    const end = Math.min(Math.max(now, shift.start), shift.start + AUTO_END_MS);
    const entry = { start: shift.start, end, pannen: shift.pannen, dirty: true };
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
    s.shift = { start, pannen: entry.pannen, updatedAt: now };
    s.shiftDirty = true;
    s.shiftChangedAt = now;
    // Was vor dem Dienstende schon fällig war, wird nicht noch einmal gemeldet – alles Spätere schon.
    const elapsed = Math.max(0, now - start);
    s.hints = { start, half: elapsed >= HALF_MS, lastHour: elapsed >= LAST_HOUR_MS, secondBreak: elapsed >= SECOND_BREAK_MS };
    this.tick(now); // falls inzwischen sogar das automatische Dienstende erreicht ist
    this.save();
    return true;
  }

  /** Pannen-Zähler des laufenden Dienstes ändern (+1 / -1), nie unter 0. */
  changePannen(delta, now) {
    const s = this.state;
    if (!s.shift) return false;
    const next = Math.min(PANNEN_MAX, Math.max(0, s.shift.pannen + delta));
    if (next === s.shift.pannen) return false;
    s.shift = { start: s.shift.start, pannen: next, updatedAt: Math.max(now, s.shift.start) };
    s.shiftDirty = true;
    s.shiftChangedAt = now;
    this.save();
    return true;
  }

  /**
   * Prüft den laufenden Dienst: 10:45 Stunden nach Beginn (10 Stunden Arbeitszeit + 45 Minuten
   * Pause) wird er automatisch beendet, fällige Hinweise werden gemeldet. Darf beliebig oft
   * aufgerufen werden.
   * Ergebnis: { autoEnded: Eintrag | null, half, lastHour, secondBreak } (true = jetzt anzeigen)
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
    if (tick.markHalf || tick.markLastHour || tick.markSecondBreak || s.hints !== hints) {
      s.hints = {
        start: s.shift.start,
        half: hints.half || tick.markHalf,
        lastHour: hints.lastHour || tick.markLastHour,
        secondBreak: hints.secondBreak === true || tick.markSecondBreak,
      };
      result.half = tick.sendHalf;
      result.lastHour = tick.sendLastHour;
      result.secondBreak = tick.sendSecondBreak;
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
    const there = isShift(remote) ? { start: remote.start, pannen: remote.pannen, updatedAt: remote.updatedAt } : null;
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
      return { action: 'set', value: { ...s.shift } };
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
      s.history[key] = cloudEntry(value);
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
    if (Object.values(s.history).some((entry) => entry.dirty)) return true;
    if (this.accountComplete() && this.wantedStatus(now) !== s.statusSince) return true;
    return false;
  }
}
