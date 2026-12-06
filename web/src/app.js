// Oberfläche der Web-App: verbindet die Anzeige (static/index.html) mit dem Stand auf dem Gerät
// (store.js), dem Abgleich (sync.js) und den Freunde-Funktionen (friends.js).
import { signOut, deleteUser } from '@firebase/auth';
import { APP_VERSION, DEV, WHATS_NEW } from './config.js';
import { Store, STORAGE_KEY } from './store.js';
import { Sync } from './sync.js';
import { auth, rest, onUser, watch, watchConnected, setLive } from './cloud.js';
import * as friendsApi from './friends.js';
import { RejectedError, OfflineError } from './friends.js';
import * as M from './shiftmath.js';
import * as FM from './friendsmath.js';
import * as T from './tally.js';
import { startLogin, completeLogin, devSignIn } from './login.js';
import * as push from './push.js';

const $ = (id) => document.getElementById(id);

const TEXT = {
  offline: 'Keine Verbindung zum Server. Bitte Internetverbindung prüfen.',
  writeFailed: 'Das hat nicht geklappt. Bitte noch einmal versuchen.',
  requestRejected: 'Diesen Code gibt es nicht – oder ihr seid schon befreundet.',
  syncPending: 'Wird synchronisiert, sobald Verbindung besteht',
  syncDenied: 'Der Server hat einen Teil der Daten nicht angenommen. Bitte prüfe Datum und Uhrzeit dieses Geräts.',
  loginScope: 'Die Anmeldung öffnet Googles Anmeldeseite; danach geht es von selbst zurück in die App.',
};

const VIEWS = {
  home: { hash: '', title: 'Dienstzeit Tracker' },
  history: { hash: '#historie', title: 'Historie' },
  detail: { hash: '#aufschluesselung', title: 'Aufschlüsselung' },
  settings: { hash: '#einstellungen', title: 'Einstellungen' },
  friends: { hash: '#freunde', title: 'Freunde im Dienst' },
  account: { hash: '#konto', title: 'Konto und Sicherung' },
  help: { hash: '#hilfe', title: 'Hilfe' },
};

const RETURN_KEY = 'dz.returnTo';
const INSTALL_HINT_KEY = 'dz.installHint';
/** Innerhalb dieser Zeit nach einer Anmeldung lässt Firebase das Löschen des Kontos direkt zu. */
const RECENT_LOGIN_MS = 4 * 60_000;
/** Erst nach dieser Zeit erscheint der Hinweis „wird synchronisiert“ (bei gutem Netz gar nicht). */
const PENDING_HINT_MS = 2_500;
const HIDDEN_DISCONNECT_MS = 30_000;

/** Meldet dem Auffangnetz (static/assets/alt.js), ob die App gestartet ist. */
const boot = window.__dzBoot || { state: '', fail() {} };

const store = new Store(window.localStorage);
const sync = new Sync({
  store,
  rest,
  device: {
    wanted: () => store.state.push.wanted && push.permission() === 'granted',
    fid: () => push.ensureRegistered(),
  },
  onChange: () => scheduleRender(),
});

const ui = {
  view: 'home',
  /** undefined = noch unbekannt, null = nicht angemeldet, sonst { uid } */
  user: undefined,
  /** Eigenes Konto laut Datenbank (null, solange nicht geladen). */
  account: null,
  /** Freunde laut Datenbank (null, solange nicht geladen). */
  friends: null,
  incoming: [],
  connected: false,
  working: false,
  leaving: false,
  loginBusy: false,
  /** Beginn des vorherigen Dienstes, solange die Frage „Gehört das zum vorherigen Dienst?“ offen ist. */
  continueFrom: null,
  pendingSince: 0,
  updateReady: false,
  shiftLockUntil: 0,
  restoredShown: 0,
  /** Offene Aufschlüsselung: { area: 'pannen' | 'mitglieder', start: null (laufender Dienst) | Dienstbeginn einer Schicht }. */
  detail: null,
};

// ------------------------------------------------------------------ kleine Helfer

function el(tag, props = {}, children = []) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (key === 'class') node.className = value;
    else if (key === 'text') node.textContent = value;
    else if (key === 'onclick') node.addEventListener('click', value);
    else node.setAttribute(key, value);
  }
  for (const child of children) if (child) node.append(child);
  return node;
}

function setText(id, text) {
  const node = $(id);
  if (node.textContent !== text) node.textContent = text;
}

function show(id, visible) {
  $(id).hidden = !visible;
}

let toastTimer = null;
function toast(text, { action = null, onAction = null, ms = 4500 } = {}) {
  setText('toastText', text);
  const button = $('toastAction');
  button.hidden = !action;
  button.textContent = action || '';
  button.onclick = () => {
    hideToast();
    if (onAction) onAction();
  };
  show('toast', true);
  clearTimeout(toastTimer);
  toastTimer = setTimeout(hideToast, ms);
}
function hideToast() {
  clearTimeout(toastTimer);
  show('toast', false);
}

/**
 * Rückfrage bzw. Eingabe. Liefert bei „OK“ true (oder den eingegebenen Text), sonst null.
 * `validate(text)` liefert eine Fehlermeldung oder null.
 */
function ask({ title, text = '', ok = 'OK', cancel = 'Abbrechen', input = null, validate = null }) {
  return new Promise((resolve) => {
    const dialog = $('dialog');
    setText('dialogTitle', title);
    setText('dialogText', text);
    show('dialogText', !!text);
    show('dialogField', !!input);
    show('dialogError', false);
    if (input) {
      setText('dialogLabel', input.label);
      $('dialogInput').value = input.value || '';
    }
    $('dialogOk').textContent = ok;
    $('dialogCancel').textContent = cancel;
    show('dialogCancel', cancel !== null);
    // iPhones vor iOS 15.4 kennen <dialog> nicht: Dort zeigt und verbirgt die App das Fenster selbst.
    const native = typeof dialog.showModal === 'function';
    const finish = (value) => {
      dialog.onclose = null;
      $('dialogOk').onclick = null;
      $('dialogCancel').onclick = null;
      if (native) {
        if (dialog.open) dialog.close();
      } else {
        dialog.removeAttribute('open');
        dialog.classList.remove('plain');
        show('dialogShade', false);
      }
      resolve(value);
    };
    $('dialogCancel').onclick = () => finish(null);
    $('dialogOk').onclick = (event) => {
      event.preventDefault();
      if (!input) return finish(true);
      const value = $('dialogInput').value;
      const problem = validate ? validate(value) : null;
      if (problem) {
        setText('dialogError', problem);
        show('dialogError', true);
        return undefined;
      }
      return finish(value);
    };
    dialog.onclose = () => finish(null);
    if (native) {
      dialog.showModal();
    } else {
      show('dialogShade', true);
      dialog.classList.add('plain');
      dialog.setAttribute('open', '');
    }
    if (input) $('dialogInput').focus();
  });
}

function info(title, text) {
  return ask({ title, text, cancel: null });
}

// ------------------------------------------------------------------ Seitenwechsel

function viewFromHash() {
  const hash = location.hash;
  for (const [name, view] of Object.entries(VIEWS)) {
    // Die Aufschlüsselung braucht ihren Bereich – nach einem Neuladen ist er nicht mehr bekannt.
    if (view.hash && view.hash === hash) return name === 'detail' && !ui.detail ? 'home' : name;
  }
  return 'home';
}

/** Öffnet eine Unterseite (ein Schritt weiter; „Zurück“ führt wieder hierher). */
function navigate(view) {
  if (view === ui.view) return;
  if (view === 'home') return goHome();
  history.pushState({ inApp: true }, '', '/' + VIEWS[view].hash);
  return showView(view);
}

/** Ein Schritt zurück – wie die Zurück-Taste des Browsers. */
function goBack() {
  if (history.state && history.state.inApp) history.back(); // die Anzeige folgt über „popstate“
  else goHome();
}

