# Freunde im Dienst und Sicherung – Backend

Beschreibt das Datenmodell, die Zugriffsregeln und die Abläufe der Funktion „Freunde im
Dienst“ und der Sicherung der Schichten im Konto – **unabhängig von der Plattform**. Clients
sind die Android-App und die Web-App ([WEB-APP.md](WEB-APP.md)); beide benutzen dieselbe
Datenbank mit denselben Regeln.

Maßgeblich sind immer die Regeln in [`backend/database.rules.json`](../backend/database.rules.json)
und ihre Tests in [`backend/test`](../backend/test) – dieses Dokument erklärt sie.

## 1. Bausteine

| Baustein | Aufgabe |
| --- | --- |
| Firebase Authentication | Anmeldung mit Google, nur Scope `openid`. Ergebnis ist eine Firebase-Nutzer-ID (`uid`). |
| Firebase Realtime Database (Region `europe-west1`, Belgien) | Speichert Konten, Freundschaften, den Dienststatus und die Sicherung der Schichten. Zugriff über SDK **oder** über REST. |
| Firebase Cloud Messaging (FCM) | Stellt die Benachrichtigungen zu (Android und Web Push). |
| Firebase Hosting | Liefert die Web-App aus (`dienstzeit-tracker.web.app`). |
| Push-Dienst ([`backend/push-relay`](../backend/push-relay)) | Kleines Node-Programm auf einem eigenen Server: beobachtet den Status und die laufenden Dienste der Web-Nutzer und löst die FCM-Nachrichten aus. Ersetzt „Cloud Functions“, die es im kostenlosen Firebase-Tarif nicht gibt. |

Das Firebase-Projekt läuft im kostenlosen Tarif (Spark). Im Repository liegen nur die
öffentlichen Client-Angaben (`app/google-services.json` und `web/src/config.js`: Projekt-ID,
App-ID, API-Schlüssel für Clients). Sie sind dafür gedacht, in Apps ausgeliefert zu werden – der Schutz der Daten kommt
allein aus den Regeln unten. **Verwaltungs-Zugangsdaten (Dienstkonto-Schlüssel) liegen nie im
Repository**, sondern nur auf dem Server des Push-Dienstes.

## 2. Grundsätze

- **Kein Sammelzugriff.** Auf der obersten Ebene und auf den Sammelknoten (`/users`, `/codes`,
  `/profiles`, `/status`, `/friends`, `/requests`, `/shift`, `/history`) ist Lesen verboten. Gelesen wird immer nur
  ein einzelner, benannter Eintrag. Es gibt keinen Pfad, der alle Nutzer oder alle Status liefert.
- **Schreiben nur Eigenes.** Jeder Nutzer schreibt nur unter seiner eigenen `uid` – mit zwei eng
  begrenzten Ausnahmen: eine Anfrage in den Eingang eines anderen legen und eine Freundschaft
  in beide Richtungen zugleich anlegen bzw. lösen.
- **Status nur für bestätigte Freunde.** Name und Status eines Nutzers kann nur lesen, wer mit
  ihm in **beide** Richtungen als Freund eingetragen ist.
- **So wenig Daten wie möglich.** Keine E-Mail-Adresse, kein Klarname, kein Profilbild. Der
  Status existiert nur, solange jemand im Dienst **und** sichtbar ist.
- **Die Sicherung gehört nur dem Nutzer.** Seine abgeschlossenen Schichten (`/history/<uid>`)
  und sein laufender Dienst in der Web-App (`/shift/<uid>`) kann ausschließlich er selbst lesen
  und schreiben – ohne Ausnahme, auch nicht für bestätigte Freunde. (Die Regeln gelten für alle
  Apps und Nutzer; wie bei jeder Datenbank hat der Betreiber des Firebase-Projekts technisch
  Verwaltungszugriff.)
