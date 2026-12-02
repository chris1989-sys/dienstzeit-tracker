package io.github.chris1989sys.dienstzeittracker.friends

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Bausteine der Google-Anmeldung über den Browser: der übliche Ablauf für installierte Apps
 * ("OAuth 2.0 mit PKCE", RFC 8252 und RFC 7636). Ohne Android und ohne Netz, damit alles
 * testbar ist – den Ablauf selbst steuert [GoogleLogin].
 */
object GoogleOAuth {

    /** Der einzige Umfang, der abgefragt wird: nur die Kennnummer des Kontos. */
    const val SCOPE = "openid"

    private const val REDIRECT_PATH = "/oauth2redirect"

    /** Was sich die App merkt, bis der Browser zurückkommt. */
    data class Request(
        /** Erkennungszeichen: Nur ein Rücksprung mit genau diesem Wert gehört zu dieser Anmeldung. */
        val state: String,
        /** Wird von Google ins ID-Token geschrieben – so passt das Token nur zu dieser Anmeldung. */
        val nonce: String,
        /** Geheimnis, ohne das der Code aus dem Rücksprung wertlos ist (PKCE). */
        val verifier: String,
    )

    fun newRequest(random: SecureRandom = SecureRandom()): Request =
        Request(state = randomToken(random, 16), nonce = randomToken(random, 16), verifier = randomToken(random, 32))

    private fun randomToken(random: SecureRandom, bytes: Int): String =
        base64Url(ByteArray(bytes).also { random.nextBytes(it) })

    private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** Prüfwert zum Geheimnis: Google bekommt beim Start nur diesen, das Geheimnis selbst erst beim Einlösen. */
    fun codeChallenge(verifier: String): String =
        base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    /** Adresse, zu der Google am Ende zurückspringt; [scheme] gehört zu dieser App. */
    fun redirectUri(scheme: String): String = "$scheme:$REDIRECT_PATH"

    /** Adresse der Google-Anmeldeseite für diese Anmeldung. */
    fun authorizationUrl(endpoint: String, clientId: String, redirectUri: String, request: Request): String =
        endpoint + "?" + form(
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to SCOPE,
            "state" to request.state,
            "nonce" to request.nonce,
            "code_challenge" to codeChallenge(request.verifier),
            "code_challenge_method" to "S256",
            // Immer die Kontoauswahl zeigen: nie stillschweigend irgendein Konto nehmen.
            "prompt" to "select_account",
        )

    sealed interface Redirect {
        /** Anmeldung bei Google abgeschlossen; [code] wird gleich gegen das ID-Token eingelöst. */
        data class Code(val code: String) : Redirect

        /** Google meldet einen Fehler; "access_denied" heißt: im Browser abgebrochen. */
        data class Denied(val error: String) : Redirect

        /** Gehört nicht zur laufenden Anmeldung (fremder oder veralteter Aufruf) – ignorieren. */
        data object Foreign : Redirect
    }

    /** Wertet den Rücksprung aus. [rawQuery] ist der Teil der Adresse hinter dem Fragezeichen. */
    fun parseRedirect(rawQuery: String?, expectedState: String): Redirect {
        val params = parseQuery(rawQuery)
        val state = params["state"] ?: return Redirect.Foreign
        if (!MessageDigest.isEqual(state.toByteArray(), expectedState.toByteArray())) return Redirect.Foreign
        params["error"]?.takeIf { it.isNotEmpty() }?.let { return Redirect.Denied(it.take(60)) }
        val code = params["code"]
        return if (code.isNullOrEmpty()) Redirect.Denied("kein Code") else Redirect.Code(code)
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val result = HashMap<String, String>()
        for (part in rawQuery.split('&')) {
            val index = part.indexOf('=')
            if (index <= 0) continue
            result.putIfAbsent(percentDecode(part.substring(0, index)), percentDecode(part.substring(index + 1)))
        }
        return result
    }