function goHome() {
  history.replaceState(null, '', '/');
  showView('home');
}

function showView(view) {
  ui.view = view;
  for (const name of Object.keys(VIEWS)) show('view-' + name, name === view);
  const title = view === 'detail' ? detailTitle() : VIEWS[view].title;
  setText('barTitle', title);
  document.title = view === 'home' ? 'Dienstzeit Tracker' : title + ' – Dienstzeit Tracker';
  show('backButton', view !== 'home');
  show('helpButton', view === 'home');
  show('friendsBarButton', view === 'home');
  show('settingsBarButton', view === 'home');
  window.scrollTo(0, 0);
  render();
}

// ------------------------------------------------------------------ Anzeige

let renderQueued = false;
function scheduleRender() {
  if (renderQueued) return;
  renderQueued = true;
  requestAnimationFrame(() => {
    renderQueued = false;
    render();
  });
}

function render() {
  const now = Date.now();
  renderHints(now);
  renderRequestBadge();
  if (ui.view === 'home') renderHome(now);
  else if (ui.view === 'history') renderHistory();
  else if (ui.view === 'detail') renderDetail();
  else if (ui.view === 'settings') renderSettings();
  else if (ui.view === 'friends') renderFriends(now);
  else if (ui.view === 'account') renderAccount();
  else if (ui.view === 'help') setText('helpVersion', 'Version ' + APP_VERSION);
  if (sync.restored > ui.restoredShown) {
    const count = sync.restored - ui.restoredShown;
    ui.restoredShown = sync.restored;
    toast(count === 1 ? '1 Schicht aus deinem Konto übernommen.' : count + ' Schichten aus deinem Konto übernommen.');
  }
}

function renderHints(now) {
  const pending = !!ui.user && sync.pending();
  if (!pending) ui.pendingSince = 0;
  else if (!ui.pendingSince) ui.pendingSince = now;
  const denied = !!ui.user && sync.problem === 'denied';
  const waiting = pending && (sync.offline || !navigator.onLine || now - ui.pendingSince >= PENDING_HINT_MS);
  show('syncHint', denied || waiting);
  $('syncHint').classList.toggle('warn', denied);
  setText('syncHintText', denied ? TEXT.syncDenied : TEXT.syncPending);
  show('updateHint', ui.updateReady);
}

/** Rote Zahl am Freunde-Symbol oben rechts: so viele Freundschaftsanfragen warten auf eine Antwort. */
function renderRequestBadge() {
  const count = ui.user && store.accountComplete() ? ui.incoming.length : 0;
  show('friendsBadge', count > 0);
  setText('friendsBadge', count > 99 ? '99+' : String(count));
  const label = count === 0 ? 'Freunde im Dienst'
    : 'Freunde im Dienst – ' + (count === 1 ? '1 offene Freundschaftsanfrage' : count + ' offene Freundschaftsanfragen');
  if ($('friendsBarButton').getAttribute('aria-label') !== label) $('friendsBarButton').setAttribute('aria-label', label);
}

function renderHome(now) {
  const shift = store.state.shift;
  const button = $('shiftButton');
  button.disabled = now < ui.shiftLockUntil;
  button.classList.toggle('running', !!shift);
  setText('shiftButton', shift ? 'Dienstende' : 'Dienstbeginn');

  if (shift) {
    const elapsed = M.elapsedMs(shift.start, now);
    const percent = M.percent(elapsed);
    const over = M.isOvertime(elapsed);
    const ahead = shift.start > now; // aufgerundeter Beginn, der noch bevorsteht
    setText('statusText', (ahead ? 'Dienst beginnt um ' : 'Dienst läuft seit ') + M.formatTime(shift.start) + ' Uhr');
    setText('percentText', percent + ' %');
    $('percentText').classList.toggle('over', over);
    setText('timeText', ahead
      ? 'Dienstbeginn in ' + M.formatDuration(Math.ceil((shift.start - now) / M.MINUTE_MS) * M.MINUTE_MS) + ' Std.'
      : over
        ? M.formatDuration(elapsed) + ' Std. · Überstunden: ' + M.formatDuration(elapsed - M.TARGET_MS) + ' Std.'
        : M.formatDuration(elapsed) + ' Std. von 8:00 Std.');
    setProgress(M.barFraction(elapsed), over, percent);
    setText('infoText', '100 % um ' + M.formatTime(shift.start + M.TARGET_MS) + ' Uhr · automatisches Dienstende um ' +
      M.formatTime(shift.start + M.AUTO_END_MS) + ' Uhr');
  } else {
    const last = store.lastFinished();
    setText('statusText', 'Kein Dienst aktiv');
    setText('percentText', '0 %');
    $('percentText').classList.remove('over');
    setText('timeText', last
      ? 'Letzter Dienst: ' + M.formatShortDate(last.start) + ', ' + M.formatDuration(last.end - last.start) + ' Std.'
      : ' ');
    setProgress(0, false, 0);
    setText('infoText', 'Tippe auf „Dienstbeginn“, sobald deine Schicht startet.');
  }
  show('startEditButton', !!shift);
  // Die Zähler zeigen bis zum nächsten Dienstbeginn den Stand der letzten Schicht.
  const source = shift || store.lastFinished();
  for (const counter of Object.keys(T.COUNTERS)) renderCounter(counter, source, !!shift);

  show('accountCard', ui.user === null);
  $('accountCardButton').disabled = ui.loginBusy;
  show('installCard', push.isIos() && !push.isStandalone() && !localStorage.getItem(INSTALL_HINT_KEY));

  const active = !!ui.user && store.accountComplete();
  show('visibleRow', active);
  $('visibleSwitch').checked = store.state.visible;
  setText('friendsButton', active ? 'Freunde anzeigen' : 'Einrichten');
  setText('friendsSummary', friendsSummary(active, now));
  setText('versionText', 'Version ' + APP_VERSION + (DEV ? ' (Testbau)' : ''));
}

/**
 * Zähler-Karte der Startseite. Batterien und Mitgliedschaften nur mit Haken in den Einstellungen.
 * Ohne Unterkategorien: − und + wie bisher. Mit Unterkategorien: nur die Summe; die ganze Karte
 * öffnet die Aufschlüsselung mit einem Zähler je Unterkategorie.
 */
function renderCounter(area, source, running) {
  const a = T.COUNTERS[area];
  const categories = store.categories();
  show(area + 'Card', T.shown(categories, area));
  const detail = T.detailMode(categories, area);
  const value = source ? T.readTally(source)[a.total] : 0;
  const card = $(area + 'Card');
  card.classList.toggle('tappable', detail);
  if (detail) {
    card.setAttribute('role', 'button');
    card.tabIndex = 0;
    card.setAttribute('aria-label', a.today + ': ' + value + ' – Aufschlüsselung öffnen');
  } else {
    card.removeAttribute('role');
    card.removeAttribute('tabindex');
    card.removeAttribute('aria-label');
  }
  setText(area + 'Count', String(value));
  show(area + 'Minus', !detail);
  show(area + 'Plus', !detail);
  $(area + 'Minus').disabled = !running || value <= 0;
  $(area + 'Plus').disabled = !running || value >= T.COUNT_MAX;
  setText(area + 'Hint', running
    ? (detail ? 'Antippen, um nach Unterkategorien zu zählen.' : 'Wird mit der Schicht gespeichert.')
    : (detail ? 'Antippen für die Aufschlüsselung.' : 'Zählt ab dem nächsten Dienstbeginn wieder von 0.'));
}

function setProgress(fraction, over, percent) {
  const bar = $('progress');
  bar.classList.toggle('over', over);
  bar.setAttribute('aria-valuenow', String(Math.min(100, percent)));
  bar.setAttribute('aria-label', 'Fortschritt ' + percent + ' Prozent');
  $('progressFill').style.width = (fraction * 100).toFixed(2) + '%';
  $('car').style.left = 'calc(' + (fraction * 100).toFixed(2) + '% - ' + (fraction * 48).toFixed(1) + 'px)';
}

