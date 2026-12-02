# Freunde im Dienst – Backend

Beschreibt das Datenmodell, die Zugriffsregeln und die Abläufe der Funktion „Freunde im
Dienst“ **unabhängig von der Plattform**. Die Android-App ist nur ein Client davon; eine
spätere iOS-App oder Web-App (PWA) kann dieselbe Datenbank mit denselben Regeln benutzen.

Maßgeblich sind immer die Regeln in [`backend/database.rules.json`](../backend/database.rules.json)
und ihre Tests in [`backend/test`](../backend/test) – dieses Dokument erklärt sie.

## 1. Bausteine

| Baustein | Aufgabe |
| --- | --- |
| Firebase Authentication | Anmeldung mit Google, nur Scope `openid`. Ergebnis ist eine Firebase-Nutzer-ID (`uid`). |
| Firebase Realtime Database (Region `europe-west1`, Belgien) | Speichert Konten, Freundschaften und den Dienststatus. Zugriff über SDK **oder** über REST. |
| Firebase Cloud Messaging (FCM) | Stellt die Benachrichtigung „… ist im Dienst“ zu. |
| Push-Dienst ([`backend/push-relay`](../backend/push-relay)) | Kleines Node-Programm auf einem eigenen Server: beobachtet den Status und löst die FCM-Nachrichten aus. Ersetzt „Cloud Functions“, die es im kostenlosen Firebase-Tarif nicht gibt. |

Das Firebase-Projekt läuft im kostenlosen Tarif (Spark). Im Repository liegen nur die
öffentlichen Client-Angaben (`app/google-services.json`: Projekt-ID, App-ID, API-Schlüssel für
Clients). Sie sind dafür gedacht, in Apps ausgeliefert zu werden – der Schutz der Daten kommt
allein aus den Regeln unten. **Verwaltungs-Zugangsdaten (Dienstkonto-Schlüssel) liegen nie im
Repository**, sondern nur auf dem Server des Push-Dienstes.

## 2. Grundsätze

- **Kein Sammelzugriff.** Auf der obersten Ebene und auf den Sammelknoten (`/users`, `/codes`,
  `/profiles`, `/status`, `/friends`, `/requests`) ist Lesen verboten. Gelesen wird immer nur
  ein einzelner, benannter Eintrag. Es gibt keinen Pfad, der alle Nutzer oder alle Status liefert.
- **Schreiben nur Eigenes.** Jeder Nutzer schreibt nur unter seiner eigenen `uid` – mit zwei eng
  begrenzten Ausnahmen: eine Anfrage in den Eingang eines anderen legen und eine Freundschaft
  in beide Richtungen zugleich anlegen bzw. lösen.
- **Status nur für bestätigte Freunde.** Name und Status eines Nutzers kann nur lesen, wer mit
  ihm in **beide** Richtungen als Freund eingetragen ist.
- **So wenig Daten wie möglich.** Keine E-Mail-Adresse, kein Klarname, kein Profilbild, keine
  Schicht-Historie. Der Status existiert nur, solange jemand im Dienst **und** sichtbar ist.

## 3. Anmeldung (nur `openid`)

Der Client holt bei Google ein **ID-Token**, für das ausschließlich der Scope `openid` angefragt
wurde, und meldet sich damit bei Firebase Authentication an (`signInWithCredential` mit dem
Google-Anbieter). Firebase bildet aus der Kennnummer des Google-Kontos (Claim `sub`) die `uid`,
unter der alle Daten des Nutzers liegen. Im Anmeldekonto legt Firebase ab, **was im Token
steht** – deshalb darf im Token nichts außer der Kennnummer stehen.

### Woher das Token kommt, ist entscheidend

Nachgemessen im Dezember 2026 mit einem echten Google-Konto, jeweils nur Scope `openid`:

| Weg | Angaben | brauchbar? |
| --- | --- | --- |
| ID-Token von Googles Token-Endpunkt (`https://oauth2.googleapis.com/token`) | `iss`, `azp`, `aud`, `sub`, `at_hash`, `iat`, `exp` | **ja** |
| ID-Token aus Googles Anmeldung für Android („GoogleSignIn“ in den Play-Diensten) | zusätzlich `picture` (Adresse des Profilbilds) | nein |
| Credential Manager / Schaltfläche „Sign in with Google“ | fragen immer auch Name, E-Mail-Adresse und Bild an | nein |
| Zugriffstoken (Firebase fragt damit selbst bei Google nach) | `sub`, `picture` | nein |