- **Zeiten kommen vom Gerät.** Dienstbeginn, Dienstende und Änderungen am Pannen-Zähler tragen
  die Uhrzeit des Geräts im Moment des Ereignisses, nicht die des Servers bei der Ankunft. So
  stimmen Zeitpunkt und Reihenfolge auch dann, wenn ein Eintrag erst später übertragen wird.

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
- **Web-App:** Eine reine Browser-App kann den Code-Ablauf oben nicht nutzen (kein eigenes
  Adress-Schema, Web-Client nur mit Geheimnis). Sie fragt deshalb mit dem Web-Client des
  Projekts direkt ein ID-Token an (`response_type=id_token`, `scope=openid`, `nonce`) und
  prüft es wie in Schritt 3, bevor es an Firebase geht. Ein Zugriffstoken entsteht dabei nicht,
  Schritt 5 entfällt. Rücksprung-Adresse ist `<Web-App>/__/auth/handler`; sie ist für den
  Web-Client schon hinterlegt. `signInWithPopup` mit dem Standard-Google-Anbieter und die
  Schaltfläche „Sign in with Google“ scheiden aus, weil sie Profil und E-Mail-Adresse anfragen.
  Einzelheiten: [WEB-APP.md](WEB-APP.md), Abschnitt 5.
- **iOS (native App, bisher nicht gebaut):** derselbe Client und derselbe Ablauf wie bei
  Android, z. B. mit `ASWebAuthenticationSession` oder AppAuth. Das fertige
  Google-Sign-In-SDK fragt nach heutigem Stand immer auch Profil und E-Mail an.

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
        v          Fassung: welche Push-Nachrichten die App kennt (2 = auch "friendOffDuty",
                   3 = auch "shiftEcClose"; fehlt = 1)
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

/shift/<uid>                      laufender Dienst eines Nutzers der Web-App – nur er selbst;
                                  existiert nur, solange der Dienst läuft
    start       offizieller Dienstbeginn (Uhr des Geräts; auf Wunsch korrigiert, bis zu
                30 Minuten in der Zukunft)
    pannen      Pannen insgesamt, 0–999
    pannenDetail       davon je Unterkategorie { weiterfahrt: 2, … } – nur Werte ab 1 (optional)
    batterien          Batterien – eigene Zahl, KEINE Pannen (optional, seit 1.7.1)
    mitglieder         Mitgliedschaften insgesamt, 0–999 (optional, fehlt = 0)
    mitgliederDetail   davon je Unterkategorie (optional)
    sepa               SEPA-Lastschriften – NICHT Teil der Mitgliedschaften (optional)
    updatedAt   Zeit der letzten Eingabe (Uhr des Geräts)

/history/<uid>/<start>            Sicherung einer abgeschlossenen Schicht – nur der Nutzer selbst;
                                  <start> = Dienstbeginn als 13 Ziffern
    start       Dienstbeginn
    end         Dienstende (höchstens 10:45 Stunden nach dem Beginn)
    pannen      Pannen insgesamt, 0–999
    pannenDetail, batterien, mitglieder, mitgliederDetail, sepa   wie unter /shift (optional)
    auto        true, wenn automatisch beendet – 10:45 Stunden nach dem Beginn (fehlt sonst)

/settings/<uid>                   Einstellungen, die mit dem Konto wandern – nur der Nutzer selbst
    pannen      { weiterfahrt: true, … }   angehakte Pannen-Unterkategorien (optional)
    zaehler     { batterien: true, mitglieder: true }   Zähler auf der Startseite (optional, seit 1.7.1)
    mitglieder  { kind: true, … }          Mitgliedschaften mit Unterkategorien: alle neun (optional)
    sepa        true – mit Unterkategorien der Mitgliedschaften (optional)
    updatedAt   Zeit der letzten Änderung (Uhr des Geräts) – die jüngere Änderung gewinnt

/pushState/<uid>         = Zeit   Merkliste des Push-Dienstes („für diesen Dienstbeginn schon
                                  gemeldet“; nach der Meldung „nicht mehr im Dienst“ wieder
                                  gelöscht). Für Clients gesperrt.
/shiftPush/<uid>                  Merkliste des Push-Dienstes („für diesen Dienst schon an 50 %,
                                  die letzte Stunde bzw. die zweite Pause erinnert“):
                                  start, half, lastHour, secondBreak, ecClose (nur wenn
                                  gemeldet). Für Clients gesperrt.
