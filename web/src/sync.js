// Abgleich zwischen dem Stand auf dem Gerät (store.js) und dem Konto in der Datenbank.
//
// Maßgeblich ist, was auf dem Gerät eingegeben wurde – mit der Uhrzeit des Geräts im Moment der
// Eingabe. Der Abgleich rechnet bei jedem Lauf neu aus, was im Konto stehen soll, und hakt erst
// ab, was der Server bestätigt hat. Deshalb darf er beliebig oft und in beliebiger Reihenfolge
// laufen: nach jeder Eingabe, beim Öffnen der Seite, sobald wieder Internet da ist. Was ohne
// Verbindung liegen bleibt, wird später nachgeliefert – auch wenn die Seite dazwischen zu war.
//
// Reihenfolge je Lauf (das Eiligste zuerst): laufender Dienst → Status für Freunde →
// Einstellungen (Freunde, Unterkategorien) → Sicherung der Schichten (hoch und herunter) →
// dieses Gerät als Empfänger von Benachrichtigungen.
import { OK, DENIED, RETRY, SERVER_TIME } from './rest.js';
import { notifyMode } from './friendsmath.js';

/** So oft wird die Sicherung ohne besonderen Anlass erneut aus dem Konto gelesen. */
export const HISTORY_REFRESH_MS = 10 * 60_000;
/** So oft wird der Geräte-Eintrag aufgefrischt, solange die Seite offen bleibt. */
export const DEVICE_REFRESH_MS = 24 * 60 * 60_000;
/**
 * Fassung dieser App im Geräte-Eintrag: welche Push-Nachrichten ihr Service Worker kennt. Ab 2
 * schickt der Push-Dienst auch "… ist nicht mehr im Dienst", ab 3 die Erinnerung an den
 * Tagesabschluss am EC-Gerät (ältere würden sie still verwerfen).
 */
export const DEVICE_VERSION = 3;
/** Wartezeiten nach einem gescheiterten Lauf (kein Netz); der letzte Wert gilt für alle weiteren. */
export const RETRY_DELAYS_MS = [5_000, 15_000, 30_000, 60_000, 120_000];
/** So viele Schichten gehen höchstens in einen Schreibzugriff. */
const HISTORY_CHUNK = 200;
/** Wartezeiten, wenn der Eintrag einer woanders beendeten Schicht noch nicht im Konto steht. */
const EXPECT_DELAYS_MS = [3_000, 10_000, 30_000];

function isRemoteShift(value) {
  return !!value && typeof value === 'object' && Number.isInteger(value.start) &&
    Number.isInteger(value.pannen) && Number.isInteger(value.updatedAt);
}

export class Sync {
  /**
   * @param {object} options
   * @param {import('./store.js').Store} options.store
   * @param {ReturnType<import('./rest.js').createRest>} options.rest
   * @param {() => number} [options.now]
   * @param {{ fid: () => Promise<string|null>, wanted: () => boolean }} [options.device]
   *        Benachrichtigungen: `wanted` = auf diesem Gerät eingeschaltet und erlaubt,
   *        `fid` = meldet das Gerät bei Googles Push-Dienst an und liefert seine Kennung.
   * @param {(sync: Sync) => void} [options.onChange]  nach jedem Lauf (für die Anzeige)
   */
  constructor({ store, rest, now = () => Date.now(), device = null, onChange = null, timers = globalThis }) {
    this.store = store;
    this.rest = rest;
    this.now = now;
    this.device = device;
    this.onChange = onChange;
    this.timers = timers;
    this.uid = null;
    this.running = false;
    this.wanted = false;
    this.timer = null;
    this.failures = 0;
    this.reset();
  }

  reset() {
    this.historyAt = 0;
    this.categoriesAt = 0;
    this.deviceAt = 0;
    this.accountLoaded = false;
    /** Einträge, die der Server abgelehnt hat (bis zum nächsten Öffnen der Seite nicht erneut versuchen). */
    this.blocked = new Set();
    this.blockedShift = null;
    /** 'denied', wenn der Server im letzten Lauf etwas abgelehnt hat. */
    this.problem = null;
    /** true, wenn der letzte Lauf am Netz gescheitert ist. */
    this.offline = false;
    /** Zahl der Schichten, die aus dem Konto auf dieses Gerät geholt wurden (für einen Hinweis). */
    this.restored = 0;
    this.expect = null;
    this.expectTries = 0;
    /** Zeitpunkt des letzten vollständig gelungenen Laufs. */
    this.lastDoneAt = 0;
  }

