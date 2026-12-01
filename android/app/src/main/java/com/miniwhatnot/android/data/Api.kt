package com.miniwhatnot.android.data

import com.miniwhatnot.android.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit

val json = Json {
    ignoreUnknownKeys = true
    classDiscriminator = "type"
    encodeDefaults = true
}

class ApiException(val status: Int, message: String) : IOException(message)

/**
 * Talks to the Ktor server. Demo auth sends the persona id as X-User-Id. A real app would
 * attach a session token from secure storage here.
 */
class Api(private val baseUrl: String = BuildConfig.API_BASE_URL) {
    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json".toMediaType()

    /** The demo persona the app is acting as. Switching it reconnects live shows. */
    val userId: StateFlow<String> get() = _userId
    private val _userId = MutableStateFlow("u_maya")
    fun switchUser(id: String) { _userId.value = id }

    private suspend fun call(method: String, path: String, body: String? = null): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(baseUrl + path)
            .header("X-User-Id", _userId.value)
            .method(method, body?.toRequestBody(jsonType) ?: if (method == "GET") null else "".toRequestBody(jsonType))
            .build()
        client.newCall(req).execute().use { r: Response ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiException(r.code, text)
            text
        }
    }

    suspend fun users(): List<User> = json.decodeFromString(call("GET", "/api/users"))
    suspend fun shows(): List<ShowSummary> = json.decodeFromString(call("GET", "/api/shows"))
    suspend fun eligibility(auctionId: String): UserDecision = json.decodeFromString(call("GET", "/api/auctions/$auctionId/eligibility"))
    suspend fun controls(): AccountControls = json.decodeFromString(call("GET", "/api/me/controls"))
    suspend fun saveControls(c: AccountControls): AccountControls = json.decodeFromString(call("PUT", "/api/me/controls", json.encodeToString(c)))
    suspend fun pauseBidding(minutes: Int): AccountControls = json.decodeFromString(call("POST", "/api/me/controls/pause", json.encodeToString(PauseReq(minutes))))
    suspend fun verifyId(): User = json.decodeFromString(call("POST", "/api/me/verify-id"))

    /** A live show's frames as a cold Flow: collecting opens the socket, cancelling closes it. */
    fun showSocket(showId: String, onOpen: (WebSocket) -> Unit): Flow<ShowFrame> = callbackFlow {
        val wsUrl = baseUrl.replaceFirst("http", "ws") + "/ws/shows/$showId?userId=${_userId.value}"
        val ws = client.newWebSocket(Request.Builder().url(wsUrl).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = onOpen(webSocket)
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { json.decodeFromString(ShowFrame.serializer(), text) }.onSuccess { trySend(it) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close(t) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close() }
        })
        awaitClose { ws.close(1000, null) }
    }

    fun send(ws: WebSocket, frame: ClientFrame) = ws.send(json.encodeToString(ClientFrame.serializer(), frame))
}