```

Datum und Dauer einer Schicht stehen nicht eigens in der Sicherung – sie ergeben sich aus
Beginn und Ende.

Schlüssel der Unterkategorien – Pannen: `weiterfahrt`, `weiterfahrtBeschraenkt`,
`keineAktion`, `selbstGeschleppt`, `fehlfahrt`, `abschleppenPhz`, `blSchutzbrief`,
`batterien`; Mitgliedschaften: `kind`, `basisEinzel`, `basisPartner`, `plusEinzel`,
`plusPartner`, `premiumEinzel`, `premiumPartner`, `upgradePlus`, `upgradePremium`. Sie
stehen so in den Regeln, in `core/Tally.kt` und `web/src/tally.js` und dürfen nie
umbenannt werden. Die Summe einer Unterteilung ist nie größer als die Gesamtzahl (der Rest
wurde ohne Unterkategorie gezählt); ältere App-Versionen lesen weiterhin nur `pannen`.

Version 1.7.0 führte Batterien als Pannen-Unterkategorie `batterien` (in `pannen`
enthalten) und Mitgliedschafts-Unterkategorien und SEPA als einzelne Haken. Die Regeln lassen
diese Form weiter zu (Geräte, die noch nicht aktualisiert sind); neuere Versionen rechnen sie
beim Lesen um: `pannenDetail.batterien` zählt als `batterien`, die Pannen werden um diese
Zahl kleiner, und einzeln angehakte Mitgliedschafts-Unterkategorien (oder SEPA) bedeuten
„Mitgliedschaften mit Unterkategorien“. Umgekehrt schreiben neuere Versionen bei
„mit Unterkategorien“ alle neun Haken und `sepa`, sodass 1.7.0 dasselbe anzeigt. Die Android-App führt den laufenden Dienst nur auf dem Handy und schreibt
`/shift` nicht; sie benutzt von den neuen Pfaden nur `/history`.

`<fid>` ist die Firebase-Installations-Kennung des Geräts – die Adresse, an die FCM zustellt.

## 5. Regeln in Worten

| Pfad | Lesen | Schreiben |
| --- | --- | --- |
| `/users/<uid>` | nur der Nutzer | nur der Nutzer. `code` nur einmal und nur passend zu `/codes`. Feste Liste erlaubter Felder. |
| `/codes/<code>` | niemand | Anlegen: nur für sich selbst, nur wenn man noch keinen Code hat, zusammen mit `/users/<uid>/code`. Löschen: nur der Inhaber, zusammen mit seinem `code` und nur bei leerem Anfragen-Eingang. |
| `/profiles/<uid>` | der Nutzer und bestätigte Freunde | nur der Nutzer |
| `/status/<uid>` | der Nutzer und bestätigte Freunde | nur der Nutzer. `since` höchstens 45 Minuten in der Zukunft (aufgerundeter Dienstbeginn bis 30 Minuten plus 15 Minuten Abweichung der Uhr) und höchstens 11 Stunden alt (10:45 Stunden Dienst plus 15 Minuten Abweichung). |
| `/requests/<code>` | der Inhaber des Codes (ganzer Eingang) | der Inhaber darf den ganzen Eingang leeren |
| `/requests/<code>/<von>` | der Absender (nur seine eigene Anfrage) | Anlegen: nur der Absender unter seiner `uid`, nur wenn es den Code gibt, er nicht der eigene ist und man mit dem Inhaber noch nicht befreundet ist; `name` und `code` müssen den eigenen Daten entsprechen. Löschen: Absender oder Inhaber. |
| `/friends/<uid>` | nur der Nutzer | Anlegen: nur wer eine an den **eigenen** Code gerichtete Anfrage des anderen annimmt – und nur beide Richtungen in einem Schritt. Löschen: jede der beiden Seiten, nur beide Richtungen in einem Schritt. |
| `/shift/<uid>` | nur der Nutzer | nur der Nutzer. `start` höchstens 45 Minuten in der Zukunft und höchstens 11 Stunden alt; `updatedAt` höchstens 30 Minuten vor `start`. Zähler (`pannen`, `batterien`, `mitglieder`, `sepa`) ganze Zahlen von 0 bis 999, Unterkategorien nur bekannte Schlüssel mit Werten ab 1. Feste Liste erlaubter Felder. |
| `/history/<uid>` | nur der Nutzer | nur der Nutzer. Schlüssel aus 13 Ziffern; `end` nicht vor `start`, höchstens 10:45 Stunden danach und höchstens 45 Minuten in der Zukunft; Zähler wie unter `/shift`. Feste Liste erlaubter Felder. |
| `/settings/<uid>` | nur der Nutzer | nur der Nutzer. `updatedAt` Pflicht; nur bekannte Unterkategorien und Zähler (`zaehler`: `batterien`, `mitglieder`) mit dem Wert `true`. |
| `/pushState`, `/shiftPush` | niemand | niemand (nur der Push-Dienst mit Verwaltungszugriff) |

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

Entfernt wird der Status bei Dienstende, beim automatischen Dienstende (10:45 Stunden nach
Dienstbeginn), beim
Ausschalten von „Für Freunde sichtbar“, beim Abmelden und beim Löschen des Kontos. Ein Gerät
entfernt nur einen Status, den es selbst gesetzt hat. Ist das Handy im Funkloch, wird der
Abgleich nachgeholt, sobald wieder Netz da ist.

**Laufender Dienst in der Web-App** (zusätzlich zum Status oben, unabhängig vom Schalter
„Für Freunde sichtbar“):

```
Dienstbeginn:       shift/<uid> = { start: <jetzt>, pannen: 0, updatedAt: <jetzt> }
Panne + oder −:     shift/<uid> = { start, pannen: <neu>, updatedAt: <jetzt> }
Dienstende:         history/<uid>/<start> = { start, end: <jetzt>, pannen }
                    shift/<uid>           = null
