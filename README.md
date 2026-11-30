# Dienstzeit Tracker

Kleine Android-App zur Erfassung der eigenen Dienstzeit: ein Knopf für Dienstbeginn und
Dienstende, ein Fortschrittsbalken über die 8-Stunden-Schicht, ein Zähler „Pannen heute“ und
eine Historie aller Schichten. Alles bleibt lokal auf dem Handy – es gibt kein Konto und
keinen Server.

Privates Hilfswerkzeug, kein offizielles Angebot eines Arbeitgebers oder Verbands.

## Installieren

1. Auf dem Handy die [neueste Veröffentlichung](https://github.com/chris1989-sys/dienstzeit-tracker/releases/latest) öffnen.
2. Unter **Assets** die Datei `DienstzeitTracker-x.y.apk` herunterladen und antippen.
3. Android fragt einmalig, ob der Browser Apps installieren darf – erlauben und installieren.

Spätere Versionen findet die App selbst („Update verfügbar“) und installiert sie nach einem Tipp.

## Funktionen

- **Dienstbeginn / Dienstende** mit einem Knopf; ein versehentliches Dienstende lässt sich
  einige Sekunden lang rückgängig machen.
- **Fortschritt** in Prozent von 8 Stunden (480 Minuten, Pause inklusive). Die Zahl läuft
  über 100 % weiter (Überstunden), der Balken wechselt dann die Farbe. Ein kleines gelbes
  Auto fährt auf dem Balken mit.
- **Automatisches Dienstende** nach 10 Stunden – auch im Hintergrund und bei gesperrtem Display.
- **Pannen heute**: Zähler mit + und −, beginnt bei jedem Dienstbeginn bei 0 und wird mit
  der Schicht gespeichert.
- **Hinweise** bei 50 % („Die Hälfte hast du geschafft, weiter so.“) und nach 420 Minuten
  („Nur noch 1 Stunde, gleich ist Feierabend.“).
- **Historie** aller Schichten (Datum, Beginn, Ende, Dauer, Pannen), unbegrenzt gespeichert.
- **Zuverlässig im Hintergrund**: Vordergrund-Dienst mit Dauerbenachrichtigung, System-Wecker
  als Sicherheitsnetz, Fortsetzen nach einem Neustart des Handys.
- **Bedienung aus der Benachrichtigung**: Die Dauerbenachrichtigung zeigt den Balken mit dem
  Auto und hat die Knöpfe „Panne +1“ und „Dienstende“ (mit „Rückgängig“) – die App muss dafür
  nicht geöffnet werden.
- **Hilfe-Seite** mit direkten Sprüngen in die Benachrichtigungs- und Akku-Einstellungen.
- **Update-Check** über die GitHub-Releases dieses Projekts.

## Berechtigungen

| Berechtigung | Wofür |
| --- | --- |
| Benachrichtigungen | Dauerbenachrichtigung und Hinweise |
| Akku-Optimierung ignorieren | Damit Android die laufende Schicht nicht anhält |
| Exakte Wecker | Pünktliche Hinweise und automatisches Dienstende |
| Start nach Neustart | Laufende Schicht nach dem Hochfahren fortsetzen |
| Internet | Nur für die Update-Suche und den Download neuer Versionen |
| Apps installieren | Heruntergeladenes Update an den Android-Installationsdialog übergeben |

## Technik

Kotlin, natives Android (minSdk 26, targetSdk 36), Material-Komponenten, Room (SQLite),
Coroutines. Kein Tracking, keine Werbung, keine Dienste Dritter.

```
app/src/main/java/.../core      Schicht-Regeln, Datenzugriff, Wecker, Benachrichtigungen
app/src/main/java/.../data      Room-Datenbank
app/src/main/java/.../service   Vordergrund-Dienst
app/src/main/java/.../receiver  Neustart- und Wecker-Empfänger
app/src/main/java/.../ui        Startseite, Historie, Hilfe, Balken mit Auto
app/src/main/java/.../update    Update-Check über GitHub
```

## Selbst bauen

Voraussetzungen: JDK 17 oder neuer (z. B. das von Android Studio) und das Android-SDK
(Plattform 36). Android Studio ist nicht nötig.

```
gradlew.bat testDebugUnitTest assembleDebug
```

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
