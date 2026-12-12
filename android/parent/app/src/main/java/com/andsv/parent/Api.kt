package com.andsv.parent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class DeviceSummary(
    val id: String,
    val name: String?,
    val pairedAt: String?,
    val consentAcceptedAt: String?,
    val lastSeenAt: String?,
)

data class LocationEvent(
    val lat: Double,
    val lon: Double,
    val accuracyM: Double?,
    val capturedAt: String,
)

data class MessageItem(
    val id: String,
    val app: String,
    val conversation: String?,
    val sender: String?,
    val text: String,
    val source: String?,
    val direction: String?,
    val capturedAt: String,
    val receivedAt: String?,
)

data class CallItem(
    val number: String?,
    val direction: String,
    val durationSec: Long,
    val capturedAt: String,
)

/** One page of events, newest first, with the cursor for the next (older) page. */
data class EventPage(
    val events: List<MessageItem>,
    val nextBefore: String?,
    val nextBeforeId: String?,
)

/** A server from the owner-signed list, plus the two built-in defaults. */
data class ServerInfo(
    val id: String,
    val name: String,
    val url: String,
)

class Api(private val baseUrl: String, private val token: String? = null) {

    suspend fun authenticate(email: String, password: String, signup: Boolean): AuthResult =
        withContext(Dispatchers.IO) {
            val path = if (signup) "/v1/accounts" else "/v1/sessions"
            val body = JSONObject().put("email", email).put("password", password)
            val (code, text) = request("POST", path, body.toString())
            if (code in 200..299) {
                AuthResult.Success(JSONObject(text).getString("token"))
            } else {
                AuthResult.Failure(errorCode(code, text))
            }
        }

