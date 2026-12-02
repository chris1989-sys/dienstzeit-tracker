// Zugang der Web-App zum Firebase-Backend.
//
// Zwei Wege, je nach Zweck (wie in der Android-App):
//  - Anzeige (Freundesliste, Anfragen, eigenes Konto): Firebase-Bibliothek mit Live-Aktualisierung.
//  - Alles, was geschrieben wird: einzelne HTTPS-Aufrufe (rest.js), die eindeutig gelingen oder
//    scheitern. Nur so lässt sich sicher sagen, was im Konto angekommen ist.
import { initializeApp } from '@firebase/app';
import {
  initializeAuth, indexedDBLocalPersistence, browserLocalPersistence, inMemoryPersistence,
  connectAuthEmulator, onAuthStateChanged,
} from '@firebase/auth';
import {
  getDatabase, connectDatabaseEmulator, ref, onValue, goOffline, goOnline, forceWebSockets,
} from '@firebase/database';
import { FIREBASE, DEV } from './config.js';
import { createRest } from './rest.js';

export const app = initializeApp(FIREBASE);

// Ohne die Bausteine für Anmelde-Fenster („Popup“): Die Anmeldung läuft über login.js. Die
// Anmeldung bleibt im Speicher des Browsers erhalten, bis man sich abmeldet.
export const auth = initializeAuth(app, {
  persistence: [indexedDBLocalPersistence, browserLocalPersistence, inMemoryPersistence],
});

// Nur die Verbindung über WebSocket: Der Ersatzweg der Bibliothek lädt Skripte von der Adresse
// der Datenbank nach – das lässt die Sicherheitsrichtlinie der Seite (firebase.json) nicht zu.
forceWebSockets();
export const db = getDatabase(app);

if (DEV) {
  connectAuthEmulator(auth, DEV.auth, { disableWarnings: true });
  connectDatabaseEmulator(db, DEV.dbHost, DEV.dbPort);
}

/** Adresse eines Pfads in der REST-Schnittstelle der Datenbank. */
function urlFor(path) {
  if (DEV) return 'http://' + DEV.dbHost + ':' + DEV.dbPort + '/' + path + '.json?ns=' + DEV.dbNamespace;
  return FIREBASE.databaseURL + '/' + path + '.json';
}

export const rest = createRest({
  urlFor,
  getToken: (force) => (auth.currentUser ? auth.currentUser.getIdToken(force) : Promise.resolve(null)),
});

/** Meldet den angemeldeten Nutzer (oder null) – einmal sofort und bei jeder Änderung. */
export function onUser(callback) {
  return onAuthStateChanged(auth, (user) => callback(user));
}

/** Beobachtet eine Stelle der Datenbank; `callback(wert)` bei jeder Änderung. Liefert „beenden“. */
export function watch(path, callback, onError = () => {}) {
  return onValue(ref(db, path), (snapshot) => callback(snapshot.val()), onError);
}

/** true, solange die Live-Verbindung zur Datenbank steht. */
export function watchConnected(callback) {
  return onValue(ref(db, '.info/connected'), (snapshot) => callback(snapshot.val() === true));
}

/** Live-Verbindung trennen bzw. wieder aufbauen (z. B. solange die Seite nicht zu sehen ist). */
export function setLive(on) {
  if (on) goOnline(db);
  else goOffline(db);
}
