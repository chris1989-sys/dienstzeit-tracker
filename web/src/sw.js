// Service Worker der Web-App. Drei Aufgaben:
//  1. Die App startet auch ohne Netz (alle Dateien der App liegen im Zwischenspeicher).
//  2. Jeder Seitenaufruf wird mit der App selbst beantwortet – auch die Rücksprung-Adresse der
//     Google-Anmeldung (/__/auth/handler, siehe login.js).
//  3. Push-Nachrichten entgegennehmen und als Benachrichtigung anzeigen. Bewusst ohne
//     Firebase-Code: Die Nachricht kommt als JSON an, mehr braucht es nicht.
//
// __VERSION__ und __FILES__ setzt das Bau-Skript (build.mjs) ein.

import { EC_CLOSE_TITLE, ecCloseText } from './shiftmath.js';

const VERSION = '__VERSION__';
const FILES = __FILES__;
const CACHE = 'dz-app-' + VERSION;
const SESSION_CACHE = 'dz-sitzung';
const SESSION_URL = '/__dz/sitzung.json';
/** Ein Dienst endet spätestens 10:45 Stunden nach Beginn (10 Stunden Arbeitszeit + 45 Minuten Pause). */
const DUTY_MAX_MS = (10 * 60 + 45) * 60 * 1000;

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE)
      .then((cache) => cache.addAll(FILES.map((file) => new Request(file, { cache: 'reload' }))))
      .then(() => self.skipWaiting()),
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(keys.filter((key) => key.startsWith('dz-app-') && key !== CACHE).map((key) => caches.delete(key))))
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;

  if (request.mode === 'navigate') {
    // Egal welche Adresse: Es gibt nur diese eine Seite.
    event.respondWith(
      caches.open(CACHE)
        .then((cache) => cache.match('/'))
        .then((cached) => cached || fetch('/')),
    );
    return;
  }
  event.respondWith(
    caches.open(CACHE)
      .then((cache) => cache.match(request, { ignoreSearch: true }))
      .then((cached) => cached || fetch(request)),
  );
});

// ------------------------------------------------------------------ Benachrichtigungen

const two = (n) => String(n).padStart(2, '0');
function clock(ms) {
  const d = new Date(ms);
  return two(d.getHours()) + ':' + two(d.getMinutes());
}

/** Aus den Daten der Push-Nachricht wird die Benachrichtigung. null = nichts anzeigen. */
function noteFor(data, now) {
  const start = Number(data.start);
  switch (data.type) {
    case 'friendOnDuty': {
      const since = Number(data.since);
      if (!Number.isFinite(since) || since <= now - DUTY_MAX_MS) return null; // längst vorbei
      const name = String(data.name || '').trim().slice(0, 30);
      return {
        title: name ? name + ' ist im Dienst' : 'Ein Freund ist im Dienst',
        body: 'Dienstbeginn ' + clock(since) + ' Uhr',
        tag: 'freund-' + String(data.uid || ''),
        url: '/#freunde',
      };
    }
    case 'friendOffDuty': {
      // Dienstende oder unsichtbar geschaltet – für die App dasselbe. Ersetzt "… ist im Dienst".
      const since = Number(data.since);
      const until = Number(data.until);
      if (!Number.isFinite(since) || !Number.isFinite(until)) return null;
      const name = String(data.name || '').trim().slice(0, 30);
      return {
        title: name ? name + ' ist nicht mehr im Dienst' : 'Ein Freund ist nicht mehr im Dienst',
        body: 'Im Dienst von ' + clock(since) + ' bis ' + clock(until) + ' Uhr',
        tag: 'freund-' + String(data.uid || ''),
        url: '/#freunde',
      };
    }
    case 'shiftHalf':
      return { title: 'Halbzeit', body: 'Die Hälfte hast du geschafft, weiter so.', tag: 'dienst-' + start + '-halb', url: '/' };
    case 'shiftLastHour':
      return { title: 'Fast geschafft', body: 'Nur noch 1 Stunde, gleich ist Feierabend.', tag: 'dienst-' + start + '-stunde', url: '/' };
    case 'shiftSecondBreak':
      return { title: '2. Pause', body: 'Achte auf deine 2. Pause vor der 9. Stunde.', tag: 'dienst-' + start + '-pause', url: '/' };
    case 'shiftEcClose': {
      // seit Geräte-Fassung 3: 7:30 Std. nach Dienstbeginn, wenn eine Batterie verkauft wurde
      const count = Number(data.count);
      return { title: EC_CLOSE_TITLE, body: ecCloseText(count > 0 ? count : 1), tag: 'dienst-' + start + '-ec', url: '/' };
    }
    case 'shiftAutoEnded':
      return {
        title: 'Dienst automatisch beendet',
        body: 'Nach 10 Stunden Arbeitszeit (10:45 Std. seit Dienstbeginn, mit Pausen) wurde das Dienstende automatisch gespeichert.',
        tag: 'dienst-' + start + '-ende',
        url: '/#historie',
      };
    default:
      return null;
  }
}

async function signedInUid() {
  try {
    const cache = await caches.open(SESSION_CACHE);
    const response = await cache.match(SESSION_URL);
    if (!response) return null;
    const value = await response.json();
    return typeof value.uid === 'string' ? value.uid : null;
  } catch (e) {
    return null;
  }
}

async function onPush(event) {
  let payload = {};
  try {
    payload = event.data ? event.data.json() : {};
  } catch (e) {
    payload = {};
  }
  const data = payload && typeof payload.data === 'object' && payload.data ? payload.data : {};
  // Nur für das Konto anzeigen, das hier gerade angemeldet ist.
  const uid = await signedInUid();
  if (uid && data.to && data.to !== uid) return;
  const note = noteFor(data, Date.now());
  if (!note) return;
  await self.registration.showNotification(note.title, {
    body: note.body,
    tag: note.tag,
    icon: '/icons/icon-192.png',
    badge: '/icons/badge-96.png',
    data: { url: note.url },
  });
  // Eine offene Seite soll sofort den neuen Stand zeigen.
  const windows = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
  for (const client of windows) client.postMessage({ kind: 'push', data });
}

self.addEventListener('push', (event) => {
  event.waitUntil(onPush(event));
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const url = (event.notification.data && event.notification.data.url) || '/';
  event.waitUntil((async () => {
    const windows = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
    for (const client of windows) {
      if ('focus' in client) {
        client.postMessage({ kind: 'open', url });
        return client.focus();
      }
    }
    return self.clients.openWindow(url);
  })());
});

// Für die Tests: was der Service Worker empfangen hat.
self.addEventListener('message', (event) => {
  if (event.data === 'version' && event.source) event.source.postMessage({ kind: 'version', version: VERSION });
});