function friendsSummary(active, now) {
  if (!active) return 'Sieh, welche Freunde gerade im Dienst sind – und zeig ihnen, wenn du es bist.';
  if (ui.friends === null) return ui.connected ? 'Freunde werden geladen …' : 'Keine Verbindung – Freunde werden angezeigt, sobald du online bist.';
  if (ui.friends.length === 0) return 'Noch keine Freunde hinzugefügt.';
  const onDuty = FM.sortForDisplay(ui.friends, now).filter((friend) => FM.isOnDuty(friend.since, now));
  if (onDuty.length === 0) return 'Gerade ist kein Freund im Dienst.';
  const names = onDuty.map((friend) => friend.name || 'Unbekannt');
  const shown = names.slice(0, 2).join(', ');
  return 'Im Dienst: ' + (names.length > 2 ? shown + ' und ' + (names.length - 2) + ' weitere' : shown);
}

function renderHistory() {
  const entries = store.historyList();
  const pending = entries.filter((entry) => entry.dirty).length;
  let backup;
  if (!ui.user) {
    backup = 'Nur in diesem Browser gespeichert. Melde dich unter „Konto und Sicherung“ an, um die Historie zu sichern.';
  } else if (entries.length === 0) {
    backup = 'Abgeschlossene Schichten werden in deinem Konto gesichert.';
  } else if (pending === 0) {
    backup = entries.length === 1 ? 'Die Schicht ist in deinem Konto gesichert.' : 'Alle ' + entries.length + ' Schichten sind in deinem Konto gesichert.';
  } else {
    backup = pending + ' von ' + entries.length + ' Schichten noch nicht gesichert – wird nachgeholt, sobald Verbindung besteht.';
  }
  setText('historyBackup', backup);
  show('historyEmpty', entries.length === 0);

  const key = JSON.stringify([entries, !!ui.user, store.categories()]);
  const list = $('historyList');
  if (list.dataset.key === key) return;
  list.dataset.key = key;
  list.replaceChildren(...entries.map((entry) => {
    const duration = entry.end - entry.start;
    const sameDay = M.isSameDay(entry.start, entry.end);
    return el('li', {}, [
      el('p', { class: 'title', text: M.formatDate(entry.start) }),
      el('p', { class: 'line', text: M.formatTime(entry.start) + ' – ' + M.formatTime(entry.end) + ' Uhr' + (sameDay ? '' : ' (Folgetag)') }),
      el('p', { class: 'line', text: 'Dauer: ' + M.formatDuration(duration) + ' Std. (' + M.percent(duration) + ' %)' }),
      countLine(entry, 'pannen'),
      countLine(entry, 'batterien'),
      countLine(entry, 'mitglieder'),
      entry.auto ? el('p', { class: 'line', text: 'Automatisch beendet' }) : null,
      ui.user && entry.dirty ? el('span', { class: 'badge', text: 'wartet auf Sicherung' }) : null,
    ]);
  }));
}

/**
 * Summe eines Zählers in der Historie – mit Unterkategorien antippbar. Batterien und
 * Mitgliedschaften nur, wenn sie eingeschaltet sind oder in dieser Schicht etwas gezählt wurde.
 */
function countLine(entry, area) {
  const a = T.COUNTERS[area];
  const t = T.readTally(entry);
  const categories = store.categories();
  const counted = t[a.total] > 0 || (area === 'mitglieder' && t.sepa > 0);
  if (!T.shown(categories, area) && !counted) return null;
  const text = a.title + ': ' + t[a.total] + (area === 'mitglieder' && t.sepa > 0 ? ' · SEPA: ' + t.sepa : '');
  if (!T.detailMode(categories, area)) return el('p', { class: 'line', text });
  return el('button', {
    class: 'history-count', type: 'button', text, 'aria-label': text + ' – Aufschlüsselung öffnen',
    onclick: () => openDetail(area, entry.start),
  });
}

// ------------------------------------------------------------------ Aufschlüsselung

function openDetail(area, start = null) {
  ui.detail = { area, start };
  if (ui.view === 'detail') showView('detail');
  else navigate('detail');
}

function detailTitle() {
  if (!ui.detail) return VIEWS.detail.title;
  const a = T.AREAS[ui.detail.area];
  return ui.detail.start === null ? a.today : a.title;
}

function renderDetail() {
  const d = ui.detail;
  if (!d) return;
  const a = T.AREAS[d.area];
  const shift = store.state.shift;
  const span = (entry) => M.formatDate(entry.start) + ', ' + M.formatTime(entry.start) + ' – ' + M.formatTime(entry.end) + ' Uhr';
  let source = null;
  let editable = false;
  let when;
  if (d.start === null && shift) {
    source = shift;
    editable = true;
    when = 'Laufender Dienst seit ' + M.formatTime(shift.start) + ' Uhr';
  } else if (d.start === null) {
    source = store.lastFinished();
    when = source ? 'Letzter Dienst: ' + span(source) : 'Noch keine Schicht gespeichert.';
  } else {
    source = store.state.history[String(d.start)] || null;
    when = source ? span(source) : 'Diese Schicht gibt es nicht mehr.';
  }
  setText('detailWhen', when);
  const tally = T.readTally(source || {});
  setText('detailTotalLabel', a.title + ' insgesamt');
  setText('detailTotal', String(tally[a.total]));
  const rows = source ? T.detailRows(tally, store.categories(), d.area) : [];
  const list = $('detailList');
  const key = JSON.stringify([d, editable, rows, tally[a.total], tally.sepa]);
  if (list.dataset.key !== key) {
    list.dataset.key = key;
    list.replaceChildren(...rows.map((row) => detailRow(row, d.area, editable, tally)));
  }
  let note = '';
  if (editable) note = (d.area === 'mitglieder' ? 'Jede Unterkategorie' : 'Jede Erfassung') + ' zählt automatisch in „' + a.today + '“.';
  else if (d.start === null) note = 'Gezählt wird während eines Dienstes. Ab dem nächsten Dienstbeginn zählt alles wieder von 0.';
  setText('detailNote', note);
  // In der Historie wird nur angesehen – Unterkategorien wählt man dort nicht.
  show('detailSettings', d.start === null);
}

function detailRow(row, area, editable, tally) {
  const counter = row.kind === 'sepa' ? 'sepa' : area;
  const label = el('div', { class: 'label' }, [
    el('span', { text: row.label }),
    row.off && row.kind !== 'sepa' ? el('span', { class: 'small muted', text: 'in den Einstellungen nicht angehakt' }) : null,
  ]);
  const value = el('span', { class: 'value', text: String(row.value) });
  const cls = row.kind === 'sepa' ? 'extra' : row.off ? 'off' : '';
  if (!editable) return el('li', { class: cls }, [label, value]);
  const minus = el('button', { class: 'round-button', type: 'button', text: '−', 'aria-label': row.label + ': eins weniger', onclick: () => onCount(counter, row.key, -1) });
  const plus = el('button', { class: 'round-button', type: 'button', text: '+', 'aria-label': row.label + ': eins mehr', onclick: () => onCount(counter, row.key, 1) });
  minus.disabled = row.value <= 0;
  plus.disabled = (counter === 'sepa' ? tally.sepa : tally[T.AREAS[area].total]) >= T.COUNT_MAX;
  return el('li', { class: cls }, [label, minus, value, plus]);
}

function onCount(area, key, delta) {
  if (store.changeCount(area, key, delta, Date.now())) sync.request();
  render();
}

// ------------------------------------------------------------------ Einstellungen