  /** Jemand hat sich angemeldet (uid) oder abgemeldet (null). */
  setUser(uid) {
    if (this.uid === uid) return;
    this.uid = uid;
    this.reset();
    this.failures = 0;
    this.store.setUser(uid);
    if (uid) this.request();
    else this.emit();
  }

  /** Abgleich anstoßen (mehrere Aufrufe kurz nacheinander ergeben einen Lauf). */
  request(delayMs = 0) {
    if (!this.uid) return;
    this.wanted = true;
    if (this.running) return;
    if (this.timer !== null) this.timers.clearTimeout(this.timer);
    this.timer = this.timers.setTimeout(() => {
      this.timer = null;
      this.loop();
    }, delayMs);
  }

  /** Die Sicherung beim nächsten Lauf auf jeden Fall neu aus dem Konto lesen. */
  refreshHistory() {
    this.historyAt = 0;
    this.request();
  }

  /** Führt sofort einen Lauf aus und wartet auf sein Ende (für Tests, Abmelden und Löschen). */
  async flush() {
    if (this.timer !== null) {
      this.timers.clearTimeout(this.timer);
      this.timer = null;
    }
    this.wanted = true;
    await this.loop();
    return this.lastResult === true;
  }

  async loop() {
    if (this.running) return this.current;
    this.running = true;
    this.current = (async () => {
      try {
        let rounds = 0;
        while (this.wanted && this.uid && rounds < 6) {
          rounds += 1;
          this.wanted = false;
          let done = false;
          try {
            done = await this.runOnce(this.uid);
          } catch (e) {
            // Ein Programmfehler darf den Abgleich nicht für immer anhalten.
            done = false;
            this.lastError = e;
          }
          this.lastResult = done;
          if (!done) {
            this.offline = true;
            const delay = RETRY_DELAYS_MS[Math.min(this.failures, RETRY_DELAYS_MS.length - 1)];
            this.failures += 1;
            this.running = false;
            this.request(delay);
            this.running = true;
            break;
          }
          this.offline = false;
          this.failures = 0;
          this.lastDoneAt = this.now();
        }
      } finally {
        this.running = false;
        this.emit();
      }
    })();
    return this.current;
  }

  emit() {
    if (this.onChange) this.onChange(this);
  }

  /**
   * Ein Lauf. Liefert false, wenn etwas am Netz gescheitert ist und später noch einmal versucht
   * werden soll.
   */
  async runOnce(uid) {
    const gone = () => this.uid !== uid;
    this.problem = null;

    if (!(await this.loadAccount(uid))) return false;
    if (gone()) return true;

    const shift = await this.syncShift(uid);
    if (shift.outcome === RETRY) return false;
    if (gone()) return true;

    if (!(await this.syncStatus(uid))) return false;
    if (gone()) return true;
    if (!(await this.syncSettings(uid))) return false;
    if (gone()) return true;
    if (!(await this.syncCategories(uid))) return false;
    if (gone()) return true;
    if (!(await this.syncHistory(uid, shift.remoteStart))) return false;
    if (gone()) return true;
    // Hat die Sicherung den laufenden Dienst beendet, ist auch der Status neu zu bewerten.
    if (!(await this.syncStatus(uid))) return false;
    if (gone()) return true;
    if (!(await this.syncDevice(uid))) return false;
    return true;
  }

  // ------------------------------------------------------------------ Konto

  /** Einmal je Sitzung: Freundescode, Name und Einstellungen aus dem Konto lesen. */
  async loadAccount(uid) {
    if (this.accountLoaded) return true;
    const user = await this.rest.get('users/' + uid);
    if (user.outcome === RETRY) return false;
    if (user.outcome === DENIED) {
      this.problem = DENIED;
      return true;
    }
    const name = await this.rest.get('profiles/' + uid + '/name');
    if (name.outcome === RETRY) return false;
    if (this.uid !== uid) return true;
    const data = user.data && typeof user.data === 'object' ? user.data : {};
    this.store.setAccount({
      code: typeof data.code === 'string' ? data.code : null,
      name: name.outcome === OK && typeof name.data === 'string' ? name.data : null,
    });
    this.store.applyRemoteSettings(
      typeof data.visible === 'boolean' ? data.visible : undefined,
      typeof data.notify === 'string' ? notifyMode(data.notify) : undefined,
    );
    this.accountLoaded = true;
    return true;
  }

