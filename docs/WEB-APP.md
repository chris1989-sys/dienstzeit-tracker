# Web-App

Der Dienstzeit Tracker als Web-App – gedacht für das iPhone, läuft aber in jedem aktuellen
Browser: <https://dienstzeit-tracker.web.app>

Sie enthält den Tracker selbst (Dienstbeginn/Dienstende, Prozentanzeige, Pannen-Zähler,
Historie) und – nach freiwilliger Anmeldung – „Freunde im Dienst“ sowie die Sicherung der
Schichten im Konto. Sie benutzt dieselbe Datenbank und dieselben Regeln wie die Android-App
([FREUNDE-BACKEND.md](FREUNDE-BACKEND.md)); wer sich auf beiden mit demselben Google-Konto
anmeldet, hat dieselben Freunde und dieselbe Historie.

## 1. Auf dem iPhone einrichten

1. Die Adresse in **Safari** öffnen.
2. Teilen-Symbol → **„Zum Home-Bildschirm“**. Die App startet danach ohne Adresszeile.
3. Die App **vom Home-Bildschirm** öffnen und erst dort unter „Freunde“ anmelden: Sie hat einen
   eigenen Speicher, getrennt vom Safari-Reiter.
4. Benachrichtigungen einschalten (Seite „Freunde“). Apple lässt sie nur für Web-Apps auf dem
   Home-Bildschirm zu (ab iOS 16.4), nicht im Safari-Reiter.

**Voraussetzung:** iOS 15 oder neuer – also iPhone 6s und neuer. Ältere Geräte (iPhone 5s und 6
bleiben bei iOS 12 stehen) können das Programm der App nicht ausführen. Sie zeigen statt toter
Schaltflächen den Hinweis „Dieses Gerät ist für die Web-App zu alt“ (Abschnitt 9).

## 2. Was sie kann

| Bereich | Verhalten |
| --- | --- |
| Tracker | Dienstbeginn/Dienstende mit Abfrage zum Dienstbeginn (nächstgelegene volle Stunde, genau oder frei eingegeben; bis 30 Minuten in die Zukunft) – könnte der letzte Dienst noch laufen, zuerst die Frage „Gehört das zum vorherigen Dienst?“, Prozent von 480 Minuten (über 100 % läuft weiter), Zähler für Pannen mit + und − (bei jedem Dienstbeginn wieder 0), auf Wunsch dazu Batterien und Mitgliedschaften – Pannen und Mitgliedschaften auf Wunsch mit Unterkategorien (Einstellungen, Zahnrad oben; Aufschlüsselung per Tipp auf die Summe), automatisches Dienstende 10:45 Stunden nach Dienstbeginn (10 Stunden Arbeitszeit plus 45 Minuten Pause), „Rückgängig“ nach einem Dienstende. Die Prozentanzeige rechnet der Browser laufend aus dem gespeicherten Dienstbeginn. |
| Historie | Alle abgeschlossenen Schichten mit Datum, Beginn, Ende, Dauer und Zählern (Batterien und Mitgliedschaften, wenn eingeschaltet oder gezählt); mit Unterkategorien ist die Summe antippbar (Aufschlüsselung, nur lesend). |
| Ohne Anmeldung | Der Tracker arbeitet nur im Speicher des Browsers. Es wird keine Verbindung zur Datenbank aufgebaut. |
| Mit Anmeldung | Der laufende Dienst und die Historie liegen zusätzlich im Konto (`/shift`, `/history`) – samt aller Zähler –, die Einstellungen unter `/settings`, dazu „Freunde im Dienst“ wie in der Android-App. |
| Freunde | Wie in der Android-App. Zu Freunden im Dienst stehen das voraussichtliche Dienstende (8 Stunden nach Beginn) und die Restzeit, danach die Überstunden. Offene Freundschaftsanfragen zeigt eine rote Zahl am Freunde-Symbol in der Kopfzeile. |
| Hinweise | Bei 50 %, eine Stunde vor Schluss, 8:45 Stunden nach Dienstbeginn („Achte auf deine 2. Pause vor der 9. Stunde.“), 7:30 Stunden nach Dienstbeginn der Tagesabschluss am EC-Gerät (nur mit verkaufter Batterie) und beim automatischen Dienstende. Ist die Seite offen, zeigt sie den Hinweis selbst; ist sie zu, kommt er als Push-Nachricht vom Push-Dienst (Abschnitt 6). |