function renderSettings() {
  const c = store.categories();
  buildChecks('settingsPannen', T.PANNEN_ARTEN, c.pannen);
  $('settingsBatterien').checked = c.batterien;
  $('settingsMitglieder').checked = c.mitglieder;
  // Erst mit Haken bei Mitgliedschaften: nur Gesamtzahl oder mit Unterkategorien
  show('settingsMitgliederArt', c.mitglieder);
  $('settingsMitgliederGesamt').checked = c.mitglieder && !c.mitgliederArten;
  $('settingsMitgliederArten').checked = c.mitgliederArten;
  setText('settingsSync', ui.user
    ? 'Deine Auswahl wird in deinem Konto gesichert und gilt auch auf deinen anderen Geräten.'
    : 'Nicht angemeldet: Die Auswahl gilt nur in diesem Browser.');
}

function buildChecks(id, arten, enabled) {
  const box = $(id);
  if (!box.dataset.built) {
    box.dataset.built = '1';
    box.replaceChildren(...arten.map((art) => {
      const input = el('input', { type: 'checkbox', 'data-key': art.key });
      input.addEventListener('change', () => onPannenToggle(art.key, input.checked));
      return el('label', { class: 'check' }, [input, el('span', { text: art.label })]);
    }));
  }
  for (const input of box.querySelectorAll('input')) input.checked = enabled.includes(input.dataset.key);
}

function onPannenToggle(key, on) {
  const c = store.categories();
  const keys = new Set(c.pannen);
  if (on) keys.add(key);
  else keys.delete(key);
  saveCategories({ ...c, pannen: [...keys] });
}

/** Neue Auswahl: gilt sofort und wandert (angemeldet) ins Konto. */
function saveCategories(value) {
  if (store.setCategories(value, Date.now())) sync.request();
  render();
}

// ------------------------------------------------------------------ Fenster (<dialog>)

/** Zeigt ein <dialog>; iPhones vor iOS 15.4 kennen es nicht – dort zeigt die App das Fenster selbst. */
function openModal(dialog) {
  if (typeof dialog.showModal === 'function') {
    if (!dialog.open) dialog.showModal();
  } else {
    show('dialogShade', true);
    dialog.classList.add('plain');
    dialog.setAttribute('open', '');
  }
}

/** „Was ist neu?“: die Punkte zu dieser Version (beim Bauen aus NEUES.md übernommen). */
function openWhatsNew() {
  setText('whatsNewTitle', 'Neu in Version ' + APP_VERSION);
  const points = WHATS_NEW.length ? WHATS_NEW : ['Zu dieser Version gibt es keine Angaben.'];
  $('whatsNewList').replaceChildren(...points.map((point) => el('li', { text: point })));
  openModal($('whatsNewDialog'));
}

function closeModal(dialog) {
  if (typeof dialog.showModal === 'function') {
    if (dialog.open) dialog.close();
  } else {
    dialog.removeAttribute('open');
    dialog.classList.remove('plain');
    show('dialogShade', false);
  }
}

// ------------------------------------------------------------------ Zum vorherigen Dienst?

/**
 * Gehört der neue Dienstbeginn zum vorherigen Dienst? Gefragt nur, wenn der vorherige noch
 * laufen könnte (store.continuable). „Gehört dazu“ setzt ihn samt Zählern fort, „Neuer Dienst“
 * führt zur Abfrage, ab wann der neue zählt.
 */
function openContinueDialog(previous) {
  const now = Date.now();
  ui.continueFrom = previous.start;
  const day = M.isSameDay(previous.start, now) ? '' : M.formatShortDate(previous.start) + ', ';
  setText('continueText', 'Letzter Dienst: ' + day + M.formatTime(previous.start) + ' – ' + M.formatTime(previous.end) + ' Uhr');
  openModal($('continueDialog'));
}

function onContinue(yes) {
  closeModal($('continueDialog'));
  const from = ui.continueFrom;
  ui.continueFrom = null;
  if (yes && from !== null && store.continuePrevious(from, Date.now())) {
    sync.request();
    toast('Weiter im Dienst seit ' + M.formatTime(from) + ' Uhr');
    render();
    return;
  }
  render();
  openStartDialog(true);
}

// ------------------------------------------------------------------ Dienstbeginn korrigieren

const START_KIND = { hour: 'volle Stunde' };

function startProblemText(problem) {
  const last = store.lastFinished();
  if (problem === 'zukunft') return 'Der Dienstbeginn darf höchstens 30 Minuten in der Zukunft liegen.';
  if (problem === 'zu-frueh') return 'So weit zurück geht es nicht – nach 10:45 Stunden endet ein Dienst automatisch.';
  if (problem === 'ueberschneidung' && last) return 'Dein letzter Dienst endete erst um ' + M.formatTime(last.end) + ' Uhr – der neue kann nicht davor beginnen.';
  return 'Gerade läuft kein Dienst.';
}

/**
 * Abfrage zum Dienstbeginn: Schnellauswahl (nächstgelegene volle Stunde, genau) und eine freie
 * Uhrzeit. `initial` = direkt nach dem Tipp auf „Dienstbeginn“ (der Dienst läuft da schon).
 */
function openStartDialog(initial) {
  const shift = store.state.shift;
  if (!shift) return;
  const dialog = $('startDialog');
  const now = Date.now();
  const last = store.lastFinished();
  setText('startText', initial ? 'Du bist im Dienst. Ab wann zählt dein Dienst?' : 'Ab wann zählt dein Dienst?');
  $('startChoices').replaceChildren(...M.startChoices(shift.start).map((choice) => {
    const kind = choice.kind === 'exact' ? (initial ? 'genau jetzt' : 'wie bisher') : START_KIND[choice.kind];
    const button = el('button', { class: 'button ' + (choice.kind === 'exact' ? 'outline' : 'tonal'), type: 'button', 'data-kind': choice.kind }, [
      el('span', { text: M.formatTime(choice.time) + ' Uhr' }),
      el('span', { class: 'kind', text: kind }),
    ]);
    const problem = choice.kind === 'exact' ? null : M.checkStart(choice.time, now, last ? last.end : null);
    if (problem) {
      button.disabled = true;
      button.title = startProblemText(problem);
    }
    button.addEventListener('click', () => applyStart(choice.time));
    return button;
  }));
  $('startTime').value = M.formatTime(shift.start);
  show('startError', false);
  dialog.onclose = () => { dialog.onclose = null; };
  openModal(dialog);
}

function closeStartDialog() {
  const dialog = $('startDialog');
  dialog.onclose = null;
  closeModal(dialog);
}

function applyStart(time) {
  const before = store.state.shift ? store.state.shift.start : null;
  const problem = store.correctStart(time, Date.now());
  if (problem) {
    setText('startError', startProblemText(problem));
    show('startError', true);
    return;
  }
  closeStartDialog();
  if (before !== time) {
    sync.request();
    toast('Dienstbeginn: ' + M.formatTime(time) + ' Uhr');
  }
  render();
}

function applyStartTime() {
  const clock = M.parseClock($('startTime').value);
  if (!clock) {
    setText('startError', 'Bitte eine Uhrzeit eingeben, zum Beispiel 06:30.');
    show('startError', true);
    return;
  }
  applyStart(M.resolveClock(clock.hours, clock.minutes, Date.now()));
}

function ownStatus(now) {
  const shift = store.state.shift;
  const visible = store.state.visible;
  if (!shift) return visible ? 'Sobald du im Dienst bist, sehen dich deine Freunde.' : 'Freunde sehen nicht, wenn du im Dienst bist.';
  if (!visible) return 'Du bist im Dienst, aber für Freunde unsichtbar.';
  if (store.state.statusSince === store.wantedStatus(now)) return 'Freunde sehen dich im Dienst seit ' + M.formatTime(shift.start) + ' Uhr.';
  return 'Du bist im Dienst – dein Status wird übertragen …';
}

/**
 * Das eigene Freunde-Konto: der Live-Stand aus der Datenbank, sonst das zuletzt Bekannte (ohne
 * Verbindung oder solange die Live-Verbindung noch aufgebaut wird). null = noch nichts bekannt.
 */
