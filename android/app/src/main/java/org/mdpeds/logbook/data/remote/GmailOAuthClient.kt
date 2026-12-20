package org.mdpeds.logbook.data.remote

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.mdpeds.logbook.BuildConfig
import org.mdpeds.logbook.data.local.SmtpConfigStore
import org.mdpeds.logbook.domain.logic.AppJson
import org.mdpeds.logbook.domain.logic.SmtpMailer
import org.mdpeds.logbook.domain.model.SmtpConfig
import org.mdpeds.logbook.domain.model.WelcomeEmailResult
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handles 1-tap Gmail OAuth 2.0 + PKCE permission flow and background sending via the Gmail REST API
 * when `GOOGLE_CLIENT_ID` is configured in `local.properties`.
 */
@Singleton
class GmailOAuthClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val smtpStore: SmtpConfigStore,
    http: OkHttpClient,
) {
    private val client = http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    val isAvailable: Boolean
        get() = BuildConfig.GOOGLE_CLIENT_ID.isNotBlank()

    private fun redirectUri(): String = "${context.packageName}:/gmail-callback"

    fun createAuthorizationUri(): Uri {
        val clientId = BuildConfig.GOOGLE_CLIENT_ID
        require(clientId.isNotBlank()) { "Google OAuth Client ID is not configured" }
        val rng = SecureRandom()
        val urlEncoder = Base64.getUrlEncoder().withoutPadding()
        val verifierBytes = ByteArray(32).also { rng.nextBytes(it) }
        val stateBytes = ByteArray(16).also { rng.nextBytes(it) }
        val verifier = urlEncoder.encodeToString(verifierBytes)
        val state = urlEncoder.encodeToString(stateBytes)
        val challenge = urlEncoder.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII)),
        )
        smtpStore.writePendingPkce(state, verifier)

        return Uri.parse("https://accounts.google.com/o/oauth2/v2/auth").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", redirectUri())
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", "https://www.googleapis.com/auth/gmail.send https://www.googleapis.com/auth/userinfo.email")
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .build()
    }

    suspend fun completeCallback(callbackUri: String): SmtpConfig = withContext(Dispatchers.IO) {
        val clientId = BuildConfig.GOOGLE_CLIENT_ID
        require(clientId.isNotBlank()) { "Google OAuth Client ID is not configured" }
        val uri = Uri.parse(callbackUri)
        uri.getQueryParameter("error")?.let { err ->
            error("Google sign-in denied: $err")
        }
        val code = uri.getQueryParameter("code") ?: error("Missing authorization code from Google")
        val state = uri.getQueryParameter("state") ?: error("Missing state from Google")
        val pending = smtpStore.consumePendingPkce() ?: error("Gmail authorization expired. Please try again.")
        if (pending.first != state) error("Security state mismatch. Please try again.")

        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("code", code)
            .add("code_verifier", pending.second)
            .add("grant_type", "authorization_code")
            .add("redirect_uri", redirectUri())
            .build()

        val tokenObj = executeJson(
            Request.Builder().url("https://oauth2.googleapis.com/token").post(form).build(),
            "Token exchange",
        )
        val accessToken = tokenObj["access_token"]?.jsonPrimitive?.contentOrNull
            ?: error("Missing access token from Google")
        val refreshToken = tokenObj["refresh_token"]?.jsonPrimitive?.contentOrNull
            ?: smtpStore.get().oauthRefreshToken.takeIf { it.isNotBlank() }
            ?: error("Google did not return offline permission token. Please try again.")

        val userObj = executeJson(
            Request.Builder()
                .url("https://www.googleapis.com/oauth2/v2/userinfo")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build(),
            "Loading Google account",
        )
        val email = userObj["email"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: error("Could not read Gmail address")

        val saved = SmtpConfig(
            host = "smtp.gmail.com",
            port = 465,
            username = email,
            fromEmail = email,
            security = "OAUTH",
            oauthRefreshToken = refreshToken,
        )
        smtpStore.save(saved)
        saved
    }

    suspend fun send(config: SmtpConfig, email: WelcomeEmailResult) = withContext(Dispatchers.IO) {
        val clientId = BuildConfig.GOOGLE_CLIENT_ID
        require(clientId.isNotBlank() && config.isGmailOAuth) { "Gmail permission is not connected" }
        val refreshForm = FormBody.Builder()
            .add("client_id", clientId)
            .add("refresh_token", config.oauthRefreshToken)
            .add("grant_type", "refresh_token")
            .build()
        val tokenObj = executeJson(
            Request.Builder().url("https://oauth2.googleapis.com/token").post(refreshForm).build(),
            "Refreshing Gmail permission",
        )
        val accessToken = tokenObj["access_token"]?.jsonPrimitive?.contentOrNull
            ?: error("Could not refresh Gmail access token")

        val rawMime = SmtpMailer.buildRfc5322Message(config.effectiveFrom, email.to, email.subject, email.body)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(rawMime.toByteArray(StandardCharsets.UTF_8))
        val body = buildJsonObject { put("raw", encoded) }.toString().toRequestBody(JSON)
        executeJson(
            Request.Builder()
                .url("https://gmail.googleapis.com/gmail/v1/users/me/messages/send")
                .header("Authorization", "Bearer $accessToken")
                .post(body)
                .build(),
            "Sending Gmail message",
        )
    }

    private fun executeJson(request: Request, stage: String) = client.newCall(request).execute().use { res ->
        val raw = res.body?.string().orEmpty()
        if (!res.isSuccessful) {
            val parsed = runCatching { AppJson.parseToJsonElement(raw).jsonObject }.getOrNull()
            val detail = parsed?.get("error_description")?.jsonPrimitive?.contentOrNull
                ?: parsed?.get("error")?.jsonPrimitive?.contentOrNull
                ?: raw.take(160)
            error("$stage failed (${res.code}): $detail")
        }
        AppJson.parseToJsonElement(raw).jsonObject
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