Es bleibt also nur der Standard-Ablauf für installierte Apps über den Browser („OAuth 2.0 mit
PKCE“, RFC 8252):

1. Googles Anmeldeseite **im Browser** öffnen (kein eingebettetes Web-Fenster, das lehnt Google
   ab): `https://accounts.google.com/o/oauth2/v2/auth` mit `response_type=code`, `scope=openid`,
   `client_id`, `redirect_uri`, `state`, `nonce`, `code_challenge` (Verfahren `S256`) und
   `prompt=select_account`.
2. Den Code aus dem Rücksprung am Token-Endpunkt einlösen (`grant_type=authorization_code`,
   `code_verifier`). Ein Client-Geheimnis gibt es dabei nicht.
3. Das ID-Token prüfen, **bevor** es an Firebase geht: `aud` ist die eigene Client-ID, `nonce`
   ist der mitgeschickte Wert, und es enthält keine Angabe zur Person (`email`, `name`,
   `picture` …). Sonst verwerfen.
4. Nur das ID-Token an Firebase geben (`GoogleAuthProvider.credential(idToken)`) – **nie das
   Zugriffstoken**.
5. Die von Google erteilte Freigabe sofort zurückgeben (`https://oauth2.googleapis.com/revoke`
   mit dem Refresh- oder Zugriffstoken). Der Client braucht sie nicht mehr und behält so keinen
   Zugang zum Google-Konto.

### Anmelde-Zugang (OAuth-Client)

Im Projekt gibt es dafür einen OAuth-Client für installierte Apps. Die Google Cloud Console führt
ihn als Typ „iOS“; angelegt wurde er über den Eintrag „iOS-App“ im Firebase-Projekt. Er ist für
**alle** nativen Clients gedacht, auch für die Android-App:

- Client-ID: `163544678720-p04p3ba002d7u260qi7tkjnskeph3k0i.apps.googleusercontent.com`
  (öffentliche Kennung, kein Geheimnis)
- Rücksprung-Adresse: `com.googleusercontent.apps.163544678720-p04p3ba002d7u260qi7tkjnskeph3k0i:/oauth2redirect`

Warum dieser und kein anderer: Die von Firebase angelegten Clients vom Typ „Android“ lassen den
Rücksprung über ein eigenes Adress-Schema nicht zu („Custom URI scheme is not enabled for your
Android client“), und der Web-Client braucht zum Einlösen des Codes ein Geheimnis, das in einer
App nichts verloren hat. Firebase nimmt ID-Tokens für jeden OAuth-Client des eigenen Projekts an.

### Je Plattform

- **Android:** `GoogleLogin.kt` (Ablauf), `GoogleOAuth.kt` (Bausteine, mit Tests) und
  `LoginRedirectActivity` (Rücksprung). Die Anmeldeseite erscheint als Reiter über der App
  („Custom Tab“). Enthält ein Token wider Erwarten doch Angaben zur Person, fordert die App
  einmal ein frisches an (`grant_type=refresh_token`, `scope=openid`) und bricht sonst ab.
- **iOS (später):** derselbe Client und derselbe Ablauf, z. B. mit `ASWebAuthenticationSession`
  oder AppAuth. Das fertige Google-Sign-In-SDK fragt nach heutigem Stand immer auch Profil und
  E-Mail an.
- **Web/PWA (später):** weder `signInWithPopup` mit dem Standard-Google-Anbieter (fragt Profil
  und E-Mail an) noch die Schaltfläche „Sign in with Google“ benutzen. Eine reine Browser-App
  kann den Code-Ablauf oben nicht nutzen (kein eigenes Adress-Schema, Web-Client nur mit
  Geheimnis). In Frage kommt `response_type=id_token` mit dem Web-Client; dafür muss die
  Adresse der Web-App in der Google Cloud Console als Rücksprung eingetragen werden. **Vorher
  mit einem echten Konto nachmessen**, dass dieses Token nur die Kennnummer enthält – das ist
  noch nicht geprüft – und die Prüfung aus Schritt 3 auch dort einbauen.