function knownAccount() {
  if (!ui.user) return null;
  if (ui.account) return ui.account;
  const stored = store.state.account;
  if (!stored) return null;
  return {
    uid: ui.user.uid,
    code: stored.code,
    name: stored.name,
    notify: store.state.notify,
    visible: store.state.visible,
    outgoing: [],
    complete: store.accountComplete(),
  };
}

function renderFriends(now) {
  const signedIn = !!ui.user;
  const known = knownAccount();
  const complete = signedIn && !!known && known.complete;
  const loading = ui.user === undefined || (signedIn && !known);

  show('friendsIntro', ui.user === null);
  $('friendsLogin').disabled = ui.loginBusy;
  show('friendsLoading', loading);
  show('friendsSetup', signedIn && !!known && !known.complete);
  show('friendsMain', complete);
  show('friendsOffline', signedIn && !ui.connected && !loading);
  $('setupDone').disabled = ui.working;
  if (!complete) return;

  setText('ownCode', FM.formatCode(known.code));
  setText('ownName', 'Angezeigt als: ' + known.name);
  setText('ownStatus', ownStatus(now));
  for (const id of ['editName', 'addButton', 'shareCode']) $(id).disabled = ui.working || ui.leaving;

  // Anfragen an mich
  show('incomingBlock', ui.incoming.length > 0);
  renderList('incomingList', ui.incoming, (request) => el('li', {}, [
    el('p', { class: 'title', text: request.name + ' möchte dein Freund sein' }),
    el('p', { class: 'line', text: 'Freundescode ' + FM.formatCode(request.code) }),
    el('div', { class: 'actions' }, [
      el('button', { class: 'text-button strong', type: 'button', text: 'Annehmen', onclick: () => acceptRequest(request) }),
      el('button', { class: 'text-button', type: 'button', text: 'Ablehnen', onclick: () => friendAction(() => friendsApi.decline(knownAccount(), request)) }),
    ]),
  ]));

  // Freunde
  const friends = ui.friends === null ? [] : FM.sortForDisplay(ui.friends, now);
  show('friendsEmpty', ui.friends !== null && friends.length === 0);
  const shown = friends.map((friend) => {
    const onDuty = FM.isOnDuty(friend.since, now);
    // Der Ausblick gehört zum Schlüssel der Liste: So wird sie jede Minute neu aufgebaut.
    return { ...friend, onDuty, outlook: onDuty ? FM.dutyOutlookText(friend.since, now) : '' };
  });
  renderList('friendsList', shown, (friend) => {
    const name = friend.name || 'Unbekannt';
    return el('li', {}, [
      el('div', { class: 'item-row' }, [
        el('div', {}, [
          el('p', { class: 'title', text: name }),
          el('p', {
            class: friend.onDuty ? 'line on-duty' : 'line',
            text: friend.onDuty ? 'Im Dienst seit ' + M.formatTime(friend.since) + ' Uhr' : 'Nicht im Dienst',
          }),
          friend.onDuty ? el('p', { class: 'line', text: friend.outlook }) : null,
        ]),
        el('button', { class: 'text-button', type: 'button', text: 'Entfernen', 'aria-label': 'Freund entfernen: ' + name, onclick: () => confirmRemove(friend.uid, name) }),
      ]),
    ]);
  });

  // Eigene offene Anfragen
  renderList('outgoingList', known.outgoing, (code) => el('li', { class: 'item-row' }, [
    el('div', {}, [el('p', { class: 'small', text: 'Anfrage an ' + FM.formatCode(code) + ' – wartet auf Bestätigung' })]),
    el('button', { class: 'text-button', type: 'button', text: 'Zurückziehen', onclick: () => friendAction(() => friendsApi.cancelRequest(ui.user.uid, code)) }),
  ]));

  for (const radio of document.querySelectorAll('input[name="notify"]')) radio.checked = radio.value === store.state.notify;
  const pushHint = friendsPushHint();
  show('friendsPushHint', !!pushHint.text);
  setText('friendsPushHint', pushHint.text);
  show('friendsPushButton', pushHint.button);
}

/** Baut eine Liste nur dann neu auf, wenn sich ihr Inhalt geändert hat (sonst flackern Schaltflächen). */
function renderList(id, items, build) {
  const list = $(id);
  const key = JSON.stringify(items);
  if (list.dataset.key === key) return;
  list.dataset.key = key;
  list.replaceChildren(...items.map(build));
}

function pushState() {
  const state = push.permission();
  if (state === 'unsupported') {
    return push.isIos() && !push.isStandalone()
      ? { text: 'Auf dem iPhone gibt es Benachrichtigungen nur für die App auf dem Home-Bildschirm: in Safari auf „Teilen“ und dann auf „Zum Home-Bildschirm“ tippen.', button: null }
      : { text: 'Dieser Browser unterstützt keine Benachrichtigungen.', button: null };
  }
  if (!ui.user) return { text: 'Melde dich an, um Benachrichtigungen zu bekommen.', button: null };
  if (state === 'denied') {
    return { text: 'Benachrichtigungen sind für diese App blockiert. Erlaube sie in den Einstellungen des Browsers bzw. des Geräts.', button: null };
  }
  if (state === 'granted' && store.state.push.wanted) {
    const ready = typeof store.state.push.uploaded === 'string';
    const problem = ready ? '' : push.registerProblem();
    return {
      text: ready ? 'Eingeschaltet.' : 'Eingeschaltet – wird eingerichtet, sobald Verbindung besteht.' + (problem ? ' (Technischer Hinweis: ' + problem + ')' : ''),
      button: 'Benachrichtigungen ausschalten',
    };
  }
  return { text: 'Ausgeschaltet.', button: 'Benachrichtigungen einschalten' };
}

function friendsPushHint() {
  if (store.state.notify === 'off') return { text: '', button: false };
  const state = pushState();
  if (push.permission() === 'granted' && store.state.push.wanted) return { text: '', button: false };
  if (state.button) return { text: 'Benachrichtigungen sind auf diesem Gerät ausgeschaltet – so kommt keine Meldung an.', button: true };
  return { text: state.text, button: false };
}

function renderAccount() {
  const signedIn = !!ui.user;
  setText('accountState', ui.user === undefined
    ? 'Einen Moment …'
    : signedIn
      ? 'Du bist mit deinem Google-Konto angemeldet.'
      : 'Nicht angemeldet – alles bleibt nur in diesem Browser.');
  show('accountLogin', ui.user === null);
  show('accountLoginNote', ui.user === null);
  $('accountLogin').disabled = ui.loginBusy;

  const entries = store.historyList();
  const pending = entries.filter((entry) => entry.dirty).length;
  setText('backupState', !signedIn
    ? 'Nicht aktiv. ' + (entries.length ? entries.length + (entries.length === 1 ? ' Schicht liegt' : ' Schichten liegen') + ' nur in diesem Browser.' : '')
    : pending === 0
      ? 'Aktiv. ' + (entries.length === 1 ? '1 Schicht ist' : entries.length + ' Schichten sind') + ' gesichert.'
      : 'Aktiv. ' + pending + ' von ' + entries.length + ' Schichten warten noch auf die Übertragung.');

  const state = pushState();
  setText('pushState', state.text);
  show('pushButton', !!state.button);
  if (state.button) setText('pushButton', state.button);

  show('accountActions', signedIn);
  $('signOutButton').disabled = ui.leaving;
  $('deleteButton').disabled = ui.leaving;
}

// ------------------------------------------------------------------ Dienst

function requestPersistence() {
  // Bittet den Browser, die Daten dieser Seite nicht von sich aus zu löschen.
  try {
    if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(() => {});
  } catch (e) {
    // nicht überall vorhanden
  }
}

