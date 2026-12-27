package com.deniscerri.ytdl.util.extractors.newpipe.potoken

import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Loopback HTTP endpoint the bundled yt-dlp plugin (yt_dlp_plugins/ytdlnispot) calls to mint web poTokens
 * with [WebPoTokenMinter]. yt-dlp runs in its own process, so this is the bridge back into the app.
 * The port and key reach yt-dlp through env variables (see [environment]) so they never show in commands or logs.
 */
object WebPoTokenServer {
    private const val TAG = "WebPoTokenServer"
    private const val MAX_LINE = 8 * 1024
    private const val MAX_BODY = 64 * 1024

    // other apps can reach a loopback port too, the key keeps them from minting through our WebView
    private val key = UUID.randomUUID().toString().replace("-", "")
    private val executor = Executors.newCachedThreadPool()

    @Volatile
    private var serverSocket: ServerSocket? = null

    /** Env for yt-dlp processes, empty while the server is not running so the plugin reports itself unavailable */
    fun environment(): Map<String, String> {
        val socket = serverSocket?.takeIf { !it.isClosed } ?: return emptyMap()
        return mapOf(
            "YTDLNIS_POT_PORT" to socket.localPort.toString(),
            "YTDLNIS_POT_KEY" to key
        )
    }

    @Synchronized
    fun start() {
        if (serverSocket?.isClosed == false) return
        val socket = try {
            // not getLoopbackAddress(): on Android that is ::1, and the plugin connects to 127.0.0.1
            ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        } catch (e: IOException) {
            Log.e(TAG, "Could not start server", e)
            return
        }
        serverSocket = socket
        thread(isDaemon = true, name = TAG) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                executor.execute { handle(client) }
            }
        }
    }

    @Synchronized
    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handle(client: Socket) = client.use { socket ->
        val (status, body) = try {
            socket.soTimeout = 15_000
            respond(socket.getInputStream())
        } catch (e: Exception) {
            400 to error("Bad request: ${e.message}")
        }

        runCatching {
            val bytes = body.toString().toByteArray()
            val head = "HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(head.toByteArray())
                write(bytes)
                flush()
            }
        }
    }

    private fun respond(input: InputStream): Pair<Int, JsonObject> {
        val requestLine = readLine(input)
        val headers = generateSequence { readLine(input).takeIf { it.isNotEmpty() } }
            .take(100)
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }

        if (!requestLine.startsWith("POST /get_pot ")) return 404 to error("Not found")
        val length = headers["content-length"]?.toIntOrNull()
        if (length == null || length !in 1..MAX_BODY) return 400 to error("Invalid Content-Length")

        val raw = ByteArray(length).also { DataInputStream(input).readFully(it) }
        val json = JsonParser.parseString(String(raw)).asJsonObject

        val givenKey = json.get("key")?.asString ?: ""
        if (!MessageDigest.isEqual(givenKey.toByteArray(), key.toByteArray())) return 403 to error("Invalid key")

        val contentBinding = json.get("content_binding")?.asString
        if (contentBinding.isNullOrBlank()) return 400 to error("Missing content_binding")

        return try {
            val minted = runBlocking { WebPoTokenMinter.mint(contentBinding) }
            200 to JsonObject().apply {
                addProperty("po_token", minted.poToken)
                addProperty("expires_at", minted.expiresAt.epochSecond)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not mint poToken", e)
            500 to error("${e::class.simpleName}: ${e.message}")
        }
    }

    private fun readLine(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            if (out.size() > MAX_LINE) throw IOException("Line too long")
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun error(message: String) = JsonObject().apply { addProperty("error", message) }
}