Alle Clients melden sich im selben Firebase-Projekt an; dasselbe Google-Konto ergibt auf jeder
Plattform dieselbe `uid`.

**Bekannte Grenze:** Ein eigenes Adress-Schema kann sich auf einem Handy auch eine fremde App
eintragen. Den abgefangenen Code könnte sie nicht einlösen (dafür sorgt PKCE). Sie könnte aber
selbst eine Anmeldung „als Dienstzeit Tracker“ starten; dafür müsste der Nutzer die fremde App
installieren und die Anmeldung bei Google bewusst durchlaufen.

## 4. Datenmodell

Zeiten sind Millisekunden seit 1970 (UTC). `<uid>` = Firebase-Nutzer-ID, `<code>` =
sechsstelliger Freundescode (erste Ziffer nie 0).

```
/users/<uid>                      private Einstellungen – nur der Nutzer selbst
    code        "123456"          Freundescode, einmal vergeben, danach unveränderlich
    notify      "always" | "onDuty" | "off"     Benachrichtigungs-Wunsch
    visible     true | false      Schalter „Für Freunde sichtbar“ (Abgleich zwischen Geräten)
    devices/<fid>                 ein Eintrag je Gerät, das Benachrichtigungen bekommen soll
        platform   "android" | "web" | "ios"
        updatedAt  Zeit des letzten Eintragens
    outgoing/<code>  Zeit         Merkliste: An diese Codes habe ich eine offene Anfrage geschickt

/codes/<code>            = <uid>  Wem gehört der Code? Für Clients NICHT lesbar.

/profiles/<uid>/name     "Anna"   Anzeigename (1–30 Zeichen) – lesbar für den Nutzer und Freunde

/status/<uid>                     nur vorhanden, solange im Dienst UND sichtbar
    state       "onDuty"
    since       Dienstbeginn

/requests/<code>/<vonUid>         Anfrage an den Inhaber von <code>
    name        Anzeigename des Absenders
    code        Freundescode des Absenders
    ts          Zeit (vom Server gesetzt)

/friends/<uid>/<freundUid> = true bestätigte Freundschaft; steht immer in beiden Richtungen

/pushState/<uid>         = Zeit   Merkliste des Push-Dienstes („für diesen Dienstbeginn schon
                                  gemeldet“). Für Clients gesperrt.
```

`<fid>` ist die Firebase-Installations-Kennung des Geräts – die Adresse, an die FCM zustellt.

## 5. Regeln in Worten

| Pfad | Lesen | Schreiben |
| --- | --- | --- |
| `/users/<uid>` | nur der Nutzer | nur der Nutzer. `code` nur einmal und nur passend zu `/codes`. Feste Liste erlaubter Felder. |
| `/codes/<code>` | niemand | Anlegen: nur für sich selbst, nur wenn man noch keinen Code hat, zusammen mit `/users/<uid>/code`. Löschen: nur der Inhaber, zusammen mit seinem `code` und nur bei leerem Anfragen-Eingang. |
| `/profiles/<uid>` | der Nutzer und bestätigte Freunde | nur der Nutzer |
| `/status/<uid>` | der Nutzer und bestätigte Freunde | nur der Nutzer. `since` höchstens 15 Minuten in der Zukunft und höchstens 10 Stunden 15 Minuten alt. |
| `/requests/<code>` | der Inhaber des Codes (ganzer Eingang) | der Inhaber darf den ganzen Eingang leeren |
| `/requests/<code>/<von>` | der Absender (nur seine eigene Anfrage) | Anlegen: nur der Absender unter seiner `uid`, nur wenn es den Code gibt, er nicht der eigene ist und man mit dem Inhaber noch nicht befreundet ist; `name` und `code` müssen den eigenen Daten entsprechen. Löschen: Absender oder Inhaber. |
| `/friends/<uid>` | nur der Nutzer | Anlegen: nur wer eine an den **eigenen** Code gerichtete Anfrage des anderen annimmt – und nur beide Richtungen in einem Schritt. Löschen: jede der beiden Seiten, nur beide Richtungen in einem Schritt. |
| `/pushState` | niemand | niemand (nur der Push-Dienst mit Verwaltungszugriff) |