  // ------------------------------------------------------------------ Laufender Dienst

  async syncShift(uid) {
    const store = this.store;
    const path = 'shift/' + uid;
    const before = store.state.shift ? store.state.shift.start : null;
    const read = await this.rest.get(path);
    if (read.outcome === RETRY) return { outcome: RETRY, remoteStart: null };
    if (read.outcome === DENIED) {
      this.problem = DENIED;
      return { outcome: DENIED, remoteStart: null };
    }
    let remote = isRemoteShift(read.data) ? read.data : null;
    let settled = false;
    for (let i = 0; i < 4 && !settled; i++) {
      if (this.uid !== uid) return { outcome: OK, remoteStart: null };
      const action = store.reconcileShift(remote);
      if (action.action === 'none') {
        settled = true;
      } else if (action.action === 'set') {
        const text = JSON.stringify(action.value);
        if (this.blockedShift === text) {
          this.problem = DENIED;
          break;
        }
        const write = await this.rest.put(path, action.value);
        if (write.outcome === RETRY) return { outcome: RETRY, remoteStart: null };
        if (write.outcome === DENIED) {
          // Zum Beispiel weicht die Uhr des Geräts zu stark von der des Servers ab.
          this.blockedShift = text;
          this.problem = DENIED;
          break;
        }
        remote = action.value;
      } else {
        const write = await this.rest.remove(path);
        if (write.outcome === RETRY) return { outcome: RETRY, remoteStart: null };
        if (write.outcome === DENIED) {
          this.problem = DENIED;
          break;
        }
        remote = null;
      }
    }
    if (!settled && this.problem === null) this.wanted = true; // währenddessen kam eine weitere Eingabe

    // Der Dienst, der hier lief, wurde woanders beendet: Sein Eintrag kommt mit der Sicherung.
    const after = store.state.shift ? store.state.shift.start : null;
    if (before !== null && before !== after && !store.state.history[String(before)]) {
      this.expect = before;
      this.expectTries = 0;
      this.historyAt = 0;
    }
    return { outcome: OK, remoteStart: remote ? remote.start : null };
  }

  // ------------------------------------------------------------------ Status für Freunde

  async syncStatus(uid) {
    const store = this.store;
    const path = 'status/' + uid;
    const wanted = store.wantedStatus(this.now());
    const published = store.state.statusSince;
    if (wanted !== null && wanted !== published) {
      const write = await this.rest.put(path, { state: 'onDuty', since: wanted });
      if (write.outcome === RETRY) return false;
      if (write.outcome === OK) store.setStatusSince(wanted);
      else this.problem = DENIED;
    } else if (wanted === null && published !== null) {
      // Entfernt wird nur der Status dieses Dienstes – nicht einer, den inzwischen ein anderes
      // Gerät desselben Kontos (zum Beispiel das Android-Handy) für seinen Dienst gesetzt hat.
      const read = await this.rest.get(path);
      if (read.outcome === RETRY) return false;
      if (read.outcome === OK && read.data && read.data.since === published) {
        const write = await this.rest.remove(path);
        if (write.outcome === RETRY) return false;
      }
      if (this.uid === uid) store.setStatusSince(null);
    }
    return true;
  }

  // ------------------------------------------------------------------ Einstellungen

  async syncSettings(uid) {
    const store = this.store;
    if (!store.accountComplete()) return true;
    if (store.state.visibleDirty) {
      const value = store.state.visible;
      const write = await this.rest.put('users/' + uid + '/visible', value);
      if (write.outcome === RETRY) return false;
      if (write.outcome === OK) store.confirmSettings(value, null);
      else this.problem = DENIED;
    }
    if (store.state.notifyDirty) {
      const value = store.state.notify;
      const write = await this.rest.put('users/' + uid + '/notify', value);
      if (write.outcome === RETRY) return false;
      if (write.outcome === OK) store.confirmSettings(null, value);
      else this.problem = DENIED;
    }
    return true;
  }

