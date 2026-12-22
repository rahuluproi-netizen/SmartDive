package inc.`fun`.joyride

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Gemini Live realtime mode: Gemini is ears/eyes/mouth (streaming mic +
 * screen frames over one WebSocket, spoken replies, barge-in); the phone's
 * tools run through the local command dispatch so cursor glide and every
 * safety guard apply. This is the app's only network brain — there is
 * no other server.
 *
 * The API key is the user's own free AI Studio key, Keystore-encrypted on
 * the phone (GeminiKeyStore) and sent only as the x-goog-api-key header.
 */
internal object GeminiLive {
    enum class State { OFF, CONNECTING, LIVE, LISTENING, SPEAKING, ERROR }

    @Volatile var state: State = State.OFF
        private set
    @Volatile var lastError: String = ""
        private set
    @Volatile var lastInput: String = ""
        private set
    @Volatile var lastOutput: String = ""
        private set
    @Volatile var model: String = GeminiProtocol.DEFAULT_MODEL
        private set

    val active: Boolean get() = state != State.OFF && state != State.ERROR

    /** Dispatch executor set by the active session (ClaudeCommands). */
    @Volatile var executor: ((JSONObject) -> JSONObject)? = null

    /** Latest Live Screen frame (jpeg, changed, timestampMs), if streaming. */
    @Volatile var frameProvider: (() -> Triple<ByteArray, Boolean, Long>?)? = null

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()
    @Volatile private var running = false
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var setupDone = false
    @Volatile private var resumptionHandle: String? = null
    @Volatile private var resumptionHandleAt: Long = 0
    @Volatile private var goAway = false
    private var appContext: Context? = null
    private var worker: Thread? = null
    private var micThread: Thread? = null
    private var frameThread: Thread? = null
    private var playThread: Thread? = null
    private var recorder: AudioRecord? = null
    private var track: AudioTrack? = null
    // Bounded: a stalled track or flooding server must not OOM the app.
    // Oldest audio is dropped so playback stays realtime.
    private val playQueue = LinkedBlockingQueue<ByteArray>(96)
    /** Bumped on every start/stop so a dying worker from a previous
     *  session can never resurrect into the next one. */
    private val sessionGen = AtomicInteger(0)
    @Volatile private var reconnectAttempts = 0
    private var toolExecutor: ThreadPoolExecutor? = null
    private val throttle = GeminiProtocol.FrameThrottle()
    private val inputBuf = StringBuilder()
    private val outputBuf = StringBuilder()