„Bestätigter Freund von X“ heißt in den Regeln immer: `/friends/X/<ich>` **und**
`/friends/<ich>/X` sind `true`.

Folgen daraus:

- Aus einem Freundescode lässt sich nicht ablesen, wem er gehört. Wer eine Anfrage schickt,
  erfährt nur „angenommen/abgelehnt“ dadurch, dass die Anfrage verschwindet – und sieht den
  anderen erst nach der Annahme in seiner Freundesliste.
- Niemand kann sich selbst zum Freund eines anderen machen: Die Freundschaft legt immer der an,
  der gefragt wurde.

## 6. Abläufe (Schreibzugriffe)

Zusammengehörige Änderungen werden in **einem** Schritt geschrieben (Multi-Path-Update auf
`/`), damit entweder alles gilt oder nichts. `null` löscht einen Eintrag.

**Konto einrichten** (Code würfeln: 100000–999999; lehnt die Datenbank ab, ist der Code
vergeben – neu würfeln):

```
codes/<code>          = <uid>
users/<uid>/code      = "<code>"
users/<uid>/notify    = "always"
users/<uid>/visible   = true
profiles/<uid>/name   = "<Name>"
```

**Anfrage senden** an `<zielCode>` (Ablehnung = Code unbekannt oder schon befreundet):

```
requests/<zielCode>/<uid>          = { name: <mein Name>, code: <mein Code>, ts: <Serverzeit> }
users/<uid>/outgoing/<zielCode>    = <Serverzeit>
```

Zurückziehen: beide Einträge auf `null`. Ist `requests/<zielCode>/<uid>` verschwunden, wurde
die Anfrage beantwortet – dann `users/<uid>/outgoing/<zielCode>` löschen.

**Anfrage annehmen** (ich bin Inhaber von `<meinCode>`, Anfrage kam von `<von>`):

```
friends/<uid>/<von>           = true
friends/<von>/<uid>           = true
requests/<meinCode>/<von>     = null
```

Ablehnen: nur `requests/<meinCode>/<von> = null`.

**Freund entfernen:** `friends/<uid>/<freund> = null` und `friends/<freund>/<uid> = null`.

**Status** (maßgeblich ist das Gerät: läuft eine Schicht und ist der Schalter an?):

```
im Dienst und sichtbar:   status/<uid> = { state: "onDuty", since: <Dienstbeginn> }
sonst:                    status/<uid> = null
```

Entfernt wird der Status bei Dienstende, beim automatischen Dienstende nach 10 Stunden, beim
Ausschalten von „Für Freunde sichtbar“, beim Abmelden und beim Löschen des Kontos. Ein Gerät
entfernt nur einen Status, den es selbst gesetzt hat. Ist das Handy im Funkloch, wird der
Abgleich nachgeholt, sobald wieder Netz da ist.

**Gerät für Benachrichtigungen eintragen:** bei FCM registrieren, dann

```
users/<uid>/devices/<fid> = { platform: "android", updatedAt: <Serverzeit> }
```

Die Android-App frischt den Eintrag höchstens einmal täglich auf und löscht ihn beim Abmelden.

**Abmelden:** eigenen Status und eigenen Geräte-Eintrag löschen, Gerät bei FCM abmelden. Das
Konto bleibt bestehen.

**Konto löschen** – alles in einem Schritt, danach das Anmeldekonto bei Firebase löschen:

```
status/<uid>, profiles/<uid>, users/<uid>           = null
codes/<meinCode>, requests/<meinCode>               = null
requests/<zielCode>/<uid>                           = null   (für jede eigene offene Anfrage)
friends/<uid>/<freund>, friends/<freund>/<uid>      = null   (für jeden Freund)
```

## 7. Lesen

1. `/users/<uid>` und `/profiles/<uid>/name` – eigenes Konto.
2. `/requests/<meinCode>` – eingegangene Anfragen.
3. `/friends/<uid>` – Liste der Freunde. Für jeden Freund einzeln:
   `/profiles/<freund>/name` und `/status/<freund>`.