  // ------------------------------------------------------------------ Unterkategorien

  /**
   * Welche Unterkategorien gezählt werden, steht auch im Konto (/settings/<uid>) – so gelten sie
   * auf allen Geräten und kommen nach einer Neuinstallation zurück. Die jüngere Änderung gewinnt
   * (Uhrzeit des Geräts, auf dem sie gemacht wurde). Gelesen wird so oft wie die Sicherung und
   * immer, bevor eine eigene Änderung hochgeladen wird.
   */
  async syncCategories(uid) {
    const store = this.store;
    const now = this.now();
    const pending = store.state.categories.dirty;
    if (!pending && this.categoriesAt !== 0 && now - this.categoriesAt < HISTORY_REFRESH_MS) return true;
    const path = 'settings/' + uid;
    const read = await this.rest.get(path);
    if (read.outcome === RETRY) return false;
    if (this.uid !== uid) return true;
    if (read.outcome === DENIED) {
      this.problem = DENIED;
      return true;
    }
    store.applyRemoteCategories(read.data);
    this.categoriesAt = now;
    const value = store.state.categories.dirty ? store.cloudCategories() : null;
    if (!value) return true;
    const write = await this.rest.put(path, value);
    if (write.outcome === RETRY) return false;
    if (this.uid !== uid) return true;
    if (write.outcome === OK) store.confirmCategories(value);
    else this.problem = DENIED;
    return true;
  }

  // ------------------------------------------------------------------ Sicherung der Schichten

  async syncHistory(uid, remoteShiftStart) {
    const store = this.store;
    const base = 'history/' + uid;

    // 1. Zurückgenommene Dienstenden: die Sicherung dieses Eintrags wieder entfernen.
    for (const start of [...store.state.deletes]) {
      const write = await this.rest.remove(base + '/' + start);
      if (write.outcome === RETRY) return false;
      if (this.uid !== uid) return true;
      store.confirmDelete(start);
    }

    // 2. Abgeschlossene Schichten sichern, die noch nicht im Konto stehen.
    const dirty = store.dirtyHistory();
    const keys = Object.keys(dirty).filter((key) => !this.blocked.has(key + JSON.stringify(dirty[key]))).sort();
    for (let i = 0; i < keys.length; i += HISTORY_CHUNK) {
      const chunk = {};
      for (const key of keys.slice(i, i + HISTORY_CHUNK)) chunk[key] = dirty[key];
      const write = await this.rest.patch(base, chunk);
      if (write.outcome === RETRY) return false;
      if (this.uid !== uid) return true;
      if (write.outcome === OK) {
        store.confirmHistory(chunk);
        continue;
      }
      // Abgelehnt: einzeln versuchen, damit ein einzelner unzulässiger Eintrag nicht alle aufhält.
      for (const [key, value] of Object.entries(chunk)) {
        const single = Object.keys(chunk).length === 1 ? write : await this.rest.put(base + '/' + key, value);
        if (single.outcome === RETRY) return false;
        if (this.uid !== uid) return true;
        if (single.outcome === OK) {
          store.confirmHistory({ [key]: value });
        } else {
          this.blocked.add(key + JSON.stringify(value));
          this.problem = DENIED;
        }
      }
    }

    // 3. Sicherung aus dem Konto holen: neues Gerät, Neuinstallation, zweites Gerät.
    const now = this.now();
    if (this.historyAt === 0 || now - this.historyAt >= HISTORY_REFRESH_MS) {
      const read = await this.rest.get(base);
      if (read.outcome === RETRY) return false;
      if (this.uid !== uid) return true;
      if (read.outcome === OK) {
        const hadShift = !!store.state.shift;
        this.restored += store.mergeRemoteHistory(read.data, remoteShiftStart);
        this.historyAt = now;
        if (hadShift && !store.state.shift) this.wanted = true;
        if (this.expect !== null) {
          if (store.state.history[String(this.expect)] || this.expectTries >= EXPECT_DELAYS_MS.length) {
            this.expect = null;
          } else {
            // Das andere Gerät hat den Dienst schon abgemeldet, den Eintrag aber noch nicht gesichert.
            const delay = EXPECT_DELAYS_MS[this.expectTries];
            this.expectTries += 1;
            this.timers.setTimeout(() => this.refreshHistory(), delay);
          }
        }
      } else {
        this.problem = DENIED;
      }
    }
    return true;
  }