## 3. Aufbau

Reines JavaScript ohne Oberflächen-Bibliothek, gebündelt mit esbuild. Von Firebase werden nur
die Bausteine für Anmeldung, Echtzeit-Lesen und Push benutzt.

| Datei (`web/src`) | Aufgabe |
| --- | --- |
| `store.js` | Stand auf dem Gerät und die Regeln, nach denen er sich ändert. Kennt weder Firebase noch die Oberfläche. |
| `sync.js` | Abgleich zwischen Gerät und Konto. |
| `rest.js` | Schreib- und Lesezugriffe über die REST-Schnittstelle der Datenbank, mit den drei Ergebnissen „angenommen“, „abgelehnt“, „später noch einmal“. |
| `cloud.js` | Firebase-Anbindung (Anmeldung, Echtzeit-Lesen). |
| `friends.js`, `friendsmath.js` | Freunde im Dienst. |
| `login.js`, `oauth.js` | Anmeldung mit Google. |
| `push.js` | Benachrichtigungen einrichten. |
| `shiftmath.js` | Rechenregeln der Schicht (Prozent, Schwellen, Dauer). |
| `app.js` | Oberfläche. |
| `sw.js` | Service Worker (Abschnitt 7). |

## 4. Erst das Gerät, dann die Cloud

Jede Eingabe (Dienstbeginn, Dienstende, Panne ±) wird **sofort auf dem Gerät gespeichert** –
mit der Uhrzeit des Geräts im Moment der Eingabe. Was davon noch nicht im Konto steht, trägt
einen Merker. Der Abgleich rechnet bei jedem Lauf neu aus, was im Konto stehen soll, schreibt
es und hakt erst ab, was der Server bestätigt hat. Er läuft nach jeder Eingabe, beim Öffnen
der Seite, sobald der Browser wieder Netz meldet, und sonst in wachsenden Abständen (5 Sekunden
bis 2 Minuten).

Daraus folgt:

- Ohne Verbindung lässt sich weiterarbeiten; die Einträge werden nachgeliefert, auch wenn die
  Seite dazwischen geschlossen war.
- Im Konto steht immer der **Zeitpunkt des Ereignisses**, nicht der der Übertragung. Die
  Datenbank setzt dafür keine eigene Uhrzeit ein. (Einzige Ausnahme: der Zeitstempel einer
  Freundschaftsanfrage – dort verlangen die Regeln die Serverzeit, und sie ist kein
  Dienst-Ereignis.)
- Solange etwas wartet, zeigt die Startseite **„Wird synchronisiert, sobald Verbindung
  besteht“**.
- Wurde derselbe Dienst auf zwei Geräten verändert, gilt die spätere Änderung (`updatedAt`).

Reihenfolge je Lauf: laufender Dienst → Status für Freunde → Einstellungen → Sicherung der
Schichten (hoch und herunter) → dieses Gerät als Empfänger von Benachrichtigungen.

**Warum nicht der Zwischenspeicher von Firebase?** Die Echtzeit-Datenbank hat im Browser keinen
dauerhaften Zwischenspeicher: Schreibzugriffe, die beim Schließen der Seite noch warten, gingen
verloren. Deshalb hält die App den Stand selbst fest (`localStorage`) und schreibt über REST.
Das SDK dient nur zum Mitlesen in Echtzeit.

## 5. Anmeldung

Abgefragt wird ausschließlich der Umfang `openid` – keine E-Mail-Adresse, kein Name, kein Bild.

1. Die Seite springt zu Googles Anmeldeseite (`response_type=id_token`, `scope=openid`,
   `state`, `nonce`, `prompt=select_account`) mit dem OAuth-Client vom Typ „Web“ des Projekts.
2. Google springt zurück zu `<Web-App>/__/auth/handler`. Diese Adresse ist für den Web-Client
   schon hinterlegt (Firebase trägt sie beim Anlegen ein); ausgeliefert wird sie vom eigenen
   Service Worker, der jeden Seitenaufruf mit der App beantwortet.