Ein Status gilt nur, wenn `state == "onDuty"` und `since + 10 Stunden > jetzt`. Ältere Einträge
(Handy war beim Dienstende aus) behandelt jeder Client als „nicht im Dienst“; der Push-Dienst
räumt sie nach 10 Stunden 15 Minuten weg.

## 8. Zugriff ohne SDK (REST)

Jeder Pfad ist auch über HTTPS erreichbar – praktisch für eine Web-App oder für kurze
Schreibzugriffe im Hintergrund (so macht es die Android-App für Status und Geräte-Eintrag):

```
PUT    https://<datenbank>/status/<uid>.json?auth=<Firebase-ID-Token>     Körper: {"state":"onDuty","since":1796216100834}
DELETE https://<datenbank>/status/<uid>.json?auth=<Firebase-ID-Token>
GET    https://<datenbank>/status/<freund>.json?auth=<Firebase-ID-Token>
```

Die Adresse der Datenbank steht in `app/google-services.json` (`firebase_url`). Das ID-Token
liefert Firebase Authentication nach der Anmeldung; es gilt eine Stunde und wird vom SDK
erneuert. Antwort `401`/`403` = Regel verletzt oder Token abgelaufen.

## 9. Benachrichtigungen

Einstellung je Nutzer (`/users/<uid>/notify`): `always` (immer), `onDuty` (nur wenn ich selbst
im Dienst bin) oder `off`.

Ablauf:

1. Unter `/status/<uid>` erscheint ein Dienst (neu oder mit anderem `since`).
2. Der Push-Dienst prüft in `/pushState/<uid>`, ob dieser Dienstbeginn schon gemeldet wurde.
3. Für jeden **bestätigten** Freund, dessen `notify` nicht `off` ist, schickt er an jedes
   eingetragene Gerät (höchstens 10 je Nutzer) eine FCM-Nachricht, die **nur Daten** enthält:

   ```
   type  = "friendOnDuty"
   to    = <uid des Empfängers>
   uid   = <uid des Freundes, der im Dienst ist>
   name  = <sein Anzeigename>
   since = <Dienstbeginn>
   ```

4. Das empfangende Gerät entscheidet selbst, ob es eine Benachrichtigung zeigt: bei `onDuty`
   nur, wenn dort gerade eine Schicht läuft. Das kann nur das Gerät wissen – wer **unsichtbar**
   im Dienst ist, steht in keiner Datenbank. Jeder Dienstbeginn wird je Gerät höchstens einmal
   gezeigt; `to` verhindert, dass eine Meldung nach einem Kontowechsel beim Falschen landet.
5. Meldet Google, dass ein Gerät nicht mehr erreichbar ist (App gelöscht, abgemeldet), entfernt
   der Push-Dienst dessen Eintrag.

Derzeit kommen Benachrichtigungen nur auf Android an. Für eine Web-App (Web Push) ist die
Nachricht im Push-Dienst schon vorbereitet (`platform: "web"`), es fehlt nur der Client. Für
iOS wäre mehr nötig: Reine Daten-Nachrichten stellt Apple im Hintergrund nicht zuverlässig zu.
Ein iOS-Client bräuchte deshalb sichtbare Mitteilungen samt eigener Filterung auf dem Gerät
(Notification Service Extension) und im Push-Dienst einen Zusatz mit den APNs-Angaben.

## 10. Push-Dienst betreiben

Der Dienst braucht nur ausgehendes Internet – keinen offenen Port, keine eigenen Daten.

1. Dienstkonto im Google-Cloud-Projekt mit genau zwei Rollen: „Firebase Realtime Database
   Admin“ und „Firebase Cloud Messaging Admin“. Schlüsseldatei (JSON) erzeugen und **nur** auf
   dem Server ablegen: `~/data/dienstpush/serviceaccount.json`, nur für den Besitzer lesbar.
