// Benachrichtigungen der Web-App: Erlaubnis des Browsers, Anmeldung bei Googles Push-Dienst
// (Firebase Cloud Messaging) und Anzeige. Adresse des Geräts ist – wie in der Android-App – die
// Installations-Kennung (FID). Empfangen werden die Nachrichten im eigenen Service Worker (sw.js),
// der dafür keinen Firebase-Code braucht.
import { getMessaging, register, unregister, onRegistered, onUnregistered, isSupported } from '@firebase/messaging';
import { getInstallations, getId, deleteInstallations } from '@firebase/installations';
import { app } from './cloud.js';
import { VAPID_KEY } from './config.js';

const REGISTER_TIMEOUT_MS = 30_000;

function withTimeout(promise, ms) {
  return Promise.race([promise, new Promise((resolve) => setTimeout(() => resolve(null), ms))]);
}

/** iPhone oder iPad? (Dort gibt es Benachrichtigungen nur für die App auf dem Home-Bildschirm.) */
export function isIos() {
  const ua = navigator.userAgent || '';
  return /iPad|iPhone|iPod/.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
}

/** Läuft die Seite als App vom Home-Bildschirm (ohne Adresszeile)? */
export function isStandalone() {
  return navigator.standalone === true || (window.matchMedia && window.matchMedia('(display-mode: standalone)').matches);
}

/** Kann dieser Browser überhaupt Benachrichtigungen empfangen? */
export function available() {
  return 'Notification' in window && 'serviceWorker' in navigator && 'PushManager' in window;
}

/** 'granted' | 'denied' | 'default' | 'unsupported' */
export function permission() {
  return available() ? Notification.permission : 'unsupported';
}

/** Fragt den Nutzer um Erlaubnis – muss direkt aus einem Tipp auf eine Schaltfläche kommen. */
export async function askPermission() {
  if (!available()) return 'unsupported';
  try {
    return await Notification.requestPermission();
  } catch (e) {
    return Notification.permission;
  }
}

let supported = null;
/** Die Kennung, die Googles Push-Dienst zuletzt bestätigt hat. */
let confirmedFid = null;
let listening = false;
let lastProblem = '';

/**
 * Kurzer technischer Hinweis, warum die Anmeldung beim Push-Dienst zuletzt nicht geklappt hat
 * ('' = kein Problem). Hilft bei der Fehlersuche auf Geräten, an die man sonst nicht herankommt.
 */
export function registerProblem() {
  return lastProblem;
}

function listen(messaging) {
  if (listening) return;
  listening = true;
  // Ohne diesen Empfänger verweigert die Bibliothek die Anmeldung (register).
  onRegistered(messaging, (fid) => {
    confirmedFid = typeof fid === 'string' && fid ? fid : null;
  });
  onUnregistered(messaging, () => {
    confirmedFid = null;
  });
}

/**
 * Meldet den Browser bei Googles Push-Dienst an (darf beliebig oft geschehen) und liefert die
 * Kennung, unter der er Nachrichten empfängt. null, wenn es gerade nicht geht.
 */
export async function ensureRegistered() {
  if (permission() !== 'granted') return null;
  if (supported === null) supported = await isSupported().catch(() => false);
  if (!supported) {
    lastProblem = 'P1 vom Browser nicht unterstützt';
    return null;
  }
  const registration = await withTimeout(navigator.serviceWorker.ready, 10_000);
  if (!registration) {
    lastProblem = 'P2 kein Service Worker';
    return null;
  }
  const options = { serviceWorkerRegistration: registration };
  if (VAPID_KEY) options.vapidKey = VAPID_KEY;
  const messaging = getMessaging(app);
  listen(messaging);
  confirmedFid = null;
  // register() ist erst fertig, wenn die Anmeldung bei Google angekommen ist.
  let failure = null;
  const done = await withTimeout(register(messaging, options).then(() => true, (e) => {
    failure = e || new Error('unbekannt');
    return false;
  }), REGISTER_TIMEOUT_MS);
  if (!done) {
    lastProblem = failure
      ? 'P3 ' + String(failure.code || failure.name || failure.message || failure).slice(0, 80)
      : 'P4 keine Antwort vom Push-Dienst';
    return null;
  }
  const fid = confirmedFid || (await withTimeout(getId(getInstallations(app)).catch(() => null), 10_000));
  lastProblem = fid ? '' : 'P5 keine Kennung';
  return fid;
}

/**
 * Meldet den Browser bei Googles Push-Dienst ab; danach kann ihm niemand mehr eine Nachricht
 * schicken. Beim Löschen des Kontos wird zusätzlich die Installations-Kennung selbst gelöscht.
 */
export async function unregisterPush(deleteInstallation) {
  try {
    if (available() && (await isSupported().catch(() => false))) {
      await withTimeout(unregister(getMessaging(app)).catch(() => {}), 15_000);
    }
    if (deleteInstallation) await withTimeout(deleteInstallations(getInstallations(app)).catch(() => {}), 15_000);
  } catch (e) {
    // Darf Abmelden und Löschen nicht aufhalten.
  }
}

/**
 * Zeigt eine Benachrichtigung dieses Geräts (ohne Push), z. B. den Hinweis zur Halbzeit, solange
 * die Seite offen ist. Liefert false, wenn das nicht erlaubt ist – dann zeigt die Seite den
 * Hinweis selbst an.
 */
export async function showLocal(title, body, tag, url = '/') {
  if (permission() !== 'granted') return false;
  try {
    const registration = await withTimeout(navigator.serviceWorker.ready, 3_000);
    if (!registration) return false;
    await registration.showNotification(title, {
      body, tag, icon: '/icons/icon-192.png', badge: '/icons/badge-96.png', data: { url },
    });
    return true;
  } catch (e) {
    return false;
  }
}

/** Entfernt angezeigte Benachrichtigungen (nach Abmelden oder Löschen des Kontos). */
export async function clearShown() {
  try {
    const registration = await withTimeout(navigator.serviceWorker.ready, 3_000);
    if (!registration || !registration.getNotifications) return;
    for (const note of await registration.getNotifications()) note.close();
  } catch (e) {
    // nichts zu tun
  }
}

const SESSION_CACHE = 'dz-sitzung';
const SESSION_URL = '/__dz/sitzung.json';

/**
 * Hinterlegt für den Service Worker, welches Konto hier angemeldet ist (er zeigt nur dessen
 * Benachrichtigungen an). Der Service Worker kann den übrigen Speicher der Seite nicht lesen.
 */
export async function publishSession(uid) {
  try {
    const cache = await caches.open(SESSION_CACHE);
    if (uid) await cache.put(SESSION_URL, new Response(JSON.stringify({ uid }), { headers: { 'Content-Type': 'application/json' } }));
    else await cache.delete(SESSION_URL);
  } catch (e) {
    // Ohne diesen Merker zeigt der Service Worker alle eingehenden Benachrichtigungen an.
  }
}