function onShiftButton() {
  const now = Date.now();
  if (now < ui.shiftLockUntil) return;
  ui.shiftLockUntil = now + 800; // schützt vor einem versehentlichen Doppeltipp
  setTimeout(scheduleRender, 820);
  if (store.state.shift) {
    const entry = store.endShift(now);
    sync.request();
    toast('Dienst beendet (' + M.formatDuration(entry.end - entry.start) + ' Std.) und in der Historie gespeichert.', {
      action: 'Rückgängig',
      ms: 8000,
      onAction: () => {
        if (store.undoEnd(entry.start, Date.now())) sync.request();
        render();
      },
    });
  } else {
    hideToast();
    // Könnte der letzte Dienst noch laufen („Dienstende“ versehentlich getippt)? Dann zuerst fragen.
    const previous = store.continuable(now);
    store.startShift(now);
    requestPersistence();
    sync.request(); // Der Status „im Dienst“ gilt sofort – die Abfragen klären nur, wozu er gehört und ab wann er zählt.
    render();
    if (previous) openContinueDialog(previous);
    else openStartDialog(true);
    return;
  }
  render();
}

function onPannen(delta) {
  if (store.changePannen(delta, Date.now())) sync.request();
  render();
}

const AUTO_END_TEXT = 'Nach 10 Stunden Arbeitszeit (10:45 Std. seit Dienstbeginn, mit Pausen) wurde das Dienstende automatisch gespeichert.';

async function localNote(title, body, tag, url) {
  if (!(await push.showLocal(title, body, tag, url))) toast(title + ' – ' + body, { ms: 8000 });
}

function onTick() {
  const now = Date.now();
  const result = store.tick(now);
  if (result.autoEnded) {
    localNote('Dienst automatisch beendet', AUTO_END_TEXT, 'dienst-' + result.autoEnded.start + '-ende', '/#historie');
    sync.request();
  }
  const shift = store.state.shift;
  if (shift && result.half) localNote('Halbzeit', 'Die Hälfte hast du geschafft, weiter so.', 'dienst-' + shift.start + '-halb', '/');
  if (shift && result.lastHour) localNote('Fast geschafft', 'Nur noch 1 Stunde, gleich ist Feierabend.', 'dienst-' + shift.start + '-stunde', '/');
  if (shift && result.secondBreak) localNote('2. Pause', 'Achte auf deine 2. Pause vor der 9. Stunde.', 'dienst-' + shift.start + '-pause', '/');
  if (shift && result.ecClose) localNote(M.EC_CLOSE_TITLE, M.ecCloseText(result.ecClose), 'dienst-' + shift.start + '-ec', '/');
  render();
}

// ------------------------------------------------------------------ Anmeldung

async function login(from) {
  if (ui.loginBusy) return;
  ui.loginBusy = true;
  render();
  try {
    localStorage.setItem(RETURN_KEY, from);
    await startLogin('signin'); // verlässt die Seite Richtung Google
  } catch (e) {
    ui.loginBusy = false;
    render();
    showLoginError(e);
  }
}

function showLoginError(error) {
  const kind = error && error.kind;
  if (kind === 'cancelled') return;
  if (kind === 'network') {
    info('Anmeldung nicht möglich', 'Keine Internetverbindung. Bitte später noch einmal versuchen.');
  } else if (kind === 'mismatch') {
    info('Anmeldung nicht möglich', 'Bitte bestätige mit demselben Google-Konto, mit dem du angemeldet bist.');
  } else {
    info('Anmeldung nicht möglich', 'Die Anmeldung mit Google hat nicht geklappt. Bitte prüfe die Internetverbindung und versuche es noch einmal.\n\nTechnischer Hinweis: ' +
      String((error && error.message) || error).slice(0, 160));
  }
}

let stopWatching = [];
const lists = { code: null, stopIncoming: null, stopFriends: null, outgoing: new Map() };

function stopLists() {
  if (lists.stopIncoming) lists.stopIncoming();
  if (lists.stopFriends) lists.stopFriends();
  for (const stop of lists.outgoing.values()) stop();
  lists.code = null;
  lists.stopIncoming = null;
  lists.stopFriends = null;
  lists.outgoing.clear();
}

function onUserChanged(user) {
  for (const stop of stopWatching) stop();
  stopWatching = [];
  stopLists();
  ui.user = user ? { uid: user.uid } : null;
  ui.account = null;
  ui.friends = null;
  ui.incoming = [];
  ui.connected = false;
  ui.loginBusy = false;
  push.publishSession(user ? user.uid : null);
  sync.setUser(user ? user.uid : null);
  if (user) {
    requestPersistence();
    startWatching(user.uid);
  }
  render();
}

function startWatching(uid) {
  const failed = () => {}; // z. B. kurz nach dem Löschen des Kontos – die Anzeige räumt gleich auf
  stopWatching.push(watchConnected((on) => {
    ui.connected = on;
    if (on) sync.request();
    scheduleRender();
  }));
  stopWatching.push(friendsApi.watchAccount(uid, (account) => {
    if (!ui.user || ui.user.uid !== uid) return;
    ui.account = account;
    store.setAccount({ code: account.code, name: account.name });
    store.applyRemoteSettings(account.visible ?? undefined, account.notify ?? undefined);
    watchLists(uid, account);
    sync.request();
    scheduleRender();
  }, failed));
  // Der laufende Dienst wurde auf einem anderen Gerät (oder vom Push-Dienst) geändert.
  stopWatching.push(watch('shift/' + uid, () => sync.request(), failed));
}

function watchLists(uid, account) {
  const code = account.complete ? account.code : null;
  if (code !== lists.code) {
    if (lists.stopIncoming) lists.stopIncoming();
    if (lists.stopFriends) lists.stopFriends();
    lists.stopIncoming = null;
    lists.stopFriends = null;
    lists.code = code;
    ui.incoming = [];
    ui.friends = null;
    if (code) {
      lists.stopIncoming = friendsApi.watchIncoming(code, (list) => {
        ui.incoming = list;
        scheduleRender();
      });
      lists.stopFriends = friendsApi.watchFriends(uid, (list) => {
        ui.friends = list;
        scheduleRender();
      });
    }
  }
  // Eigene Anfragen: Sobald eine beantwortet wurde, von der Merkliste streichen.
  for (const [target, stop] of [...lists.outgoing]) {
    if (!account.outgoing.includes(target)) {
      stop();
      lists.outgoing.delete(target);
    }
  }
  for (const target of account.outgoing) {
    if (lists.outgoing.has(target)) continue;
    lists.outgoing.set(target, friendsApi.watchRequestOpen(uid, target, (open) => {
      if (!open) friendsApi.forgetOutgoing(uid, target).catch(() => {});
    }));
  }
}

// ------------------------------------------------------------------ Freunde: Eingaben

/** Führt einen Schreibzugriff aus und meldet, wenn er nicht geklappt hat. */
async function friendAction(block, rejectedText = TEXT.writeFailed) {
  if (ui.working || !ui.user) return false;
  if (!navigator.onLine) {
    toast(TEXT.offline);
    return false;
  }
  ui.working = true;
  render();
  try {
    await block();
    return true;
  } catch (e) {
    if (e instanceof RejectedError) toast(rejectedText);
    else if (e instanceof OfflineError) toast(TEXT.offline);
    else toast(TEXT.writeFailed);
    return false;
  } finally {
    ui.working = false;
    render();
  }
}

function onSetup(event) {
  event.preventDefault();
  const account = knownAccount();
  if (!ui.user || !account) return;
  const uid = ui.user.uid;
  const name = FM.cleanName($('setupName').value);
  const valid = FM.isValidName(name);
  show('setupNameError', !valid);
  if (!valid) return;
  const visible = $('setupVisible').checked;
  const notify = FM.notifyMode((document.querySelector('input[name="setupNotify"]:checked') || {}).value);
  // Die Frage nach der Erlaubnis muss direkt aus dem Tipp kommen – deshalb vor allem anderen.
  // Auf die Antwort wird nicht gewartet: Der Browser lässt die Frage beliebig lange offen.
  if (notify !== 'off') enablePushFromTap();
  const existingCode = account.code;
  friendAction(async () => {
    if (!existingCode) {
      await friendsApi.createAccount(uid, name, visible, notify);
      store.applyRemoteSettings(visible, notify);
    } else {
      // Den Code gibt es schon (unvollständiges Konto): nur ergänzen, was fehlt.
      await friendsApi.setName(uid, name);
      store.setVisible(visible);
      store.setNotify(notify);
    }
    sync.request();
  });
}