2. Den Ordner `backend/push-relay` auf den Server kopieren und dort starten:

   ```
   sh deploy.sh 1
   ```

   Das baut das Docker-Abbild und startet den Container (schreibgeschütztes Dateisystem, ohne
   Sonderrechte, Schlüssel nur lesend eingehängt, startet nach einem Neustart von selbst).
   Name und Ordner lassen sich mit den Umgebungsvariablen `NAME` und `DATA_DIR` ändern.
3. Kontrolle: `docker logs -f <Name>` – erwartet werden „Push-Dienst gestartet“ und „Mit der
   Datenbank verbunden“. Das Protokoll enthält keine Namen und keine Nutzer-IDs.

Fällt der Dienst aus, funktioniert alles andere weiter (Freundesliste, Status) – es kommen nur
keine Benachrichtigungen. Nach dem Wiederanlauf holt er noch laufende Dienste nach.

## 11. Regeln ändern und testen

```
cd backend
npm install
npm test               # Regel-Tests und Tests des Push-Dienstes gegen den lokalen Emulator (braucht Java)
npm run deploy:rules   # Regeln ins Firebase-Projekt einspielen (firebase login nötig)
```

Die Tests prüfen unter anderem: kein Lesen auf Sammelknoten, kein Lesen fremder Status ohne
beidseitige Freundschaft, keine einseitig angelegte Freundschaft, kein Raten oder Auslesen von
Codes, vollständiges Löschen eines Kontos.

## 12. Bewusste Entscheidungen und Grenzen

- **Realtime Database statt Firestore:** Die Bedingung „nur beidseitig bestätigte Freunde“
  lässt sich pfadgenau in den Regeln ausdrücken, und jeder Pfad ist ohne SDK per REST erreichbar.
- **Eigener Push-Dienst statt Cloud Functions:** Cloud Functions gibt es nur im
  kostenpflichtigen Tarif.
- **Freundescode sechsstellig und zufällig:** 900.000 Möglichkeiten. Raten bringt nichts ein –
  eine Anfrage muss vom Inhaber bestätigt werden, und der Code verrät nichts über ihn.
- **Keine Mengenbegrenzung für Anfragen:** Wer angemeldet ist, könnte Codes durchprobieren und
  Anfragen streuen. Er erfährt dabei nur, ob es einen Code gibt; die Empfänger sehen eine
  Anfrage mit seinem Anzeigenamen und können sie ablehnen. Für einen kleinen Kollegenkreis
  reicht das; bei Missbrauch lässt sich das Konto in der Firebase-Konsole sperren.
- **Uhren:** Der Dienstbeginn kommt vom Gerät. Die Regeln dulden 15 Minuten Abweichung.
- **Mehrere Geräte je Konto** sind möglich; jedes trägt sich unter `devices` ein. Der Status
  gehört dem Gerät, das ihn gesetzt hat.
- **Ohne Anmeldung** baut die Android-App keine Verbindung zu Firebase auf.
- **Sicherungen:** Die lokalen Merker der Funktion gelten nur für das jeweilige Gerät und sind
  von der Android-Sicherung ausgenommen; nach dem Zurückspielen holt sich die App die
  Einstellungen aus dem Konto.

## 13. Was ein weiterer Client (iOS, PWA) tun muss

1. Im selben Firebase-Projekt eine App anlegen (Web) bzw. den vorhandenen Eintrag „iOS-App“
   verwenden und deren Client-Konfiguration nehmen. Der iOS-Eintrag besteht schon, weil an ihm
   der Anmelde-Zugang aus Abschnitt 3 hängt – er darf deshalb nicht gelöscht werden, auch
   solange es keine iOS-App gibt.
2. Anmeldung wie in Abschnitt 3 (nur `openid`, Token vor der Weitergabe prüfen).
3. Lesen und Schreiben genau nach den Abschnitten 6 und 7 – per SDK oder REST.
4. Für Benachrichtigungen: bei FCM registrieren, Geräte-Eintrag mit passender `platform`
   schreiben und die Daten-Nachricht aus Abschnitt 9 auswerten.

An der Datenbank und den Regeln muss dafür nichts geändert werden. Der Push-Dienst kann eine
Web-App schon bedienen; für iOS-Benachrichtigungen braucht er den in Abschnitt 9 genannten Zusatz.
