// Öffentliche Angaben der Web-App. Nichts davon ist geheim: Die Firebase-Angaben sind dafür
// gedacht, im Browser ausgeliefert zu werden – der Schutz der Daten kommt allein aus den
// Sicherheitsregeln der Datenbank (backend/database.rules.json).

/**
 * Versionsnummer – dieselbe wie die der Android-App (version.properties), beim Bauen eingesetzt.
 */
// eslint-disable-next-line no-undef
export const APP_VERSION = typeof __DZ_VERSION__ === 'undefined' ? '0' : __DZ_VERSION__;

/** „Was ist neu?“: die Punkte zu dieser Version aus NEUES.md, beim Bauen eingesetzt. */
// eslint-disable-next-line no-undef
export const WHATS_NEW = typeof __DZ_WHATS_NEW__ === 'undefined' ? [] : __DZ_WHATS_NEW__;

export const FIREBASE = {
  projectId: 'dienstzeit-tracker',
  appId: '1:163544678720:web:6713086a729a19604f7aa5',
  apiKey: 'AIzaSyBnIB6HDu1ZJymucvjKc4P2oS8_3jboZyY',
  authDomain: 'dienstzeit-tracker.firebaseapp.com',
  databaseURL: 'https://dienstzeit-tracker-default-rtdb.europe-west1.firebasedatabase.app',
  messagingSenderId: '163544678720',
};

/**
 * OAuth-Client vom Typ „Web“ des Firebase-Projekts (öffentliche Kennung). Für ihn sind bei Google
 * genau zwei Rücksprung-Adressen hinterlegt: <Adresse der Web-App>/__/auth/handler auf
 * dienstzeit-tracker.web.app und dienstzeit-tracker.firebaseapp.com.
 */
export const GOOGLE_CLIENT_ID = '163544678720-ihao03ohiv9giad9sprcn3icth7pfaek.apps.googleusercontent.com';

/** Googles Anmeldeseite. */
export const GOOGLE_AUTHORIZE = 'https://accounts.google.com/o/oauth2/v2/auth';

/**
 * Pfad, zu dem Google nach der Anmeldung zurückspringt. Die Seite dort liefert der eigene
 * Service Worker aus (er antwortet auf jeden Seitenaufruf mit der App) – siehe docs/WEB-APP.md.
 */
export const REDIRECT_PATH = '/__/auth/handler';

/**
 * Öffentlicher Schlüssel für Web Push aus der Firebase-Konsole (Projekteinstellungen → Cloud
 * Messaging → Web-Push-Zertifikate). Leer = Standardschlüssel von Firebase.
 */
export const VAPID_KEY = '';

/**
 * Nur im Test-Bau gesetzt (node build.mjs --dev): Adressen der lokalen Firebase-Emulatoren und
 * des nachgebauten Google-Servers. Im ausgelieferten Bau ist der Wert null und der Code dafür
 * wird beim Bauen entfernt.
 */
// eslint-disable-next-line no-undef
export const DEV = typeof __DZ_DEV__ === 'undefined' ? null : __DZ_DEV__;
