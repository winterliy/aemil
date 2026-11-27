package dev.aemil.launcher

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant

internal data class MicrosoftAuthEndpoints(
    val tenant: String = "https://login.microsoftonline.com/consumers/oauth2/v2.0",
    val xboxUser: String = "https://user.auth.xboxlive.com/user/authenticate",
    val xboxAuthorize: String = "https://xsts.auth.xboxlive.com/xsts/authorize",
    val minecraftLogin: String = "https://api.minecraftservices.com/authentication/login_with_xbox",
    val minecraftProfile: String = "https://api.minecraftservices.com/minecraft/profile",
)

/** A single in-memory sign-in attempt. Tokens are deliberately not persisted or logged. */
internal class MicrosoftAuthentication(private val clientId: String, private val endpoints: MicrosoftAuthEndpoints = MicrosoftAuthEndpoints()) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build()

    class DeviceCode internal constructor(
        val userCode: String,
        val verificationUri: URI,
        internal val deviceCode: String,
        internal val intervalSeconds: Long,
        internal val expiresAt: Instant,
    )

    class MinecraftSession internal constructor(
        val playerName: String,
        val playerId: String,
        internal val accessToken: String,
        internal val expiresAt: Instant,
    )

    fun requestDeviceCode(): DeviceCode {
        require(clientId.isNotBlank()) { "A Microsoft application client ID must be configured" }
        val response = postForm("${endpoints.tenant}/devicecode", mapOf(
            "client_id" to clientId,
            "scope" to "XboxLive.SignIn XboxLive.offline_access",
        ))
        check(response.statusCode() in 200..299) { "Microsoft device authorization failed (${response.statusCode()})" }
        val data = parse(response)
        return DeviceCode(
            data.get("user_code").asString,
            URI.create(data.get("verification_uri").asString),
            data.get("device_code").asString,
            data.get("interval")?.asLong?.coerceAtLeast(1) ?: 5,
            Instant.now().plusSeconds(data.get("expires_in").asLong),
        )
    }

    fun completeSignIn(code: DeviceCode): MinecraftSession {
        var interval = code.intervalSeconds
        while (Instant.now().isBefore(code.expiresAt)) {
            Thread.sleep(interval * 1000)
            val response = postForm("${endpoints.tenant}/token", mapOf(
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                "client_id" to clientId,
                "device_code" to code.deviceCode,
            ))
            val token = parse(response)
            if (response.statusCode() in 200..299) return authenticateMinecraft(token.get("access_token").asString)
            when (token.get("error")?.asString) {
                "authorization_pending" -> Unit
                "slow_down" -> interval += 5
                "authorization_declined" -> error("Microsoft sign-in was declined")
                "expired_token" -> error("Microsoft device code expired")
                else -> error("Microsoft sign-in failed (${response.statusCode()})")
            }
        }
        error("Microsoft device code expired")
    }

    private fun authenticateMinecraft(microsoftToken: String): MinecraftSession {
        val xboxProperties = JsonObject().apply {
            addProperty("AuthMethod", "RPS")
            addProperty("SiteName", "user.auth.xboxlive.com")
            addProperty("RpsTicket", "d=$microsoftToken")
        }
        val xbox = postJson(endpoints.xboxUser, JsonObject().apply {
            add("Properties", xboxProperties)
            addProperty("RelyingParty", "http://auth.xboxlive.com")
            addProperty("TokenType", "JWT")
        }, "Xbox authentication")
        val xsts = postJson(endpoints.xboxAuthorize, JsonObject().apply {
            add("Properties", JsonObject().apply {
                addProperty("SandboxId", "RETAIL")
                add("UserTokens", com.google.gson.JsonArray().apply { add(xbox.get("Token").asString) })
            })
            addProperty("RelyingParty", "rp://api.minecraftservices.com/")
            addProperty("TokenType", "JWT")
        }, "Xbox authorization")
        val userHash = xsts.getAsJsonObject("DisplayClaims").getAsJsonArray("xui")[0].asJsonObject.get("uhs").asString
        val minecraft = postJson(endpoints.minecraftLogin, JsonObject().apply {
            addProperty("identityToken", "XBL3.0 x=$userHash;${xsts.get("Token").asString}")
        }, "Minecraft authentication")
        val accessToken = minecraft.get("access_token").asString
        val request = HttpRequest.newBuilder(URI.create(endpoints.minecraftProfile))
            .timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer $accessToken").GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in 200..299) { "Minecraft profile lookup failed (${response.statusCode()}); check Java Edition ownership and application access" }
        val profile = parse(response)
        return MinecraftSession(profile.get("name").asString, profile.get("id").asString, accessToken,
            Instant.now().plusSeconds(minecraft.get("expires_in")?.asLong ?: 3600))
    }

    private fun postForm(url: String, parameters: Map<String, String>): HttpResponse<String> {
        val body = parameters.entries.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, StandardCharsets.UTF_8)}=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
        }
        return http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString())
    }

    private fun postJson(url: String, payload: JsonObject, stage: String): JsonObject {
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json").header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in 200..299) { "$stage failed (${response.statusCode()})" }
        return parse(response)
    }

    private fun parse(response: HttpResponse<String>): JsonObject = JsonParser.parseString(response.body()).asJsonObject
}