3. Die App liest das Token aus der Adresse, entfernt es dort sofort und prüft es: für diese
   App ausgestellt, passend zu dieser Anmeldung (`nonce`), nicht abgelaufen und **ohne jede
   Angabe zur Person**. Sonst wird es verworfen.
4. Erst dann geht es an Firebase (`GoogleAuthProvider.credential(idToken)`). Ein Zugriffstoken
   wird nie angefragt; es gibt also auch keine Freigabe, die zurückgegeben werden müsste.

Hinweis-Codes, falls die Anmeldung scheitert (stehen in der Meldung):

| Code | Bedeutung |
| --- | --- |
| G0 | Browser kann die Rücksprung-Seite nicht ausliefern (kein Service Worker, Speicher gesperrt) |
| G1 | Google meldet einen Fehler |
| G2 | Rücksprung passt nicht zu einer hier begonnenen Anmeldung oder ist zu alt |
| G4 | Token unbrauchbar oder enthält Angaben zur Person |
| G5 | Firebase nimmt das Token nicht an |

## 6. Benachrichtigungen

Die Web-App meldet das Gerät bei Firebase Cloud Messaging an (Web Push) und trägt seine
Installations-Kennung unter `users/<uid>/devices/<fid>` mit `platform: "web"` ein. Angezeigt
werden die Nachrichten vom Service Worker – ohne Firebase-Code, die Nachricht kommt als JSON an.

| Nachricht | Auslöser |
| --- | --- |
| „… ist im Dienst“ | Ein bestätigter Freund beginnt sichtbar seinen Dienst. |
| „… ist nicht mehr im Dienst“ | Sein Status verschwindet (Dienstende oder nicht mehr sichtbar) – zwei Minuten später, nur wenn der Dienstbeginn gemeldet war; ersetzt „… ist im Dienst“. Der Geräte-Eintrag trägt dafür `v: 2` (siehe FREUNDE-BACKEND.md). |
| „Die Hälfte hast du geschafft“ | 50 % des eigenen Dienstes |
| „Nur noch 1 Stunde“ | 420 Minuten |
| „2. Pause“ | 525 Minuten (8:45 Stunden nach Dienstbeginn); wer die Schwelle verpasst, bekommt den Hinweis nur bis 570 Minuten nachgereicht. |
| „Tagesabschluss am EC-Gerät“ | 450 Minuten (7:30 Stunden nach Dienstbeginn), nur wenn im Dienst eine Batterie verkauft wurde; wird die erste Batterie erst später gezählt, kommt er sofort. Einmal je Dienst. Per Push nur an Geräte mit `v` ≥ 3. |
| „Dienst automatisch beendet“ | 645 Minuten (10:45 Stunden nach Dienstbeginn); der Push-Dienst trägt das Dienstende dabei auch gleich ein. |

Ein Browser kann sich bei geschlossener Seite nicht selbst wecken. Die Hinweise zum
eigenen Dienst schickt deshalb der Push-Dienst (`backend/push-relay`): Er prüft die laufenden
Dienste unter `/shift` alle 15 Sekunden. Anders als bei Android muss ein Browser **jede**
Push-Nachricht anzeigen; ob „nur wenn ich selbst im Dienst bin“ zutrifft, entscheidet für
Web-Geräte deshalb der Push-Dienst anhand von `/shift/<uid>`.

Hinweis-Codes, solange die Einrichtung hängt:

| Code | Bedeutung |
| --- | --- |
| P1 | Browser unterstützt keine Push-Nachrichten |
| P2 | kein Service Worker |
| P3 | Fehler bei der Anmeldung am Push-Dienst (mit Fehlername) |
| P4 | keine Antwort vom Push-Dienst |
| P5 | keine Kennung erhalten |

In privaten Fenstern gibt es keine Push-Nachrichten.

## 7. Service Worker

1. Hält alle Dateien der App im Zwischenspeicher: Die App startet auch ohne Netz.
2. Beantwortet jeden Seitenaufruf mit der App – auch die Rücksprung-Adresse der Anmeldung.
3. Nimmt Push-Nachrichten entgegen und zeigt sie an. Nachrichten für ein anderes Konto, veraltete
   und unbekannte Nachrichten verwirft er.