    suspend fun listDevices(): List<DeviceSummary> = withContext(Dispatchers.IO) {
        val (code, text) = request("GET", "/v1/devices", null)
        if (code !in 200..299) return@withContext emptyList()
        val arr = JSONObject(text).getJSONArray("devices")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            DeviceSummary(
                o.getString("id"),
                o.optStringOrNull("name"),
                o.optStringOrNull("pairedAt"),
                o.optStringOrNull("consentAcceptedAt"),
                o.optStringOrNull("lastSeenAt"),
            )
        }
    }

    /**
     * The owner-signed server list. Falls back to the two known servers when the list
     * cannot be read, so the parent can always pick Cloudflare (main) or AWS (mirror).
     */
    suspend fun serverList(): List<ServerInfo> = withContext(Dispatchers.IO) {
        val (code, text) = request("GET", "/v1/server-list", null)
        if (code in 200..299) {
            try {
                val servers = JSONObject(text).optJSONArray("servers") ?: JSONArray()
                val parsed = (0 until servers.length()).mapNotNull { i ->
                    val o = servers.getJSONObject(i)
                    val id = o.optString("id", "")
                    val url = o.optString("url", "")
                    if (id.isEmpty() || url.isEmpty()) null
                    else ServerInfo(id, o.optString("name", id), url)
                }
                if (parsed.isNotEmpty()) return@withContext parsed
            } catch (e: Exception) {
                // Fall through to the built-in defaults.
            }
        }
        defaultServers()
    }

    /**
     * One page of message events, newest first, using the server's keyset paging on
     * (captured_at, id): the next page is everything strictly older than the cursor, so
     * "load older" walks the whole history without ever skipping or repeating a row.
     * Pass [source] = "chat" for on-screen chats or "notification" for alerts.
     */
    suspend fun eventsPage(
        deviceId: String,
        source: String? = null,
        limit: Int = 500,
        before: String? = null,
        beforeId: String? = null,
    ): EventPage = withContext(Dispatchers.IO) {
        val params = StringBuilder("kind=message&limit=$limit")
        if (source != null) params.append("&source=").append(URLEncoder.encode(source, "UTF-8"))
        if (before != null) params.append("&before=").append(URLEncoder.encode(before, "UTF-8"))
        if (beforeId != null) params.append("&beforeId=").append(URLEncoder.encode(beforeId, "UTF-8"))
        val path = "/v1/devices/" + URLEncoder.encode(deviceId, "UTF-8") + "/events?$params"
        val (code, text) = request("GET", path, null)
        if (code !in 200..299) return@withContext EventPage(emptyList(), null, null)
        val root = JSONObject(text)
        val arr = root.getJSONArray("events")
        val events = (0 until arr.length()).mapNotNull { i ->
            eventFromJson(arr.getJSONObject(i))
        }
        EventPage(
            events,
            root.optStringOrNull("nextBefore"),
            root.optStringOrNull("nextBeforeId"),
        )
    }

    suspend fun locationEvents(deviceId: String, limit: Int = 100): List<LocationEvent> =
        withContext(Dispatchers.IO) {
            val path = "/v1/devices/" + URLEncoder.encode(deviceId, "UTF-8") + "/events?kind=location&limit=" + limit
            val (code, text) = request("GET", path, null)
            if (code !in 200..299) return@withContext emptyList()
            val arr = JSONObject(text).getJSONArray("events")
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val p = o.optJSONObject("payload") ?: return@mapNotNull null
                LocationEvent(
                    p.getDouble("lat"),
                    p.getDouble("lon"),
                    if (p.has("accuracyM")) p.getDouble("accuracyM") else null,
                    o.getString("capturedAt"),
                )
            }
        }

    suspend fun messages(deviceId: String, limit: Int = 100): List<MessageItem> =
        eventsPage(deviceId, source = "chat", limit = limit).events

    suspend fun calls(deviceId: String, limit: Int = 100): List<CallItem> =
        withContext(Dispatchers.IO) {
            val path = "/v1/devices/" + URLEncoder.encode(deviceId, "UTF-8") + "/events?kind=call&limit=" + limit
            val (code, text) = request("GET", path, null)
            if (code !in 200..299) return@withContext emptyList()
            val arr = JSONObject(text).getJSONArray("events")
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val p = o.optJSONObject("payload") ?: return@mapNotNull null
                CallItem(
                    p.optStringOrNull("number"),
                    p.optString("direction"),
                    p.optLong("durationSec"),
                    o.getString("capturedAt"),
                )
            }
        }

    private fun eventFromJson(o: JSONObject): MessageItem? {
        val p = o.optJSONObject("payload") ?: return null
        val source = o.optStringOrNull("source") ?: p.optStringOrNull("source")
        return MessageItem(
            id = o.optString("id", ""),
            app = p.optString("app"),
            conversation = p.optStringOrNull("conversation"),
            sender = p.optStringOrNull("sender"),
            text = p.optString("text"),
            source = source,
            direction = p.optStringOrNull("direction"),
            capturedAt = o.optString("capturedAt", ""),
            receivedAt = o.optStringOrNull("receivedAt"),
        )
    }

    private fun request(method: String, path: String, json: String?): Pair<Int, String> {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("Content-Type", "application/json")
        if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
        if (json != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        }
        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            code to (stream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } catch (e: Exception) {
            0 to "network_error"
        } finally {
            connection.disconnect()
        }
    }

    private fun errorCode(code: Int, text: String): String =
        try {
            JSONObject(text).optString("error", "request_failed")
        } catch (e: Exception) {
            if (code == 0) "network_error" else "request_failed"
        }

    companion object {
        /** The two servers from the owner-signed list, version 1. */
        fun defaultServers(): List<ServerInfo> = listOf(
            ServerInfo("cloudflare", "Cloudflare (main)", "https://andsv-api.homegoing.workers.dev"),
            ServerInfo("aws", "AWS (mirror)", "https://d1yiq28wlvp26a.cloudfront.net"),
        )
    }
}

private fun JSONObject.optStringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key)

sealed class AuthResult {
    data class Success(val token: String) : AuthResult()
    data class Failure(val error: String) : AuthResult()
}