  // ------------------------------------------------------------------ Benachrichtigungen

  /**
   * Trägt dieses Gerät als Empfänger von Benachrichtigungen ein (oder wieder aus). Adresse ist
   * die Installations-Kennung (FID), die Firebase dem Browser gibt – sie ist zugleich der
   * Schlüssel des Eintrags unter /users/<uid>/devices.
   */
  async syncDevice(uid) {
    const store = this.store;
    const push = store.state.push;
    const uploaded = push.uploaded;
    const mine = (entry) => typeof entry === 'string' && entry.startsWith(uid + '/');

    if (!this.device || !this.device.wanted()) {
      // Ausgeschaltet oder vom Browser nicht (mehr) erlaubt: Eintrag wieder entfernen.
      if (mine(uploaded)) {
        const write = await this.rest.remove('users/' + uid + '/devices/' + uploaded.slice(uid.length + 1));
        if (write.outcome === RETRY) return false;
      }
      if (uploaded !== null && this.uid === uid) store.setPush({ uploaded: null });
      return true;
    }

    const now = this.now();
    const entered = push.fid !== null && uploaded === uid + '/' + push.fid;
    // Einmal je Öffnen der Seite (und danach täglich) wird der Eintrag aufgefrischt. So heilt
    // er sich von selbst, falls er auf dem Server verloren ging.
    if (entered && this.deviceAt !== 0 && now - this.deviceAt < DEVICE_REFRESH_MS) return true;

    let fid = null;
    try {
      fid = await this.device.fid();
    } catch (e) {
      fid = null;
    }
    if (this.uid !== uid) return true;
    if (!fid) return true; // Anmeldung beim Push-Dienst gerade nicht möglich – beim nächsten Lauf wieder
    const wanted = uid + '/' + fid;
    const write = await this.rest.put('users/' + uid + '/devices/' + fid, { platform: 'web', v: DEVICE_VERSION, updatedAt: SERVER_TIME });
    if (write.outcome === RETRY) return entered;
    if (this.uid !== uid) return true;
    if (write.outcome === DENIED) {
      this.problem = DENIED;
      return true;
    }
    store.setPush({ fid, uploaded: wanted });
    this.deviceAt = now;
    // Der Browser hat eine neue Kennung bekommen: den alten Eintrag wegräumen.
    if (mine(uploaded) && uploaded !== wanted) {
      await this.rest.remove('users/' + uid + '/devices/' + uploaded.slice(uid.length + 1));
    }
    return true;
  }

  /**
   * Vor dem Abmelden: zurücknehmen, was dieses Gerät gesetzt hat (Status, Geräte-Eintrag).
   * Liefert false, wenn das gerade nicht geht (kein Internet) – dann bleibt man angemeldet.
   */
  async retire() {
    const uid = this.uid;
    if (!uid) return true;
    if (this.timer !== null) {
      this.timers.clearTimeout(this.timer);
      this.timer = null;
    }
    if (this.running) await this.current;
    const store = this.store;
    const published = store.state.statusSince;
    if (published !== null) {
      const read = await this.rest.get('status/' + uid);
      if (read.outcome === RETRY) return false;
      if (read.outcome === OK && read.data && read.data.since === published) {
        const write = await this.rest.remove('status/' + uid);
        if (write.outcome === RETRY) return false;
      }
      store.setStatusSince(null);
    }
    const uploaded = store.state.push.uploaded;
    if (typeof uploaded === 'string' && uploaded.startsWith(uid + '/')) {
      const write = await this.rest.remove('users/' + uid + '/devices/' + uploaded.slice(uid.length + 1));
      if (write.outcome === RETRY) return false;
    }
    store.setPush({ uploaded: null });
    return true;
  }

  /** Wartet auf Übertragung: etwas steht aus und der Server hat es nicht abgelehnt. */
  pending() {
    return !!this.uid && this.store.hasPending(this.now());
  }
}
