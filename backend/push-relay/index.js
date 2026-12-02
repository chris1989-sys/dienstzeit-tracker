'use strict';
/**
 * Start des Push-Dienstes: meldet sich mit einem Dienstkonto bei Firebase an und laesst die
 * Logik aus relay.js laufen (Meldungen "Freund ist im Dienst" und Hinweise zum eigenen Dienst
 * fuer Nutzer der Web-App).
 *
 * Umgebungsvariablen:
 *   GOOGLE_APPLICATION_CREDENTIALS  Pfad zur Schluesseldatei des Dienstkontos (NIE ins Repository)
 *   DATABASE_URL                    Adresse der Realtime Database
 *   HEARTBEAT_FILE                  optional: Datei, die bei bestehender Verbindung aktualisiert wird
 */
const fs = require('fs');
const { initializeApp, applicationDefault, deleteApp } = require('firebase-admin/app');
const { getDatabase } = require('firebase-admin/database');
const { getMessaging } = require('firebase-admin/messaging');
const { createRelay } = require('./relay');

const DATABASE_URL = process.env.DATABASE_URL ||
  'https://dienstzeit-tracker-default-rtdb.europe-west1.firebasedatabase.app';
const HEARTBEAT_FILE = process.env.HEARTBEAT_FILE || '';
const SWEEP_EVERY_MS = 10 * 60 * 1000;
/** So oft werden die laufenden Dienste der Web-Nutzer auf faellige Hinweise geprueft. */
const SHIFT_CHECK_EVERY_MS = 15 * 1000;
const HEARTBEAT_EVERY_MS = 60 * 1000;
/** Kommt so lange keine Verbindung zustande, beendet sich der Dienst und Docker startet ihn neu. */
const GIVE_UP_AFTER_MS = 15 * 60 * 1000;

function log(text) {
  console.log(new Date().toISOString() + ' ' + text);
}

const app = initializeApp({
  credential: applicationDefault(),
  databaseURL: DATABASE_URL,
});

const db = getDatabase(app);
const relay = createRelay({ db, messaging: getMessaging(app), log });

let connected = false;
let lastConnected = Date.now();
db.ref('.info/connected').on('value', (snap) => {
  const value = snap.val() === true;
  if (value !== connected) log(value ? 'Mit der Datenbank verbunden' : 'Verbindung zur Datenbank getrennt (wird neu aufgebaut)');
  connected = value;
  if (value) lastConnected = Date.now();
});

function heartbeat() {
  if (connected) {
    lastConnected = Date.now();
  } else if (Date.now() - lastConnected > GIVE_UP_AFTER_MS) {
    // Die Bibliothek baut die Verbindung normalerweise selbst wieder auf. Bleibt sie lange weg,
    // hilft ein frischer Start (Docker: --restart unless-stopped).
    log('Seit 15 Minuten keine Verbindung zur Datenbank - Neustart');
    process.exit(1);
  }
  if (!HEARTBEAT_FILE || !connected) return;
  try {
    fs.writeFileSync(HEARTBEAT_FILE, String(Date.now()));
  } catch (err) {
    log('Heartbeat-Datei nicht schreibbar: ' + err.message);
  }
}

relay.start();
relay.sweep();
const sweepTimer = setInterval(() => relay.sweep(), SWEEP_EVERY_MS);
const shiftTimer = setInterval(() => relay.tickShifts(), SHIFT_CHECK_EVERY_MS);
const heartbeatTimer = setInterval(heartbeat, HEARTBEAT_EVERY_MS);
log('Push-Dienst gestartet (' + DATABASE_URL + ')');

async function shutdown(signal) {
  log('Beende (' + signal + ') ...');
  clearInterval(sweepTimer);
  clearInterval(shiftTimer);
  clearInterval(heartbeatTimer);
  try {
    await Promise.race([relay.stop(), new Promise((resolve) => setTimeout(resolve, 5000))]);
    await deleteApp(app);
  } finally {
    process.exit(0);
  }
}
process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));
process.on('unhandledRejection', (err) => log('FEHLER (unbehandelt): ' + (err && err.message ? err.message : err)));