function onAdd(event) {
  event.preventDefault();
  const account = knownAccount();
  if (!ui.user || !account || !account.complete) return;
  const code = FM.normalizeCode($('addCode').value);
  let problem = null;
  if (!FM.isValidCode(code)) problem = 'Ein Freundescode hat sechs Ziffern.';
  else if (code === account.code) problem = 'Das ist dein eigener Code.';
  else if (account.outgoing.includes(code)) problem = 'An diesen Code hast du schon eine Anfrage geschickt.';
  setText('addError', problem || '');
  show('addError', !!problem);
  if (problem) return;
  $('addCode').blur();
  friendAction(() => friendsApi.sendRequest(account, code), TEXT.requestRejected).then((done) => {
    if (!done) return;
    $('addCode').value = '';
    toast('Anfrage gesendet. Dein Freund muss sie noch bestätigen.');
  });
}

function acceptRequest(request) {
  friendAction(() => friendsApi.accept(knownAccount(), request)).then((done) => {
    if (done) toast('Ihr seid jetzt befreundet: ' + request.name);
  });
}

async function confirmRemove(friendUid, name) {
  const yes = await ask({
    title: name + ' entfernen?',
    text: 'Ihr seht dann gegenseitig nicht mehr, wann der andere im Dienst ist.',
    ok: 'Entfernen',
  });
  if (yes && ui.user) friendAction(() => friendsApi.removeFriend(ui.user.uid, friendUid));
}

async function editName() {
  const account = knownAccount();
  if (!ui.user || !account) return;
  const value = await ask({
    title: 'Anzeigename ändern',
    ok: 'Speichern',
    input: { label: 'Anzeigename', value: account.name || '' },
    validate: (text) => (FM.isValidName(FM.cleanName(text)) ? null : 'Bitte gib einen Namen ein (höchstens 30 Zeichen).'),
  });
  if (value === null || !ui.user) return;
  const name = FM.cleanName(value);
  if (name !== account.name) friendAction(() => friendsApi.setName(ui.user.uid, name));
}

async function shareCode(copyOnly) {
  const account = knownAccount();
  const code = account && account.code;
  if (!code) return;
  const text = 'Mein Freundescode im Dienstzeit Tracker: ' + code;
  if (!copyOnly && navigator.share) {
    try {
      await navigator.share({ text });
      return;
    } catch (e) {
      if (e && e.name === 'AbortError') return; // abgebrochen
    }
  }
  try {
    await navigator.clipboard.writeText(copyOnly ? code : text);
    toast('Code kopiert');
  } catch (e) {
    toast('Dein Code: ' + FM.formatCode(code));
  }
}

// ------------------------------------------------------------------ Benachrichtigungen

/**
 * Schaltet die Benachrichtigungen dieses Geräts ein und fragt dazu – falls nötig – um Erlaubnis.
 * Muss direkt aus einem Tipp kommen. Die Antwort kann beliebig lange ausbleiben (der Browser lässt
 * die Frage offen), deshalb wartet nichts anderes darauf.
 */
function enablePushFromTap() {
  const uid = ui.user ? ui.user.uid : null;
  const apply = (result) => {
    // Nur, wenn inzwischen niemand anderes angemeldet ist.
    if (result === 'granted' && uid && ui.user && ui.user.uid === uid) {
      store.setPush({ wanted: true });
      sync.request();
    }
    render();
    return result;
  };
  const state = push.permission();
  if (state !== 'default') return Promise.resolve(apply(state));
  return push.askPermission().then(apply);
}

async function togglePush() {
  if (!ui.user) return;
  if (store.state.push.wanted && push.permission() === 'granted') {
    store.setPush({ wanted: false });
    sync.request();
    render();
    return;
  }
  const result = await enablePushFromTap(); // direkt aus dem Tipp
  if (result === 'denied') toast('Benachrichtigungen wurden nicht erlaubt.');
}

// ------------------------------------------------------------------ Abmelden und Konto löschen

async function confirmSignOut() {
  const yes = await ask({
    title: 'Abmelden?',
    text: 'Dieses Gerät wird abgemeldet: Schichten werden hier nicht mehr gesichert, Freunde sehen deinen Dienst nicht mehr und du bekommst hier keine Benachrichtigungen. Dein Konto, deine Sicherung und deine Freunde bleiben erhalten.',
    ok: 'Abmelden',
  });
  if (!yes || ui.leaving || !ui.user) return;
  ui.leaving = true;
  render();
  try {
    // Erst zurücknehmen, was dieses Gerät gesetzt hat – sonst bliebe es für Freunde „im Dienst“
    // bzw. bekäme weiter Benachrichtigungen.
    if (!(await sync.retire())) {
      toast('Zum Abmelden wird eine Internetverbindung gebraucht.');
      return;
    }
    sync.setUser(null);
    await push.unregisterPush(false);
    await push.clearShown();
    await signOut(auth);
  } finally {
    ui.leaving = false;
    render();
  }
}

function needsFreshLogin() {
  const user = auth.currentUser;
  const last = user && user.metadata && user.metadata.lastSignInTime ? Date.parse(user.metadata.lastSignInTime) : 0;
  return !(Date.now() - last < RECENT_LOGIN_MS);
}

async function confirmDelete() {
  if (!auth.currentUser) return;
  // Was der Dialog ankündigt, passiert danach auch – selbst wenn er länger offen bleibt.
  const announced = needsFreshLogin();
  let text = 'Gelöscht werden die Sicherung deiner Schichten, dein laufender Dienst im Konto, dein Freundescode, dein Anzeigename, dein Status, alle Freundschaften und Anfragen sowie die Verknüpfung mit deinem Google-Konto. Bei deinen Freunden verschwindest du aus der Liste. Die Schichten und die Historie auf diesem Gerät bleiben erhalten.';
  if (announced) text += '\n\nZur Sicherheit öffnet sich danach noch einmal Googles Anmeldeseite: Bitte bestätige dort mit demselben Google-Konto. Erst dann wird gelöscht.';
  const yes = await ask({ title: 'Konto endgültig löschen?', text, ok: 'Endgültig löschen' });
  if (!yes || !auth.currentUser) return;
  if (!navigator.onLine) {
    toast(TEXT.offline);
    return;
  }
  // Firebase löscht ein Anmeldekonto nur kurz nach einer Anmeldung. Liegt sie länger zurück,
  // wird die Identität zuerst noch einmal bei Google bestätigt.
  if (announced || needsFreshLogin()) reauthenticate();
  else deleteNow();
}

async function reauthenticate() {
  try {
    localStorage.setItem(RETURN_KEY, 'account');
    await startLogin('delete');
  } catch (e) {
    showLoginError(e);
  }
}

async function deleteNow() {
  const user = auth.currentUser;
  if (!user || ui.leaving) return;
  ui.leaving = true;
  render();
  let loginNeeded = false;
  // Ab hier gleicht nichts mehr ab – sonst entstünden nach dem Löschen neue Einträge.
  sync.setUser(null);
  try {
    await friendsApi.deleteAccountData(user.uid);
    await push.unregisterPush(true);
    await deleteUser(user);
    store.forgetUser();
    await push.clearShown();
    toast('Dein Konto wurde gelöscht.');
    if (ui.view !== 'home') goHome();
  } catch (e) {
    if (e && e.code === 'auth/requires-recent-login') {
      loginNeeded = true;
    } else {
      toast('Das Konto konnte nicht vollständig gelöscht werden. Bitte Internetverbindung prüfen und noch einmal versuchen.', { ms: 8000 });
      if (auth.currentUser) sync.setUser(auth.currentUser.uid);
    }
  } finally {
    ui.leaving = false;
    render();
  }
  // Die Daten sind schon weg; für das Anmeldekonto braucht es die Bestätigung.
  if (loginNeeded) reauthenticate();
}

