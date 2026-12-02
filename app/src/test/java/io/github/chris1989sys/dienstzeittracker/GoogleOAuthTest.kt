package io.github.chris1989sys.dienstzeittracker

import io.github.chris1989sys.dienstzeittracker.friends.GoogleOAuth
import io.github.chris1989sys.dienstzeittracker.friends.GoogleOAuth.Redirect
import io.github.chris1989sys.dienstzeittracker.friends.GoogleOAuth.TokenCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GoogleOAuthTest {

    private val clientId = "123-abc.apps.googleusercontent.com"
    private val redirectUri = GoogleOAuth.redirectUri("com.googleusercontent.apps.123-abc")

    private fun token(payload: String): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return enc.encodeToString("""{"alg":"RS256","typ":"JWT"}""".toByteArray()) + "." +
            enc.encodeToString(payload.toByteArray()) + ".c2lnbmF0dXI"
    }

    // ------------------------------------------------------------------ Anfrage

    @Test
    fun pruefwertEntsprichtDemStandard() {
        // Beispiel aus RFC 7636, Anhang B
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            GoogleOAuth.codeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun jedeAnmeldungBekommtEigeneZufallswerte() {
        val a = GoogleOAuth.newRequest()
        val b = GoogleOAuth.newRequest()
        assertNotEquals(a.state, b.state)
        assertNotEquals(a.nonce, b.nonce)
        assertNotEquals(a.verifier, b.verifier)
        // Das Geheimnis muss mindestens 43 Zeichen lang sein und darf nur diese Zeichen enthalten.
        assertTrue(Regex("^[A-Za-z0-9_-]{43,128}$").matches(a.verifier))
        assertTrue(Regex("^[A-Za-z0-9_-]{16,}$").matches(a.state))
        assertTrue(Regex("^[A-Za-z0-9_-]{16,}$").matches(a.nonce))
    }

    @Test
    fun anmeldeAdresseFragtNurOpenidAn() {
        val request = GoogleOAuth.Request(state = "st-1", nonce = "no_2", verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        val url = GoogleOAuth.authorizationUrl("https://accounts.example/auth", clientId, redirectUri, request)
        assertTrue(url.startsWith("https://accounts.example/auth?"))
        val params = url.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals("openid", params["scope"])
        assertEquals("code", params["response_type"])
        assertEquals(clientId, params["client_id"])
        assertEquals("com.googleusercontent.apps.123-abc%3A%2Foauth2redirect", params["redirect_uri"])
        assertEquals("st-1", params["state"])
        assertEquals("no_2", params["nonce"])
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", params["code_challenge"])
        assertEquals("S256", params["code_challenge_method"])
        assertEquals("select_account", params["prompt"])
        // Das Geheimnis selbst darf nie in der Adresse stehen.
        assertFalse(url.contains(request.verifier))
        assertFalse(url.contains("email"))
        assertFalse(url.contains("profile"))
    }

    // ------------------------------------------------------------------ Rücksprung

    @Test
    fun ruecksprungMitCodeWirdAngenommen() {
        assertEquals(Redirect.Code("abc"), GoogleOAuth.parseRedirect("state=s1&code=abc&scope=openid", "s1"))
        // Googles Codes enthalten Schrägstriche, mal maskiert, mal nicht.
        assertEquals(Redirect.Code("4/0Ab_x-y"), GoogleOAuth.parseRedirect("code=4%2F0Ab_x-y&state=s1", "s1"))
        assertEquals(Redirect.Code("4/0Ab_x-y"), GoogleOAuth.parseRedirect("code=4/0Ab_x-y&state=s1", "s1"))
        // Ein Pluszeichen bleibt ein Pluszeichen.
        assertEquals(Redirect.Code("a+b"), GoogleOAuth.parseRedirect("code=a+b&state=s1", "s1"))
        assertEquals(Redirect.Code("a b%"), GoogleOAuth.parseRedirect("code=a%20b%&state=s1", "s1"))
    }

    @Test
    fun fremderRuecksprungWirdIgnoriert() {
        assertEquals(Redirect.Foreign, GoogleOAuth.parseRedirect("state=anders&code=abc", "s1"))
        assertEquals(Redirect.Foreign, GoogleOAuth.parseRedirect("code=abc", "s1"))
        assertEquals(Redirect.Foreign, GoogleOAuth.parseRedirect("", "s1"))
        assertEquals(Redirect.Foreign, GoogleOAuth.parseRedirect(null, "s1"))
        // Auch eine Fehlermeldung zählt nur mit dem richtigen Erkennungszeichen.
        assertEquals(Redirect.Foreign, GoogleOAuth.parseRedirect("error=access_denied&state=s2", "s1"))
    }

    @Test
    fun abbruchUndFehlerWerdenGemeldet() {
        assertEquals(Redirect.Denied("access_denied"), GoogleOAuth.parseRedirect("error=access_denied&state=s1", "s1"))
        assertEquals(Redirect.Denied("kein Code"), GoogleOAuth.parseRedirect("state=s1", "s1"))
        assertEquals(Redirect.Denied("kein Code"), GoogleOAuth.parseRedirect("state=s1&code=", "s1"))
    }

    // ------------------------------------------------------------------ Token-Endpunkt

    @Test
    fun einloesenSchicktCodeUndGeheimnis() {
        val body = GoogleOAuth.tokenRequestBody(clientId, redirectUri, "4/0Ab", "geheim-1")
        val params = body.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals("authorization_code", params["grant_type"])
        assertEquals("4%2F0Ab", params["code"])
        assertEquals("geheim-1", params["code_verifier"])
        assertEquals(clientId, params["client_id"])
        assertEquals("com.googleusercontent.apps.123-abc%3A%2Foauth2redirect", params["redirect_uri"])
        // Diesen Zugang gibt es nur ohne Geheimnis des Clients.
        assertFalse(body.contains("client_secret"))

        val refresh = GoogleOAuth.refreshRequestBody(clientId, "1//r")
        assertTrue(refresh.contains("grant_type=refresh_token"))
        assertTrue(refresh.contains("scope=openid"))
        assertEquals("token=1%2F%2Fr", GoogleOAuth.revokeRequestBody("1//r"))
    }

    @Test
    fun antwortDesTokenEndpunktsWirdGelesen() {
        val ok = GoogleOAuth.parseTokenResponse("""{"access_token":"a","expires_in":3599,"refresh_token":"r","scope":"openid","token_type":"Bearer","id_token":"x.y.z"}""")
        assertEquals("x.y.z", ok.idToken)
        assertEquals("a", ok.accessToken)
        assertEquals("r", ok.refreshToken)
        assertNull(ok.error)

        val failed = GoogleOAuth.parseTokenResponse("""{"error":"invalid_grant","error_description":"Bad Request"}""")
        assertNull(failed.idToken)
        assertEquals("invalid_grant", failed.error)

        val garbage = GoogleOAuth.parseTokenResponse("<html>502</html>")
        assertNull(garbage.idToken)
        assertEquals("Antwort unlesbar", garbage.error)
    }

    // ------------------------------------------------------------------ Token prüfen

    @Test
    fun tokenNurMitKennnummerWirdAngenommen() {
        val idToken = token("""{"iss":"https://accounts.google.com","azp":"$clientId","aud":"$clientId","sub":"1234567890","at_hash":"h","nonce":"n1","iat":1,"exp":2}""")
        assertEquals(TokenCheck.Ok("1234567890"), GoogleOAuth.checkIdToken(idToken, clientId, "n1"))
        // Ohne Vergleichswert (zweites Token aus dem Sicherheitsnetz) entfällt nur diese eine Prüfung.
        assertEquals(TokenCheck.Ok("1234567890"), GoogleOAuth.checkIdToken(idToken, clientId, null))
    }

    @Test
    fun tokenMitAngabenZurPersonWirdNichtAngenommen() {
        val idToken = token("""{"aud":"$clientId","sub":"77","nonce":"n1","picture":"https://example.org/p.jpg"}""")
        assertEquals(TokenCheck.Personal("77", listOf("picture")), GoogleOAuth.checkIdToken(idToken, clientId, "n1"))

        val more = token("""{"aud":"$clientId","sub":"77","nonce":"n1","email":"a@example.org","hd":"example.org","locale":"de"}""")
        assertEquals(TokenCheck.Personal("77", listOf("email", "locale", "hd")), GoogleOAuth.checkIdToken(more, clientId, "n1"))
    }

    @Test
    fun fremdesOderUnpassendesTokenWirdAbgelehnt() {
        val other = token("""{"aud":"999-fremd.apps.googleusercontent.com","sub":"77","nonce":"n1"}""")
        assertTrue(GoogleOAuth.checkIdToken(other, clientId, "n1") is TokenCheck.Bad)

        val wrongNonce = token("""{"aud":"$clientId","sub":"77","nonce":"n2"}""")
        assertTrue(GoogleOAuth.checkIdToken(wrongNonce, clientId, "n1") is TokenCheck.Bad)

        val noNonce = token("""{"aud":"$clientId","sub":"77"}""")
        assertTrue(GoogleOAuth.checkIdToken(noNonce, clientId, "n1") is TokenCheck.Bad)

        val noSubject = token("""{"aud":"$clientId","nonce":"n1"}""")
        assertTrue(GoogleOAuth.checkIdToken(noSubject, clientId, "n1") is TokenCheck.Bad)

        assertTrue(GoogleOAuth.checkIdToken("kein.token", clientId, "n1") is TokenCheck.Bad)
        assertTrue(GoogleOAuth.checkIdToken(token("kein json"), clientId, "n1") is TokenCheck.Bad)
    }
}