Eine neue Version wird beim nächsten Öffnen geladen und ab dem darauffolgenden Start benutzt.

## 8. Bauen, testen, ausliefern

```
cd web
npm install
npm test          # Rechenregeln, Stand auf dem Gerät, Abgleich, Anmelde-Bausteine
npm run build     # nach web/dist
npm run deploy    # baut und liefert an Firebase Hosting aus (firebase login nötig)
```

`npm run build:dev` baut nach `web/dist-dev` eine Fassung, die gegen lokale Firebase-Emulatoren
und eine nachgebaute Google-Anmeldung läuft. Der Code dafür wird beim normalen Bau entfernt.

Die Antwort-Kopfzeilen (unter anderem eine strenge Content-Security-Policy: Skripte nur von
der eigenen Adresse, Verbindungen nur zu Google/Firebase) stehen in `web/firebase.json`.

## 9. Bekannte Grenzen

- **Die Web-App braucht für den Abgleich des Status und für Benachrichtigungen eine
  Internetverbindung.** Anders als die Android-App funktioniert sie nicht zuverlässig offline:
  Sie kann nur nachliefern, wenn sie geöffnet wird; im Hintergrund darf ein Browser nichts
  übertragen. Wer ohne Netz den Dienst beginnt und die Seite schließt, erscheint bei Freunden
  erst, wenn er sie mit Netz wieder öffnet – und bekommt bis dahin auch keine Hinweise.
- **Browser dürfen den Speicher einer Web-App löschen.** Safari räumt den Speicher von Seiten
  auf, die sieben Tage lang nicht benutzt wurden; Web-Apps auf dem Home-Bildschirm sind davon
  ausgenommen, bei knappem Speicher kann iOS aber auch dort löschen. Dann ist man abgemeldet,
  und was noch nicht übertragen war, ist weg. Alles Übertragene kommt nach der Anmeldung aus
  dem Konto zurück. Deshalb: zum Home-Bildschirm hinzufügen und anmelden.
- **Ältere Geräte.** Gebaut ist die App für Safari ab Version 15 (iOS 15) und aktuelle
  Ausgaben von Chrome, Edge und Firefox. Ein Browser, der das Programm nicht lesen kann
  (zum Beispiel iOS 12), würde nur tote Schaltflächen zeigen. Deshalb lädt die Seite vor der
  App die kleine Datei `assets/alt.js` in alter Schreibweise: Sie prüft, ob die benötigten
  Funktionen vorhanden sind, und zeigt sonst „Dieses Gerät ist für die Web-App zu alt“ samt
  erkannter iOS-Version. Startet die App aus einem anderen Grund nicht innerhalb von drei
  Sekunden, erscheint „Die App konnte nicht starten“ mit „Neu laden“. Rückfragen und Eingaben
  benutzen `<dialog>`; wo es das noch nicht gibt (Safari vor 15.4), zeigt die App dasselbe
  Fenster mit eigenen Mitteln.
- **Keine Dauerbenachrichtigung** mit laufendem Balken wie unter Android.
- **Hinweise kommen bei geschlossener Seite über das Netz** und können sich verspäten; die
  Android-App löst sie auf dem Handy aus und ist darin genauer.
- **Uhren:** Alle Zeiten stammen vom Gerät. Die Regeln dulden 15 Minuten Abweichung.

## 10. Bewusste Entscheidungen

- **Eigener dauerhafter Stand statt SDK-Zwischenspeicher** – siehe Abschnitt 4.
- **Eigener Push-Dienst statt Cloud Functions** für die Hinweise zum eigenen Dienst: Cloud
  Functions gibt es nur im kostenpflichtigen Tarif.
- **Anmeldung ohne Firebase-Hilfsseite:** `signInWithPopup`/`signInWithRedirect` mit dem
  Standard-Google-Anbieter fragen immer auch Profil und E-Mail-Adresse an.
- **Keine Bibliothek für die Oberfläche:** wenige Seiten, kleiner Download, nichts zu pflegen.