// ------------------------------------------------------------------ Start

function bind() {
  $('backButton').addEventListener('click', goBack);
  $('helpButton').addEventListener('click', () => navigate('help'));
  $('historyButton').addEventListener('click', () => navigate('history'));
  $('accountButton').addEventListener('click', () => navigate('account'));
  $('whatsNewButton').addEventListener('click', openWhatsNew);
  $('whatsNewClose').addEventListener('click', () => closeModal($('whatsNewDialog')));
  $('friendsButton').addEventListener('click', () => navigate('friends'));
  $('friendsBarButton').addEventListener('click', () => navigate('friends'));
  $('friendsAccount').addEventListener('click', () => navigate('account'));
  $('shiftButton').addEventListener('click', onShiftButton);
  $('pannenMinus').addEventListener('click', () => onPannen(-1));
  $('pannenPlus').addEventListener('click', () => onPannen(1));
  $('batterienMinus').addEventListener('click', () => onCount('batterien', null, -1));
  $('batterienPlus').addEventListener('click', () => onCount('batterien', null, 1));
  $('mitgliederMinus').addEventListener('click', () => onCount('mitglieder', null, -1));
  $('mitgliederPlus').addEventListener('click', () => onCount('mitglieder', null, 1));
  for (const area of ['pannen', 'mitglieder']) {
    const card = $(area + 'Card');
    const open = () => { if (card.classList.contains('tappable')) openDetail(area, null); };
    card.addEventListener('click', open);
    card.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault();
        open();
      }
    });
  }
  $('settingsBarButton').addEventListener('click', () => navigate('settings'));
  $('detailSettings').addEventListener('click', () => navigate('settings'));
  $('settingsBatterien').addEventListener('change', (event) => saveCategories({ ...store.categories(), batterien: event.target.checked }));
  $('settingsMitglieder').addEventListener('change', (event) => saveCategories({ ...store.categories(), mitglieder: event.target.checked, mitgliederArten: false }));
  $('settingsMitgliederGesamt').addEventListener('change', () => saveCategories({ ...store.categories(), mitglieder: true, mitgliederArten: false }));
  $('settingsMitgliederArten').addEventListener('change', () => saveCategories({ ...store.categories(), mitglieder: true, mitgliederArten: true }));
  $('startEditButton').addEventListener('click', () => openStartDialog(false));
  $('continueYes').addEventListener('click', () => onContinue(true));
  $('continueNo').addEventListener('click', () => onContinue(false));
  // Nur mit einer Antwort zu schließen (Escape schließt nicht)
  $('continueDialog').addEventListener('cancel', (event) => event.preventDefault());
  $('startClose').addEventListener('click', closeStartDialog);
  $('startTimeApply').addEventListener('click', applyStartTime);
  $('startForm').addEventListener('submit', (event) => {
    event.preventDefault(); // Enter im Uhrzeit-Feld übernimmt die Uhrzeit
    applyStartTime();
  });
  $('visibleSwitch').addEventListener('change', (event) => {
    store.setVisible(event.target.checked);
    sync.request();
    render();
  });
  $('accountCardButton').addEventListener('click', () => login('home'));
  $('accountLogin').addEventListener('click', () => login('account'));
  $('friendsLogin').addEventListener('click', () => login('friends'));
  $('installDismiss').addEventListener('click', () => {
    localStorage.setItem(INSTALL_HINT_KEY, '1');
    render();
  });
  $('updateButton').addEventListener('click', () => location.reload());
  $('friendsSetup').addEventListener('submit', onSetup);
  $('addForm').addEventListener('submit', onAdd);
  $('editName').addEventListener('click', editName);
  $('shareCode').addEventListener('click', () => shareCode(false));
  $('copyCode').addEventListener('click', () => shareCode(true));
  for (const radio of document.querySelectorAll('input[name="notify"]')) {
    radio.addEventListener('change', () => {
      store.setNotify(radio.value);
      sync.request();
      render();
    });
  }
  $('friendsPushButton').addEventListener('click', togglePush);
  $('pushButton').addEventListener('click', togglePush);
  $('signOutButton').addEventListener('click', confirmSignOut);
  $('deleteButton').addEventListener('click', confirmDelete);

  window.addEventListener('popstate', () => showView(viewFromHash()));
  window.addEventListener('hashchange', () => showView(viewFromHash()));
  window.addEventListener('online', () => {
    sync.request();
    render();
  });
  window.addEventListener('offline', render);
  // Ein zweiter Reiter derselben App hat etwas geändert.
  window.addEventListener('storage', (event) => {
    if (event.key !== STORAGE_KEY) return;
    store.reload();
    sync.request();
  });

  let hiddenTimer = null;
  document.addEventListener('visibilitychange', () => {
    clearTimeout(hiddenTimer);
    if (document.visibilityState === 'visible') {
      setLive(true);
      onTick();
      sync.request();
    } else {
      // Im Hintergrund braucht die Seite keine Live-Verbindung.
      hiddenTimer = setTimeout(() => setLive(false), HIDDEN_DISCONNECT_MS);
    }
  });
}

function registerServiceWorker() {
  if (!('serviceWorker' in navigator)) return;
  const hadController = !!navigator.serviceWorker.controller;
  navigator.serviceWorker.register('/sw.js').catch(() => {});
  navigator.serviceWorker.addEventListener('controllerchange', () => {
    if (!hadController) return; // erster Start: nichts zu melden
    ui.updateReady = true;
    scheduleRender();
  });
  navigator.serviceWorker.addEventListener('message', (event) => {
    const message = event.data || {};
    if (message.kind === 'push') {
      // Der Push-Dienst hat etwas gemeldet (z. B. das automatische Dienstende): Stand neu holen.
      sync.refreshHistory();
    } else if (message.kind === 'open' && typeof message.url === 'string') {
      const hash = message.url.includes('#') ? message.url.slice(message.url.indexOf('#')) : '';
      const view = Object.keys(VIEWS).find((name) => VIEWS[name].hash === hash) || 'home';
      navigate(view);
    }
  });
}

async function start() {
  if (boot.state === 'zu-alt') return; // Der Browser ist zu alt – alt.js zeigt schon den Hinweis.
  // Eine Adresse für alle: Der Speicher des Browsers gilt je Adresse.
  if (location.hostname.endsWith('.firebaseapp.com')) {
    location.replace('https://' + location.hostname.replace('.firebaseapp.com', '.web.app') + '/');
    return;
  }
  boot.state = 'startet';
  bind();
  registerServiceWorker();
  store.subscribe(scheduleRender);

  // Zuerst: Ist dieser Aufruf der Rücksprung von Googles Anmeldeseite?
  let loginResult = null;
  let loginError = null;
  try {
    loginResult = await completeLogin();
  } catch (e) {
    loginError = e;
  }
  const returnTo = localStorage.getItem(RETURN_KEY);
  if (loginResult || loginError) {
    localStorage.removeItem(RETURN_KEY);
    if (returnTo && VIEWS[returnTo] && returnTo !== 'home') history.replaceState(null, '', '/' + VIEWS[returnTo].hash);
  }

  showView(viewFromHash());
  onTick();
  setInterval(onTick, 1000);
  onUser(onUserChanged);
  boot.state = 'laeuft';

  if (loginError) showLoginError(loginError);
  if (loginResult && loginResult.purpose === 'delete') {
    await auth.authStateReady();
    deleteNow();
  }
}

if (DEV) {
  // Zugriff für die automatischen Tests des Test-Baus.
  window.__dz = { store, sync, ui, auth, devSignIn, push, render, ask, openDetail, openStartDialog };
}

start().catch((error) => {
  console.error(error);
  // Schon beim Start gescheitert: Statt toter Schaltflächen erscheint der Hinweis aus alt.js.
  if (boot.state !== 'laeuft') boot.fail();
});
