package dev.aemil.launcher

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MicrosoftAuthenticationTest {
    @Test
    fun deviceCodeCompletesXboxAndMinecraftProfileFlow() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = Collections.synchronizedMap(mutableMapOf<String, String>())
        val polls = AtomicInteger()
        server.createContext("/oauth/devicecode") { exchange ->
            requests["device"] = exchange.requestBody.bufferedReader().readText()
            respond(exchange, 200, """{"user_code":"ABCD-EFGH","verification_uri":"https://example.com/device","device_code":"fake-device-code","interval":1,"expires_in":60}""")
        }
        server.createContext("/oauth/token") { exchange ->
            requests["token"] = exchange.requestBody.bufferedReader().readText()
            if (polls.incrementAndGet() == 1) respond(exchange, 400, """{"error":"authorization_pending"}""")
            else respond(exchange, 200, """{"access_token":"fake-microsoft-token"}""")
        }
        server.createContext("/xbox") { exchange ->
            requests["xbox"] = exchange.requestBody.bufferedReader().readText()
            respond(exchange, 200, """{"Token":"fake-xbox-token"}""")
        }
        server.createContext("/xsts") { exchange ->
            requests["xsts"] = exchange.requestBody.bufferedReader().readText()
            respond(exchange, 200, """{"Token":"fake-xsts-token","DisplayClaims":{"xui":[{"uhs":"fake-user-hash"}]}}""")
        }
        server.createContext("/minecraft") { exchange ->
            requests["minecraft"] = exchange.requestBody.bufferedReader().readText()
            respond(exchange, 200, """{"access_token":"fake-minecraft-token","expires_in":3600}""")
        }
        server.createContext("/profile") { exchange ->
            requests["authorization"] = exchange.requestHeaders.getFirst("Authorization")
            respond(exchange, 200, """{"name":"Player","id":"1234567890abcdef1234567890abcdef"}""")
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val auth = MicrosoftAuthentication("fake-client-id", MicrosoftAuthEndpoints("$base/oauth", "$base/xbox", "$base/xsts", "$base/minecraft", "$base/profile"))
            val device = auth.requestDeviceCode()
            assertEquals("ABCD-EFGH", device.userCode)
            val session = auth.completeSignIn(device)
            assertEquals("Player", session.playerName)
            assertEquals("1234567890abcdef1234567890abcdef", session.playerId)
            assertEquals(2, polls.get())
            assertTrue(requests.getValue("device").contains("client_id=fake-client-id"))
            assertTrue(requests.getValue("token").contains("device_code=fake-device-code"))
            assertEquals("d=fake-microsoft-token", JsonParser.parseString(requests.getValue("xbox")).asJsonObject.getAsJsonObject("Properties").get("RpsTicket").asString)
            assertEquals("fake-xbox-token", JsonParser.parseString(requests.getValue("xsts")).asJsonObject.getAsJsonObject("Properties").getAsJsonArray("UserTokens")[0].asString)
            assertEquals("XBL3.0 x=fake-user-hash;fake-xsts-token", JsonParser.parseString(requests.getValue("minecraft")).asJsonObject.get("identityToken").asString)
            assertEquals("Bearer fake-minecraft-token", requests["authorization"])
            assertFalse(session.toString().contains("fake-minecraft-token"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun emptyClientIdFailsBeforeNetworkAccess() {
        assertFailsWith<IllegalArgumentException> { MicrosoftAuthentication("").requestDeviceCode() }
    }

    @Test
    fun declinedDeviceCodeStopsWithoutExposingResponseBody() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val polls = AtomicInteger()
        server.createContext("/oauth/devicecode") { exchange ->
            respond(exchange, 200, """{"user_code":"ABCD-EFGH","verification_uri":"https://example.com/device","device_code":"fake-device-code","interval":1,"expires_in":60}""")
        }
        server.createContext("/oauth/token") { exchange ->
            polls.incrementAndGet()
            respond(exchange, 400, """{"error":"authorization_declined","error_description":"fake-sensitive-value"}""")
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val auth = MicrosoftAuthentication("fake-client-id", MicrosoftAuthEndpoints(tenant = "$base/oauth"))
            val error = assertFailsWith<IllegalStateException> { auth.completeSignIn(auth.requestDeviceCode()) }
            assertEquals(1, polls.get())
            assertFalse(error.message.orEmpty().contains("fake-sensitive-value"))
        } finally {
            server.stop(0)
        }
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
