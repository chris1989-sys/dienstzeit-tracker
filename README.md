# Dienstzeit Tracker

Kleine Android-App zur Erfassung der eigenen Dienstzeit: ein Knopf für Dienstbeginn und
Dienstende, ein Fortschrittsbalken über die 8-Stunden-Schicht, ein Zähler „Pannen heute“ und
eine Historie aller Schichten. Zeiten, Pannen und Historie bleiben lokal auf dem Handy – dafür
braucht es kein Konto und keinen Server.

Wer möchte, kann sich zusätzlich mit Google anmelden. Dann gibt es **„Freunde im Dienst“** –
sehen, welche Kolleginnen und Kollegen gerade im Dienst sind – und die **Sicherung der
Historie im Konto**, zum Beispiel für ein neues Handy. Nur dafür gibt es eine Anmeldung und
eine kleine Datenbank im Netz – siehe [Freunde im Dienst](#freunde-im-dienst) und
[Sicherung der Historie](#sicherung-der-historie).

Für das iPhone gibt es denselben Tracker als **Web-App**: <https://dienstzeit-tracker.web.app>
– siehe [Web-App](#web-app).

Privates Hilfswerkzeug, kein offizielles Angebot eines Arbeitgebers oder Verbands.

## Installieren

1. Auf dem Handy die [neueste Veröffentlichung](https://github.com/chris1989-sys/dienstzeit-tracker/releases/latest) öffnen.
2. Unter **Assets** die Datei `DienstzeitTracker-x.y.apk` herunterladen und antippen.
3. Android fragt einmalig, ob der Browser Apps installieren darf – erlauben und installieren.

Spätere Versionen findet die App selbst („Update verfügbar“) und installiert sie nach einem Tipp.

## Funktionen

- **Dienstbeginn / Dienstende** mit einem Knopf; ein versehentliches Dienstende lässt sich
  einige Sekunden lang rückgängig machen. Wer später wieder „Dienstbeginn“ tippt, solange der
  vorherige Dienst noch laufen könnte, wird gefragt, ob es zum vorherigen Dienst gehört – dann
  läuft dieser samt Zählern weiter.
- **Dienstbeginn anpassen:** Nach dem Tipp auf „Dienstbeginn“ ist man sofort im Dienst (auch
  für Freunde). Eine kurze Abfrage bietet zuerst die nächstgelegene volle Stunde (09:30 bis
  10:29 Uhr wird 10:00 Uhr), dann „genau jetzt“ und eine freie, minutengenaue Uhrzeit –
  etwa wenn man sich zwei Stunden zu spät angemeldet hat. Die gewählte Zeit gilt für alles:
  Prozent, Hinweise, automatisches Dienstende. Später geht es über „Dienstbeginn ändern“.
- **Fortschritt** in Prozent von 8 Stunden (480 Minuten, Pause inklusive). Die Zahl läuft
  über 100 % weiter (Überstunden), der Balken wechselt dann die Farbe. Ein kleines gelbes
  Auto fährt auf dem Balken mit.
- **Pausen eingerechnet:** Alle Zeiten zählen ab Dienstbeginn, Pausen inklusive. Bis 9 Stunden
  Arbeitszeit gehören 30 Minuten Pause dazu (deshalb sind 8 Stunden = 100 %), darüber 45 Minuten.
- **Automatisches Dienstende** nach 10 Stunden Arbeitszeit – das ist 10:45 Stunden nach
  Dienstbeginn – auch im Hintergrund und bei gesperrtem Display.
- **Pannen heute**: Zähler mit + und −, beginnt bei jedem Dienstbeginn bei 0 und wird mit
  der Schicht gespeichert.
- **Batterien heute** und **Mitgliedschaften heute** (freiwillig, je ein Haken in den
  Einstellungen): eigene Zähler mit + und −; ohne Haken erscheinen sie nicht.
- **Unterkategorien (freiwillig):** Bei Pannen lässt sich einzeln anhaken, was gezählt werden
  soll – „Weiterfahrt möglich“, „Weiterfahrt beschränkt möglich“, „Keine weiteren Aktionen“,
  „Selbst geschleppt“, „Fehlfahrt“, „Abschleppen über PHZ“ und „B&L Schutzbrief“. Mitgliedschaften
  zählt man wahlweise nur als Gesamtzahl oder mit allen Unterkategorien auf einmal („Kind“,
  „Basis/Plus/Premium“ jeweils „Einzel“ und „Partner“, „Upgrade auf Plus/Premium“, dazu
  SEPA-Lastschriften, die nicht zur Summe gehören). Jede Erfassung zählt in die Summe mit. Die
  Startseite zeigt dann nur die Summe; ein Tipp öffnet die Aufschlüsselung mit einem Zähler je
  Unterkategorie – ebenso in der Historie. Ohne Haken bleibt alles wie bisher.
- **Hinweise** bei 50 % („Die Hälfte hast du geschafft, weiter so.“), nach 420 Minuten
  („Nur noch 1 Stunde, gleich ist Feierabend.“) und 8:45 Stunden nach Dienstbeginn
  („Achte auf deine 2. Pause vor der 9. Stunde.“). Wurde im Dienst eine Batterie verkauft,
  erinnert die App 7:30 Stunden nach Dienstbeginn an den Tagesabschluss am EC-Gerät (wird die
  erste Batterie erst später gezählt, sofort).
- **Historie** aller Schichten (Datum, Beginn, Ende, Dauer und Zähler), unbegrenzt gespeichert.
- **Zuverlässig im Hintergrund**: Vordergrund-Dienst mit Dauerbenachrichtigung, System-Wecker
  als Sicherheitsnetz, Fortsetzen nach einem Neustart des Handys.
- **Bedienung aus der Benachrichtigung**: Die Dauerbenachrichtigung zeigt den Balken mit dem
  Auto und hat die Knöpfe „Panne +1“ und „Dienstende“ (mit „Rückgängig“) – die App muss dafür
  nicht geöffnet werden. Ist man für Freunde unsichtbar, steht dazwischen „Sichtbar“.
- **Automatischer Dienstbeginn per Bluetooth** (nur Android, Einstellungen): Verbindet sich das
  Handy mit dem gewählten Gerät und läuft kein Dienst, beginnt einer mit der nächstgelegenen
  vollen Stunde. Eine Benachrichtigung zeigt Beginn und Sichtbarkeit für Freunde und bietet die
  vorherige volle Stunde, die aktuelle Uhrzeit und die nächste volle Stunde an. Liegt die mehr als
  30 Minuten voraus, kommt stattdessen eine weitere vorherige volle Stunde (um 09:10: 08:00, 09:00,
  09:10). Nicht innerhalb von 8 Stunden nach dem letzten Dienstende.
- **Hilfe-Seite** mit direkten Sprüngen in die Benachrichtigungs- und Akku-Einstellungen.
- **Update-Check** über die GitHub-Releases dieses Projekts.
- **Freunde im Dienst** und **Sicherung der Historie im Konto** (beides freiwillig, nach
  Anmeldung): siehe die nächsten Abschnitte.

## Freunde im Dienst

Freiwillige Zusatzfunktion – ohne Anmeldung bleibt die App wie bisher und baut keine
Verbindung zu der Datenbank auf.

- **Anmeldung mit Google, so sparsam wie möglich:** Abgefragt wird nur eine anonyme Kennnummer
  des Google-Kontos (Scope `openid`) – keine E-Mail-Adresse, kein Name, kein Profilbild. Die
  Anmeldung läuft über Googles Anmeldeseite im Browser; die App prüft, dass wirklich nichts
  anderes ankommt, und gibt die Freigabe bei Google danach sofort wieder zurück.
- **Freundescode:** Bei der ersten Anmeldung bekommt man einen zufälligen sechsstelligen Code
  und wählt einen frei änderbaren Anzeigenamen.
- **Freunde nur per Code und nur mit Bestätigung:** Man trägt den Code eines Freundes ein; erst
  wenn er die Anfrage annimmt, sehen sich beide. Eine Suche nach Namen gibt es nicht.
- **Schalter „Für Freunde sichtbar“:** unabhängig vom Dienst-Knopf. Nur wer im Dienst ist **und**
  den Schalter an hat, erscheint bei seinen Freunden als „Im Dienst seit …“ – samt
  voraussichtlichem Dienstende (8 Stunden nach Beginn) und Restzeit, danach mit den
  Überstunden. Bei Dienstende und beim automatischen Dienstende verschwindet der Status wieder.
- **Offene Anfragen auf einen Blick:** Eine rote Zahl am Freunde-Symbol der Startseite zeigt,
  wie viele Freundschaftsanfragen noch auf eine Antwort warten.
- **Benachrichtigung**, wenn ein Freund in den Dienst geht und wenn er nicht mehr im Dienst
  ist (Feierabend oder nicht mehr sichtbar) – wahlweise immer, nur wenn man selbst im Dienst
  ist, oder gar nicht.
- **Konto löschen** in der App entfernt alles: Code, Name, Status, Freundschaften, Anfragen
  und die Verknüpfung mit dem Google-Konto.

Gespeichert werden ausschließlich: Freundescode (verknüpft mit der Kennnummer des
Google-Kontos), Anzeigename, Freundschaften und offene Anfragen, der Status „im Dienst“ mit
Dienstbeginn (nur solange er gilt), für Benachrichtigungen eine Geräte-Kennung und die
gewählte Einstellung – sowie die Sicherung der eigenen Schichten (nächster Abschnitt).

Die Funktion gibt es in der Android-App und in der [Web-App](#web-app) – mit denselben
Freunden. Datenmodell und Zugriffsregeln stehen in
[`docs/FREUNDE-BACKEND.md`](docs/FREUNDE-BACKEND.md).

Technik dahinter: Google Firebase (Anmeldung, Realtime Database in der EU, Cloud Messaging) im
kostenlosen Tarif. Die Zugriffsregeln erlauben jedem nur das Schreiben eigener Daten und das
Lesen des Status bestätigter Freunde; einen Zugriff, der alle Nutzer oder alle Status auf
einmal liefert, gibt es nicht.

## Sicherung der Historie

Wer angemeldet ist, bekommt jede abgeschlossene Schicht (Beginn, Ende, Pannen) zusätzlich in
seinem Konto gesichert.

- **Neues Handy oder Neuinstallation:** anmelden – die Historie kommt von selbst zurück.
- **Ohne Internet** wird die Sicherung nachgeholt, sobald wieder Verbindung besteht, auch wenn
  die App inzwischen geschlossen wurde. Solange steht auf der Startseite „Wird synchronisiert,
  sobald Verbindung besteht“. Gesichert wird immer die Uhrzeit vom Moment der Eingabe.
- **Kein anderer Nutzer sieht sie:** Die Zugriffsregeln lassen ausschließlich den Nutzer selbst
  lesen und schreiben – auch bestätigte Freunde sehen davon nichts. (Wie bei jeder Datenbank
  hat ihr Betreiber technisch Verwaltungszugriff.)
- **Erst nach Hinweis:** Wer schon angemeldet war, bevor es die Sicherung gab, bekommt einmal
  einen Hinweis; bis zur Zustimmung wird nichts übertragen.
- **Abmelden** lässt die Sicherung im Konto, **Konto löschen** entfernt auch sie. Die Historie
  auf dem Handy bleibt in beiden Fällen erhalten.

## Web-App

<https://dienstzeit-tracker.web.app> – der Tracker für das iPhone und jeden Browser, mit
Prozentanzeige, Pannen-Zähler, Historie, „Freunde im Dienst“ und derselben Sicherung. Auf dem
iPhone in Safari öffnen und über das Teilen-Symbol **zum Home-Bildschirm** hinzufügen; erst dann
sind auch Benachrichtigungen möglich (ab iOS 16.4). Die Web-App braucht iOS 15 oder neuer
(iPhone 6s und neuer); ältere Geräte zeigen statt der Bedienung den Hinweis „Gerät zu alt“.

**Einschränkung:** Die Web-App braucht für den Abgleich des Status und für Benachrichtigungen
eine Internetverbindung. Eingaben ohne Netz merkt sie sich und liefert sie nach, sobald sie
wieder geöffnet wird – anders als die Android-App funktioniert sie aber nicht zuverlässig
offline. Aufbau, Anmeldung und Grenzen: [`docs/WEB-APP.md`](docs/WEB-APP.md).

## Berechtigungen

| Berechtigung | Wofür |
| --- | --- |
| Benachrichtigungen | Dauerbenachrichtigung, Hinweise und „Freund ist im Dienst“ |
| Akku-Optimierung ignorieren | Damit Android die laufende Schicht nicht anhält |
| Exakte Wecker | Pünktliche Hinweise und automatisches Dienstende |
| Start nach Neustart | Laufende Schicht nach dem Hochfahren fortsetzen |
| Internet | Update-Suche und Download neuer Versionen; nach freiwilliger Anmeldung „Freunde im Dienst“ und die Sicherung der Historie |
| Apps installieren | Heruntergeladenes Update an den Android-Installationsdialog übergeben |
| Netzwerkstatus, Wachbleiben, Push-Nachrichten empfangen | Kommen mit der Anmeldung dazu: Status und Sicherung nachtragen, sobald wieder Netz da ist, und Benachrichtigungen empfangen. Android fragt dafür nicht eigens nach. |

## Technik

Kotlin, natives Android (minSdk 26, targetSdk 36), Material-Komponenten, Room (SQLite),
Coroutines. Kein Tracking, keine Werbung. Dienste Dritter nur für die freiwilligen Funktionen
nach der Anmeldung (Google Firebase) – ohne Anmeldung wird nichts davon angesprochen.

```
app/src/main/java/.../core      Schicht-Regeln, Datenzugriff, Wecker, Benachrichtigungen
app/src/main/java/.../data      Room-Datenbank
app/src/main/java/.../service   Vordergrund-Dienst
app/src/main/java/.../receiver  Neustart- und Wecker-Empfänger
app/src/main/java/.../ui        Startseite, Historie, Hilfe, Freunde, Balken mit Auto
app/src/main/java/.../update    Update-Check über GitHub
app/src/main/java/.../friends   Freunde im Dienst: Anmeldung, Datenbank-Zugriff, Abgleich, Push
app/src/main/java/.../backup    Sicherung der Historie im Konto
web/                            Web-App (JavaScript, esbuild, Firebase Hosting)
backend/                        Zugriffsregeln der Datenbank samt Tests, Push-Dienst
docs/FREUNDE-BACKEND.md         Datenmodell, Regeln und Abläufe (plattformunabhängig)
docs/WEB-APP.md                 Aufbau, Anmeldung und Grenzen der Web-App
```

`app/google-services.json` und `web/src/config.js` enthalten nur die öffentlichen Angaben, mit
denen sich eine App beim Firebase-Projekt meldet. Verwaltungs-Zugangsdaten liegen nicht im
Repository.

## Selbst bauen

Voraussetzungen: JDK 17 oder neuer (z. B. das von Android Studio) und das Android-SDK
(Plattform 36). Android Studio ist nicht nötig.

```
gradlew.bat testDebugUnitTest assembleDebug
```

Zum Testen ohne Google-Konto hat allein der Debug-Bau Test-Hilfen (`app/src/debug`): Er kann
sich mit einem selbst ausgestellten Token anmelden oder ganz gegen eine lokale Testumgebung
laufen (nachgebaute Google-Anmeldung, Firebase-Emulatoren). In der veröffentlichten App ist
davon nichts enthalten.

## Signatur und Veröffentlichung

Alle offiziellen APKs sind mit demselben Schlüssel signiert (Fingerabdruck in
[`signing-cert-sha256.txt`](signing-cert-sha256.txt)). Android installiert ein Update nur,
wenn die Signatur zur installierten App passt.

Der Schlüssel selbst liegt **nicht** in diesem Repository, sondern außerhalb des
Projektordners (`%USERPROFILE%\keystores\dienstzeit-tracker\`). `app/build.gradle.kts`
liest von dort `keystore.properties`.

Eine neue Version entsteht mit einem Aufruf:

```
powershell -NoProfile -ExecutionPolicy Bypass -File release.ps1
```

Das Skript zählt die Versionsnummer hoch, lässt die Tests laufen, baut die signierte APK,
prüft den Fingerabdruck der Signatur und legt den GitHub-Release samt APK an.

Was eine Version Neues bringt, steht vorher in [`NEUES.md`](NEUES.md) (Abschnitt
`## <Version>`). App und Web-App zeigen diese Punkte unter „Was ist neu?“ neben der
Versionsnummer, die Release-Seite ebenso; fehlt der Abschnitt, bricht das Skript ab.