```

„Jetzt“ ist immer die Uhr des Geräts im Moment der Eingabe. Haben zwei Geräte denselben Dienst
verändert, gilt der Eintrag mit dem späteren `updatedAt`.

**Schicht sichern** (Android-App und Web-App, bei jedem Dienstende; mehrere auf einmal als
ein Schreibzugriff auf `history/<uid>`):

```
history/<uid>/<start> = { start, end, pannen }            (plus auto: true nach automatischem Ende)
```

Wird ein Dienstende zurückgenommen („Rückgängig“), verschwindet der Eintrag wieder
(`= null`). Beide Clients merken sich je Schicht, ob sie im Konto angekommen ist, und liefern
nach, sobald wieder Netz da ist.

**Sicherung zurückholen:** `history/<uid>` lesen – nach jeder Anmeldung sofort (neues Gerät,
Neuinstallation), danach gelegentlich, damit Schichten vom jeweils anderen Gerät erscheinen.
Was es auf dem Gerät noch nicht gibt, wird übernommen. Wartet auf dem Gerät eine Schicht mit
demselben Beginn noch auf die Übertragung, gewinnt das Gerät; sonst gilt der Stand im Konto.
Ein laufender Dienst wird nie überschrieben.

**Gerät für Benachrichtigungen eintragen:** bei FCM registrieren, dann

```
users/<uid>/devices/<fid> = { platform: "android" | "web", updatedAt: <Zeit> }
```

Beide Clients frischen den Eintrag gelegentlich auf und löschen ihn beim Abmelden.

**Abmelden:** eigenen Status und eigenen Geräte-Eintrag löschen, Gerät bei FCM abmelden. Das
Konto und die Sicherung bleiben bestehen; von diesem Gerät wird nichts mehr übertragen.

**Konto löschen** – alles in einem Schritt, danach das Anmeldekonto bei Firebase löschen:

```
status/<uid>, profiles/<uid>, users/<uid>           = null
history/<uid>, shift/<uid>                          = null
codes/<meinCode>, requests/<meinCode>               = null
requests/<zielCode>/<uid>                           = null   (für jede eigene offene Anfrage)
friends/<uid>/<freund>, friends/<freund>/<uid>      = null   (für jeden Freund)
```

## 7. Lesen

1. `/users/<uid>` und `/profiles/<uid>/name` – eigenes Konto.
2. `/requests/<meinCode>` – eingegangene Anfragen.
3. `/friends/<uid>` – Liste der Freunde. Für jeden Freund einzeln:
   `/profiles/<freund>/name` und `/status/<freund>`.
4. `/history/<uid>` – die eigene Sicherung; in der Web-App außerdem `/shift/<uid>`.

Ein Status gilt nur, wenn `state == "onDuty"` und `since + 10:45 Stunden > jetzt`. Ältere
Einträge (Handy war beim Dienstende aus) behandelt jeder Client als „nicht im Dienst“; der
Push-Dienst räumt sie nach 11 Stunden weg.

Reine Anzeige, ohne eigene Daten: Zu einem Freund im Dienst zeigen die Clients das
voraussichtliche Dienstende `since + 8 Stunden` und die Restzeit bis dahin, danach die
Überstunden. Die rote Zahl am Freunde-Symbol ist die Anzahl der Einträge unter
`/requests/<meinCode>`.

### Zeiten

Alle Schwellen zählen ab Dienstbeginn, Pausen eingeschlossen:

| Minuten seit Dienstbeginn | Bedeutung |
| --- | --- |
| 240 | Halbzeit (50 %) |
| 420 | „Nur noch 1 Stunde“ |
| 480 | 100 % – 7:30 Stunden Arbeitszeit plus 30 Minuten Pause |
| 525 | Erinnerung an die zweite Pause: Ab 9 Stunden Arbeitszeit sind es 45 statt 30 Minuten |
| 645 | automatisches Dienstende – 10 Stunden Arbeitszeit plus 45 Minuten Pause |

Android-App, Web-App, Regeln und Push-Dienst müssen dieselben Werte benutzen
(`ShiftMath.kt`, `web/src/shiftmath.js`, `database.rules.json`, `push-relay/relay.js`).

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

1. Unter `/status/<uid>` erscheint ein Dienst (neu oder mit anderem `since`). Der Push-Dienst
   wartet zwei Minuten, ob er sich noch ändert: Wer den Dienstbeginn gleich nach dem Tipp
   korrigiert (aufrunden, abrunden, freie Uhrzeit), löst so nur **eine** Meldung aus – mit dem
   korrigierten Beginn. Endet der Dienst in dieser Zeit, geht nichts hinaus. Gilt ab Push-Dienst
   Version 5 (App 1.7); die Freundesliste zeigt den Status sofort.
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

4. Ein **Android-Gerät** entscheidet selbst, ob es eine Benachrichtigung zeigt: bei `onDuty`
   nur, wenn dort gerade eine Schicht läuft. Das kann nur das Gerät wissen – wer **unsichtbar**
   im Dienst ist, steht dort in keiner Datenbank. Ein **Browser** muss dagegen jede
   Push-Nachricht anzeigen; für Web-Geräte entscheidet deshalb der Push-Dienst: Bei `onDuty`
   schickt er nur, wenn unter `/shift/<uid>` ein Dienst des Empfängers läuft. Jeder
   Dienstbeginn wird je Gerät höchstens einmal gezeigt; `to` verhindert, dass eine Meldung
   nach einem Kontowechsel beim Falschen landet.
5. Meldet Google, dass ein Gerät nicht mehr erreichbar ist (App gelöscht, abgemeldet), entfernt
   der Push-Dienst dessen Eintrag.

### „… ist nicht mehr im Dienst“ (ab Push-Dienst Version 7, App 1.7.3)

Verschwindet `/status/<uid>` – Dienstende (auch das automatische), „Für Freunde sichtbar“
ausgeschaltet oder abgemeldet; für die App ist das dasselbe –, wartet der Push-Dienst ebenfalls
zwei Minuten. Steht der Status dann wieder da („Rückgängig“, „Gehört dazu“, kurz unsichtbar),
geht nichts hinaus. Sonst meldet er es denselben Freunden mit denselben Einstellungen wie den
Dienstbeginn – aber nur, wenn dieser Dienst vorher als „im Dienst“ gemeldet war
(`/pushState/<uid>`, höchstens 11 Stunden alt). Danach löscht er `/pushState/<uid>`: Taucht
derselbe Dienst wieder auf (wieder sichtbar), wird er erneut als „im Dienst“ gemeldet. Status,
die der Push-Dienst selbst als abgelaufen aufräumt, lösen nichts aus.

```
type  = "friendOffDuty"
to    = <uid des Empfängers>
uid   = <uid des Freundes>
name  = <sein Anzeigename>
since = <gemeldeter Dienstbeginn>
until = <Zeitpunkt, zu dem der Status verschwand>
```

Die Apps zeigen daraus „Anna ist nicht mehr im Dienst – Im Dienst von 06:00 bis 14:32 Uhr“ und
ersetzen damit die Meldung „Anna ist im Dienst“ (gleiches Kennzeichen je Freund). Android-Apps
vor 1.7.3 verwerfen unbekannte Nachrichten. **Web-Geräte** bekommen sie nur mit `v` ≥ 2 im
Geräte-Eintrag: Ältere Service Worker würden sie still verwerfen – und Safari entzieht einer
Seite, die Push-Nachrichten ohne Anzeige verschluckt, die Erlaubnis.

### Hinweise zum eigenen Dienst (nur Web-App)

Die Android-App löst ihre Hinweise selbst auf dem Handy aus (System-Wecker) – daran ändert
sich nichts. Ein Browser kann sich bei geschlossener Seite nicht selbst wecken. Für Nutzer der
Web-App prüft deshalb der Push-Dienst alle 15 Sekunden die laufenden Dienste unter `/shift`
und schickt an die **Web-Geräte** des Nutzers eine Daten-Nachricht:

```
type  = "shiftHalf" | "shiftLastHour" | "shiftSecondBreak" | "shiftEcClose" | "shiftAutoEnded"
to    = <uid des Nutzers>
start = <Dienstbeginn>
count = <verkaufte Batterien>   (nur bei shiftEcClose)
```

| Zeitpunkt | Nachricht | Was der Push-Dienst außerdem tut |
| --- | --- | --- |
| 240 Minuten (50 %) | `shiftHalf` | merkt es sich unter `/shiftPush/<uid>` |
| 420 Minuten (eine Stunde vor Schluss) | `shiftLastHour` | ebenso |
| 450 Minuten (7:30 Stunden), nur wenn `shift/<uid>/batterien` > 0 – sonst sobald die erste Batterie gezählt ist | `shiftEcClose` (Tagesabschluss am EC-Gerät) | ebenso; nur an Web-Geräte mit `v` ≥ 3 (ältere Service Worker verwerfen die Nachricht still, Safari entzieht dann die Erlaubnis) |
| 525 Minuten (8:45 Stunden, zweite Pause) | `shiftSecondBreak` | ebenso |
| 645 Minuten (10:45 Stunden) | `shiftAutoEnded` | trägt das Dienstende ein: `history/<uid>/<start>` mit `auto: true` (nur wenn der Nutzer die Schicht nicht schon selbst gesichert hat), löscht `shift/<uid>` und den Status für Freunde, der zu diesem Dienst gehört |

Eine verpasste Schwelle wird nur nachgereicht, solange die nächste noch nicht erreicht ist
(der Halbzeit-Hinweis bis 420 Minuten, „Nur noch 1 Stunde“ bis 480 Minuten, die zweite Pause
bis 570 Minuten); das automatische
Dienstende wird höchstens zwei Stunden verspätet noch gemeldet. Ist die Seite gerade offen,
zeigt sie den Hinweis selbst; beide tragen dasselbe Kennzeichen, es erscheint also nur eine
Benachrichtigung.

### Plattformen

Benachrichtigungen kommen auf Android und – über Web Push – in der Web-App an, auf dem iPhone
also in der Web-App auf dem Home-Bildschirm (ab iOS 16.4). Eine native iOS-App bräuchte mehr:
Reine Daten-Nachrichten stellt Apple im Hintergrund nicht zuverlässig zu; sie bräuchte sichtbare
Mitteilungen samt eigener Filterung auf dem Gerät (Notification Service Extension) und im
Push-Dienst einen Zusatz mit den APNs-Angaben.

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

Fällt der Dienst aus, funktioniert alles andere weiter (Freundesliste, Status, Sicherung) – es
kommen nur keine Benachrichtigungen, und ein vergessener Dienst in der Web-App wird erst beim
nächsten Öffnen der Seite beendet. Nach dem Wiederanlauf holt er noch laufende Dienste nach.

## 11. Regeln ändern und testen

```
cd backend
npm install
npm test               # Regel-Tests und Tests des Push-Dienstes gegen den lokalen Emulator (braucht Java)
npm run deploy:rules   # Regeln ins Firebase-Projekt einspielen (firebase login nötig)
```

Die Tests prüfen unter anderem: kein Lesen auf Sammelknoten, kein Lesen fremder Status ohne
beidseitige Freundschaft, keine einseitig angelegte Freundschaft, kein Raten oder Auslesen von
Codes, vollständiges Löschen eines Kontos, Sicherung und laufender Dienst nur für den Nutzer
selbst (auch nicht für bestätigte Freunde, auch nicht unangemeldet).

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
- **Sicherungen des Handys:** Die lokalen Merker der Funktion gelten nur für das jeweilige
  Gerät und sind von der Android-Sicherung ausgenommen; nach dem Zurückspielen holt sich die
  App die Einstellungen aus dem Konto.
- **Eigene Warteschlange statt des Offline-Speichers von Firebase.** Firebase bietet an,
  Schreibzugriffe auf dem Gerät zwischenzuspeichern („Offline-Persistenz“). Beide Clients
  erreichen dasselbe Verhalten mit einer eigenen, dauerhaften Warteschlange – bewusst:
  - Im Browser hat die Echtzeit-Datenbank keinen dauerhaften Zwischenspeicher; was beim
    Schließen der Seite noch wartet, ginge verloren.
  - Unter Android würde der Zwischenspeicher des SDK auch Namen und Status der Freunde auf dem
    Handy ablegen. Er ließe sich nach Abmelden oder Löschen des Kontos nicht gezielt leeren und
    würde mit der Android-Sicherung auf ein anderes Gerät wandern.
  - Das SDK verrät nicht, ob noch etwas wartet – der Hinweis „Wird synchronisiert, sobald
    Verbindung besteht“ ließe sich damit nicht zuverlässig zeigen.
  - Android: Jede Schicht trägt in der Datenbank der App einen Merker „im Konto gesichert“;
    übertragen wird per REST, und der WorkManager des Systems liefert nach, sobald wieder Netz
    da ist – auch wenn die App inzwischen beendet wurde. Web-App: siehe
    [WEB-APP.md](WEB-APP.md), Abschnitt 4.
- **Sicherung erst, wenn der Nutzer davon weiß.** Die Anmeldeseite kündigt die Sicherung an.
  Wer in der Android-App angemeldet ist, ohne sich dort seit Version 1.5 angemeldet zu haben
  (schon vorher angemeldet, oder Umzug auf ein neues Handy), bestätigt einmal einen Hinweis;
  bis dahin überträgt die App keine Schichten.
- **Die Historie gehört zum Gerät, die Sicherung zum Konto.** Meldet sich auf einem Handy ein
  anderes Konto an, werden die dort vorhandenen Schichten auch in dieses Konto gesichert.
- **Web-App und Android-App führen den laufenden Dienst getrennt.** Gemeinsam sind Freunde,
  Einstellungen und die Sicherung der abgeschlossenen Schichten.

## 13. Was ein weiterer Client (z. B. eine native iOS-App) tun muss

1. Den vorhandenen Eintrag „iOS-App“ im Firebase-Projekt verwenden und dessen
   Client-Konfiguration nehmen. Der Eintrag besteht schon, weil an ihm der Anmelde-Zugang aus
   Abschnitt 3 hängt – er darf deshalb nicht gelöscht werden, auch solange es keine iOS-App gibt.
2. Anmeldung wie in Abschnitt 3 (nur `openid`, Token vor der Weitergabe prüfen).
3. Lesen und Schreiben genau nach den Abschnitten 6 und 7 – per SDK oder REST. Zeiten von
   Dienst-Ereignissen immer von der Uhr des Geräts nehmen.
4. Für Benachrichtigungen: bei FCM registrieren, Geräte-Eintrag mit passender `platform`
   schreiben und die Daten-Nachrichten aus Abschnitt 9 auswerten.

An der Datenbank und den Regeln muss dafür nichts geändert werden; für iOS-Benachrichtigungen
braucht der Push-Dienst den in Abschnitt 9 genannten Zusatz.