    fun addListener(listener: () -> Unit) =
        synchronized(listeners) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) =
        synchronized(listeners) { listeners.remove(listener) }

    private fun notifyChanged() {
        val copy = synchronized(listeners) { listeners.toList() }
        main.post { copy.forEach { runCatching { it() } } }
        ClaudeForeground.notifyChanged()
    }

    private fun setState(next: State, error: String = "") {
        state = next
        if (error.isNotEmpty() || next != State.ERROR) lastError = error
        when (next) {
            State.LISTENING, State.LIVE ->
                CursorBus.update(mode = CursorMode.LISTENING,
                    label = "Gemini Live is listening")
            State.SPEAKING ->
                CursorBus.update(mode = CursorMode.THINKING,
                    label = "Gemini is speaking")
            State.CONNECTING ->
                CursorBus.update(mode = CursorMode.THINKING,
                    label = "Connecting to Gemini Live")
            State.ERROR ->
                CursorBus.update(mode = CursorMode.ERROR, label = "Gemini error")
            State.OFF -> CursorBus.update(mode = CursorMode.IDLE, label = "")
        }
        notifyChanged()
    }

    fun start(context: Context): Boolean {
        if (running) return true
        val app = context.applicationContext
        appContext = app
        val key = GeminiKeyStore.load(app)
        if (key.isNullOrBlank()) {
            setState(State.ERROR,
                "No Gemini API key saved. Add a free key first.")
            return false
        }
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            setState(State.ERROR, "Microphone permission not granted.")
            return false
        }
        model = Store.geminiModel(app)
        running = true
        goAway = false
        // Warm resume: keep a fresh resumption handle across a
        // stop/start so reconnect skips full context setup.
        if (System.currentTimeMillis() - resumptionHandleAt >
            10 * 60 * 1000L) resumptionHandle = null
        reconnectAttempts = 0
        throttle.reset()
        val gen = sessionGen.incrementAndGet()
        toolExecutor?.shutdownNow()
        toolExecutor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(8),
            { r -> Thread(r, "SmartDiveGeminiTool").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy())
        setState(State.CONNECTING)
        Log.i(TAG, "plan: gemini_live_start model=$model")
        worker = Thread({ connectionLoop(key, gen) }, "SmartDiveGeminiLive")
            .apply { isDaemon = true; start() }
        return true
    }

    fun stop() {
        if (!running && state == State.OFF) return
        running = false
        sessionGen.incrementAndGet()
        setupDone = false
        runCatching { socket?.close() }
        socket = null
        out = null
        stopAudio()
        toolExecutor?.shutdownNow(); toolExecutor = null
        worker?.interrupt(); worker = null
        flushTranscripts()
        Log.i(TAG, "action: gemini_live_stop")
        setState(State.OFF)
    }

    private const val TAG = "SmartDiveGemini"

    // ---------- connection ----------

    private fun alive(gen: Int) = running && sessionGen.get() == gen

    private fun connectionLoop(key: String, gen: Int) {
        while (alive(gen)) {
            try {
                wsSession(key, gen)
                if (!alive(gen)) break
                // Clean close / goAway: resume with the handle if we have
                // one. reconnectAttempts resets on setupComplete, so a
                // long healthy session never accumulates towards the cap.
                if (++reconnectAttempts > 5) {
                    setState(State.ERROR, GeminiProtocol.userError(
                        GeminiProtocol.ErrorKind.NETWORK))
                    break
                }
                setState(State.CONNECTING)
                sleepBackoff(gen)
            } catch (e: GeminiFailure) {
                if (!alive(gen)) break
                val kind = GeminiProtocol.classifyError(e.httpStatus, e.message)
                // Log kind/status only: server text may echo request data.
                Log.w(TAG, "verify: gemini_failure kind=$kind " +
                    "status=${e.httpStatus} attempt=$reconnectAttempts")
                if (!GeminiProtocol.shouldReconnect(kind) ||
                    ++reconnectAttempts > 5) {
                    setState(State.ERROR, GeminiProtocol.userError(kind))
                    break
                }
                setState(State.CONNECTING)
                sleepBackoff(gen)
            } catch (e: Exception) {
                if (!alive(gen)) break
                val kind = GeminiProtocol.classifyError(null, e.message)
                Log.w(TAG, "verify: gemini_error kind=$kind " +
                    "attempt=$reconnectAttempts")
                if (++reconnectAttempts > 5) {
                    setState(State.ERROR, GeminiProtocol.userError(kind))
                    break
                }
                setState(State.CONNECTING)
                sleepBackoff(gen)
            } finally {
                if (sessionGen.get() == gen) {
                    setupDone = false
                    stopAudio()
                    runCatching { socket?.close() }
                    socket = null
                    out = null
                }
            }
        }
        if (sessionGen.get() == gen) {
            running = false
            if (state != State.ERROR) setState(State.OFF)
        }
    }

    private fun sleepBackoff(gen: Int) {
        val until = System.currentTimeMillis() +
            minOf(250L * reconnectAttempts, 2000L)
        while (alive(gen) && System.currentTimeMillis() < until) {
            runCatching { Thread.sleep(50) }
        }
    }

    private class GeminiFailure(val httpStatus: Int?, message: String) :
        Exception(message)

    private fun wsSession(key: String, gen: Int) {
        val ssl = SSLSocketFactory.getDefault().createSocket() as SSLSocket
        socket = ssl
        ssl.sslParameters = SSLParameters().apply {
            serverNames = listOf(SNIHostName(GeminiProtocol.HOST))
            endpointIdentificationAlgorithm = "HTTPS"
        }
        ssl.connect(InetSocketAddress(GeminiProtocol.HOST, 443), 10_000)
        ssl.startHandshake()
        ssl.soTimeout = 60_000
        ssl.keepAlive = true
        ssl.tcpNoDelay = true
        val output = ssl.outputStream
        val input = ssl.inputStream
        val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val wsKey = Base64.getEncoder().encodeToString(keyBytes)
        val handshake = "GET ${GeminiProtocol.PATH} HTTP/1.1\r\n" +
            "Host: ${GeminiProtocol.HOST}\r\n" +
            "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $wsKey\r\nSec-WebSocket-Version: 13\r\n" +
            "x-goog-api-key: $key\r\n" +
            "User-Agent: SmartDive/0.10.1-public\r\n\r\n"
        output.write(handshake.toByteArray(StandardCharsets.UTF_8))
        output.flush()
        val headers = readHeaders(input)
        val statusLine = headers.lineSequence().firstOrNull() ?: ""
        val httpStatus = statusLine.split(" ").getOrNull(1)?.toIntOrNull()
        if (httpStatus != 101) {
            throw GeminiFailure(httpStatus,
                "Gemini handshake HTTP $httpStatus")
        }
        out = output
        // First frame must be setup; nothing else until setupComplete.
        wsSend(output, 1, GeminiProtocol.setupMessage(model, resumptionHandle)
            .toString().toByteArray(StandardCharsets.UTF_8))
        val pingStop = booleanArrayOf(false)
        val pinger = Thread({
            while (!pingStop[0] && running) {
                try {
                    Thread.sleep(20_000)
                    wsSend(output, 9, ByteArray(0))
                } catch (_: Exception) { return@Thread }
            }
        }, "SmartDiveGeminiPing").apply { isDaemon = true; start() }
        try {
            readLoop(input, output, gen)
        } finally {
            pingStop[0] = true
            pinger.interrupt()
        }
    }

    private fun readHeaders(input: InputStream): String {
        val headers = StringBuilder()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) throw GeminiFailure(null, "ws handshake closed")
            headers.append(b.toChar())
            matched = if (b == '\r'.code || b == '\n'.code) matched + 1 else 0
            if (headers.length > 16384) {
                throw GeminiFailure(null, "ws headers too large")
            }
        }
        return headers.toString()
    }

    private fun readLoop(input: InputStream, output: OutputStream, gen: Int) {
        val fragment = ByteArrayOutputStream()
        while (alive(gen)) {
            val b0 = input.read()
            if (b0 < 0) return // server closed; caller may resume
            val b1 = input.read()
            if (b1 < 0) return
            val fin = b0 and 0x80 != 0
            val opcode = b0 and 0x0f
            var len = (b1 and 0x7f).toLong()
            if (len == 126L || len == 127L) {
                val extBytes = if (len == 126L) 2 else 8
                len = 0
                repeat(extBytes) {
                    val b = input.read()
                    if (b < 0) return
                    len = (len shl 8) or b.toLong()
                }
            }
            if (len < 0 || len > 16_000_000) {
                throw GeminiFailure(null, "ws frame too large")
            }
            val mask = if (b1 and 0x80 != 0) {
                val m = ByteArray(4)
                for (i in m.indices) {
                    val b = input.read()
                    if (b < 0) return
                    m[i] = b.toByte()
                }
                m
            } else null
            val payload = ByteArray(len.toInt())
            var read = 0
            while (read < payload.size) {
                val n = input.read(payload, read, payload.size - read)
                if (n < 0) return
                read += n
            }
            if (mask != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor
                        mask[i % 4].toInt()).toByte()
                }
            }
            when (opcode) {
                9 -> wsSend(output, 0xA, payload)
                8 -> return
                1, 2, 0 -> {
                    if (fragment.size() + payload.size > 16_000_000) {
                        throw GeminiFailure(null, "ws message too large")
                    }
                    fragment.write(payload)
                    if (!fin) continue
                    val text = fragment.toString(StandardCharsets.UTF_8.name())
                    fragment.reset()
                    if (text.isNotBlank()) handleServerMessage(text, output)
                    if (goAway) return
                }
            }
        }
    }

    private fun handleServerMessage(text: String, output: OutputStream) {
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        // One malformed server message must not kill the session; only
        // the typed error branch below is fatal.
        try {
        when {
            msg.has("setupComplete") || msg.has("setup_complete") -> {
                setupDone = true
                goAway = false
                reconnectAttempts = 0
                Log.i(TAG, "perception: setup_complete")
                setState(State.LISTENING)
                startAudio()
            }
            msg.has("serverContent") -> msg.optJSONObject("serverContent")
                ?.let { handleServerContent(it) }
            msg.has("toolCall") -> msg.optJSONObject("toolCall")
                ?.let { handleToolCall(it, output) }
            msg.has("sessionResumptionUpdate") -> {
                val update = msg.optJSONObject("sessionResumptionUpdate")
                    ?: return
                val handle = update.optString("newHandle",
                    update.optString("new_handle", ""))
                if (handle.isNotEmpty()) {
                    resumptionHandle = handle
                    resumptionHandleAt = System.currentTimeMillis()
                }
            }
            msg.has("goAway") -> {
                // Server is about to drop us; reconnect with the handle.
                goAway = true
            }
            msg.has("error") -> {
                val err = msg.optJSONObject("error")
                val message = err?.optString("message", "") ?: ""
                val code = err?.optInt("code", 0)?.takeIf { it > 0 }
                throw GeminiFailure(code, message.ifEmpty { "Gemini error" })
            }
        }
        } catch (e: GeminiFailure) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "perception: bad_server_message " +
                e.javaClass.simpleName)
        }
    }

    private fun handleServerContent(content: JSONObject) {
        if (content.optBoolean("interrupted", false)) {
            // Barge-in: the user started speaking over Gemini.
            flushPlayback()
            setState(State.LISTENING)
        }
        val inputTx = content.optJSONObject("inputTranscription")
            ?: content.optJSONObject("input_transcription")
        if (inputTx != null) {
            val t = inputTx.optString("text", "")
            if (t.isNotEmpty()) {
                synchronized(inputBuf) { inputBuf.append(t) }
                if (synchronized(inputBuf) { inputBuf.length } > 12_000) {
                    flushTranscripts()
                }
                lastInput = synchronized(inputBuf) { inputBuf.toString() }
                notifyChanged()
            }
        }
        val outputTx = content.optJSONObject("outputTranscription")
            ?: content.optJSONObject("output_transcription")
        if (outputTx != null) {
            val t = outputTx.optString("text", "")
            if (t.isNotEmpty()) {
                synchronized(outputBuf) { outputBuf.append(t) }
                if (synchronized(outputBuf) { outputBuf.length } > 12_000) {
                    flushTranscripts()
                }
                lastOutput = synchronized(outputBuf) { outputBuf.toString() }
                notifyChanged()
            }
        }
        val parts = content.optJSONObject("modelTurn")
            ?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val inline = part.optJSONObject("inlineData")
                    ?: part.optJSONObject("inline_data") ?: continue
                val mime = inline.optString("mimeType",
                    inline.optString("mime_type", ""))
                val data = inline.optString("data", "")
                if (data.isNotEmpty() && mime.startsWith("audio")) {
                    runCatching {
                        val chunk = Base64.getDecoder().decode(data)
                        while (!playQueue.offer(chunk)) playQueue.poll()
                    }
                    if (state != State.SPEAKING) setState(State.SPEAKING)
                }
            }
        }
        if (content.optBoolean("turnComplete", false) ||
            content.optBoolean("turn_complete", false)) {
            flushTranscripts()
            if (playQueue.isEmpty() && state == State.SPEAKING) {
                setState(State.LISTENING)
            }
        }
    }

    private fun flushTranscripts() {
        val ctx = appContext ?: return
        val said = synchronized(inputBuf) {
            val v = inputBuf.toString().trim(); inputBuf.setLength(0); v
        }
        val replied = synchronized(outputBuf) {
            val v = outputBuf.toString().trim(); outputBuf.setLength(0); v
        }
        if (said.isNotEmpty()) {
            lastInput = said
            Store.appendTranscript(ctx, "user", said)
            Store.setVoiceLast(ctx, said)
        }
        if (replied.isNotEmpty()) {
            lastOutput = replied
            Store.appendTranscript(ctx, "gemini", replied)
        }
        if (said.isNotEmpty() || replied.isNotEmpty()) notifyChanged()
    }

    private fun handleToolCall(toolCall: JSONObject, output: OutputStream) {
        val calls = toolCall.optJSONArray("functionCalls")
            ?: toolCall.optJSONArray("function_calls") ?: return
        CursorBus.update(mode = CursorMode.THINKING, label = "Working on it")
        // Serial, bounded execution: tool calls run in order on one
        // thread, and a flooding model cannot pile up unbounded threads.
        // Every call gets a response, including malformed ones, so the
        // model is never left waiting on a dead tool call.
        val task = Runnable {
            val responses = mutableListOf<Triple<String, String, JSONObject>>()
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                val id = call.optString("id", "")
                val name = call.optString("name", "")
                val result = if (i >= 8) {
                    JSONObject().put("ok", false)
                        .put("error", "Too many tool calls in one turn")
                        .put("error_type", "tool_call_limit")
                } else runCatching {
                    val resolved = GeminiProtocol.resolveTool(
                        name, call.optJSONObject("args"))
                    val command = resolved.command
                    when {
                        resolved.error != null -> resolved.error
                        command == null -> JSONObject().put("ok", false)
                            .put("error", "Unknown tool: $name")
                            .put("error_type", "unknown_tool")
                        executor == null -> JSONObject().put("ok", false)
                            .put("error", "No active phone session. " +
                                "Ask the user to start a session.")
                            .put("error_type", "no_session")
                        else -> runCatching { executor!!(command) }
                            .getOrElse {
                                JSONObject().put("ok", false)
                                    .put("error", "tool failed")
                                    .put("error_type", "execution_error")
                            }
                    }
                }.getOrElse {
                    JSONObject().put("ok", false)
                        .put("error", "tool failed")
                        .put("error_type", "execution_error")
                }
                // Name/outcome only — never args or screen text.
                Log.i(TAG, "action: tool=$name ok=" +
                    result.optBoolean("ok") + " error_type=" +
                    result.optString("error_type", ""))
                responses.add(Triple(id, name,
                    runCatching { GeminiProtocol.sanitizeResult(result) }
                        .getOrDefault(JSONObject().put("ok", false)
                            .put("error_type", "sanitize_failed"))))
            }
            if (responses.isNotEmpty() && running) {
                runCatching {
                    wsSend(output, 1,
                        GeminiProtocol.toolResponseMessage(responses)
                            .toString().toByteArray(StandardCharsets.UTF_8))
                }
            }
        }
        val pool = toolExecutor
        if (pool == null || runCatching { pool.execute(task) }.isFailure) {
            Log.w(TAG, "action: tool_queue_full count=${calls.length()}")
            // Queue full / stopping: answer with a typed busy error
            // rather than dropping the calls silently.
            Thread({
                val responses = (0 until calls.length()).mapNotNull { i ->
                    calls.optJSONObject(i)?.let { call ->
                        Triple(call.optString("id", ""),
                            call.optString("name", ""),
                            JSONObject().put("ok", false)
                                .put("error", "Phone is busy, retry shortly")
                                .put("error_type", "busy"))
                    }
                }
                if (responses.isNotEmpty() && running) {
                    runCatching {
                        wsSend(output, 1,
                            GeminiProtocol.toolResponseMessage(responses)
                                .toString().toByteArray(StandardCharsets.UTF_8))
                    }
                }
            }, "SmartDiveGeminiToolBusy").apply { isDaemon = true; start() }
        }
    }

    private fun wsSend(output: OutputStream, opcode: Int, payload: ByteArray) {
        val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val frame = ByteArrayOutputStream()
        frame.write(0x80 or opcode)
        when {
            payload.size < 126 -> frame.write(0x80 or payload.size)
            payload.size <= 65535 -> {
                frame.write(0x80 or 126)
                frame.write(payload.size shr 8 and 0xff)
                frame.write(payload.size and 0xff)
            }
            else -> {
                frame.write(0x80 or 127)
                for (i in 7 downTo 0) {
                    frame.write((payload.size.toLong() shr (8 * i) and 0xff).toInt())
                }
            }
        }
        frame.write(mask)
        for (i in payload.indices) {
            frame.write(payload[i].toInt() xor mask[i % 4].toInt())
        }
        synchronized(output) { output.write(frame.toByteArray()); output.flush() }
    }

    private fun sendJson(message: JSONObject): Boolean {
        val output = out ?: return false
        if (!setupDone || !running) return false
        return runCatching {
            wsSend(output, 1, message.toString()
                .toByteArray(StandardCharsets.UTF_8))
            true
        }.getOrDefault(false)
    }

    // ---------- audio ----------

    private fun startAudio() {
        stopAudio()
        startPlayback()
        startMic()
        startFrames()
    }

    private fun startMic() {
        val minBuf = AudioRecord.getMinBufferSize(
            GeminiProtocol.MIC_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return
        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                GeminiProtocol.MIC_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, GeminiProtocol.MIC_CHUNK_BYTES * 4))
        }.getOrNull() ?: return
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            return
        }
        recorder = rec
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true
            }
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(rec.audioSessionId)?.enabled = true
            }
        }
        runCatching { rec.startRecording() }
        micThread = Thread({
            val buffer = ByteArray(GeminiProtocol.MIC_CHUNK_BYTES)
            while (running && setupDone && recorder === rec) {
                val n = runCatching { rec.read(buffer, 0, buffer.size) }
                    .getOrDefault(-1)
                if (n <= 0) {
                    if (n < 0) break
                    runCatching { Thread.sleep(10) }
                    continue
                }
                if (Voice.muted) continue
                sendJson(GeminiProtocol.audioMessage(buffer, n))
            }
        }, "SmartDiveGeminiMic").apply { isDaemon = true; start() }
    }

    private fun startPlayback() {
        val minBuf = AudioTrack.getMinBufferSize(
            GeminiProtocol.PLAY_RATE, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT)
        val audioTrack = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setAudioFormat(AudioFormat.Builder()
                    .setSampleRate(GeminiProtocol.PLAY_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build())
                .setBufferSizeInBytes(maxOf(minBuf, 48_000))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return
        track = audioTrack
        runCatching { audioTrack.play() }
        playQueue.clear()
        playThread = Thread({
            while (running && track === audioTrack) {
                val chunk = runCatching { playQueue.take() }.getOrNull()
                    ?: break
                runCatching {
                    audioTrack.write(chunk, 0, chunk.size)
                }
                if (playQueue.isEmpty() && state == State.SPEAKING) {
                    // Give turnComplete a beat; settle back to listening.
                    main.postDelayed({
                        if (playQueue.isEmpty() && state == State.SPEAKING &&
                            running) {
                            setState(State.LISTENING)
                        }
                    }, 350)
                }
            }
        }, "SmartDiveGeminiPlay").apply { isDaemon = true; start() }
    }

    private fun flushPlayback() {
        playQueue.clear()
        runCatching {
            track?.pause()
            track?.flush()
            track?.play()
        }
    }

    private fun startFrames() {
        val gen = sessionGen.get()
        frameThread = Thread({
            while (alive(gen) && setupDone) {
                runCatching { Thread.sleep(120) }
                if (!alive(gen) || !setupDone) break
                val frame = runCatching { frameProvider?.invoke() }
                    .getOrNull() ?: continue
                val (jpeg, changed, ts) = frame
                if (throttle.shouldSend(System.currentTimeMillis(), ts, changed)) {
                    sendJson(GeminiProtocol.videoMessage(jpeg))
                }
            }
        }, "SmartDiveGeminiFrames").apply { isDaemon = true; start() }
    }

    private fun stopAudio() {
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
        micThread?.interrupt(); micThread = null
        frameThread?.interrupt(); frameThread = null
        playQueue.clear()
        runCatching { track?.pause(); track?.flush(); track?.stop() }
        runCatching { track?.release() }
        track = null
        playThread?.interrupt(); playThread = null
    }

    fun stateJson(context: Context): JSONObject = JSONObject()
        .put("gemini_live_active", active)
        .put("gemini_state", state.name.lowercase())
        .put("gemini_key_saved", GeminiKeyStore.hasKey(context))
        .put("gemini_model", Store.geminiModel(context))
        .put("gemini_error", lastError)
}