    /** Löst nur %XX auf. Ein Pluszeichen bleibt ein Pluszeichen (anders als bei Formulardaten). */
    private fun percentDecode(text: String): String {
        if ('%' !in text) return text
        val out = ByteArrayOutputStream(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val high = if (c == '%' && i + 2 < text.length) Character.digit(text[i + 1], 16) else -1
            val low = if (high >= 0) Character.digit(text[i + 2], 16) else -1
            if (high >= 0 && low >= 0) {
                out.write(high * 16 + low)
                i += 3
            } else {
                out.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** Formulardaten, mit denen der Code aus dem Rücksprung eingelöst wird. */
    fun tokenRequestBody(clientId: String, redirectUri: String, code: String, verifier: String): String = form(
        "grant_type" to "authorization_code",
        "code" to code,
        "client_id" to clientId,
        "redirect_uri" to redirectUri,
        "code_verifier" to verifier,
    )

    /** Formulardaten für ein frisches ID-Token (nur gebraucht, wenn das erste mehr als die Kennnummer enthielt). */
    fun refreshRequestBody(clientId: String, refreshToken: String): String = form(
        "grant_type" to "refresh_token",
        "refresh_token" to refreshToken,
        "client_id" to clientId,
        "scope" to SCOPE,
    )

    fun revokeRequestBody(token: String): String = form("token" to token)

    private fun form(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (key, value) -> key + "=" + URLEncoder.encode(value, "UTF-8") }

    /** Antwort des Token-Endpunkts. Bei einem Fehler ist nur [error] gesetzt. */
    data class TokenResponse(
        val idToken: String?,
        val accessToken: String?,
        val refreshToken: String?,
        val error: String?,
    )

    fun parseTokenResponse(body: String): TokenResponse = try {
        val json = JSONObject(body)
        TokenResponse(
            idToken = json.optString("id_token").ifEmpty { null },
            accessToken = json.optString("access_token").ifEmpty { null },
            refreshToken = json.optString("refresh_token").ifEmpty { null },
            error = json.optString("error").ifEmpty { null }?.take(60),
        )
    } catch (e: JSONException) {
        TokenResponse(null, null, null, "Antwort unlesbar")
    }

    sealed interface TokenCheck {
        /** Das Token gehört zu dieser Anmeldung und enthält nur die Kennnummer [subject]. */
        data class Ok(val subject: String) : TokenCheck

        /** Gehört zu dieser Anmeldung, enthält aber Angaben zur Person ([personal]) – nicht weitergeben. */
        data class Personal(val subject: String, val personal: List<String>) : TokenCheck

        /** Unbrauchbar: unlesbar, für eine andere App ausgestellt oder nicht aus dieser Anmeldung. */
        data class Bad(val reason: String) : TokenCheck
    }

    /**
     * Prüft ein Google-ID-Token, BEVOR es an Firebase geht (Firebase speichert, was darin steht):
     * ausgestellt für diese App, passend zu dieser Anmeldung ([nonce]; null = nicht prüfen) und
     * ohne jede Angabe zur Person.
     */
    fun checkIdToken(idToken: String, clientId: String, nonce: String?): TokenCheck {
        val personal = FriendsMath.personalClaims(idToken) ?: return TokenCheck.Bad("Token unlesbar")
        val claims = claims(idToken) ?: return TokenCheck.Bad("Token unlesbar")
        if (claims.optString("aud") != clientId) return TokenCheck.Bad("Token für andere App")
        if (nonce != null && claims.optString("nonce") != nonce) return TokenCheck.Bad("Token passt nicht zur Anmeldung")
        val subject = claims.optString("sub")
        if (subject.isEmpty()) return TokenCheck.Bad("Token ohne Kennnummer")
        return if (personal.isEmpty()) TokenCheck.Ok(subject) else TokenCheck.Personal(subject, personal)
    }

    /** Inhalt eines ID-Tokens; null, wenn es sich nicht lesen lässt. */
    fun claims(idToken: String): JSONObject? {
        val parts = idToken.split('.')
        if (parts.size != 3) return null
        return try {
            JSONObject(String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: JSONException) {
            null
        }
    }
}
