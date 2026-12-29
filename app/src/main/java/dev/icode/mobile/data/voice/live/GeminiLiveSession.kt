package dev.icode.mobile.data.voice.live

import dev.icode.mobile.data.voice.speech.VoiceOutput
import dev.icode.mobile.data.voice.speech.WholeSamples
import dev.icode.mobile.domain.voice.LiveVoicePhase
import dev.icode.mobile.domain.voice.LiveVoiceTransport
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** What the Gemini Live model can do on the phone, and what it sees of it. */
internal interface GeminiLiveHands {
    val instructions: String

    /** True when a planner model does the steps: its long calls must not stop the talk. */
    val planned: Boolean

    /** Function declarations as the Live API takes them. */
    fun declarations(): JSONArray

    suspend fun call(name: String, arguments: JSONObject): String

    /** The screen now as a small JPEG, or null when it may not or cannot be seen. */
    suspend fun glance(): ByteArray?
}

/**
 * Gemini Live over its bidirectional WebSocket, on the user's own Gemini key (off by default). The
 * connection stays open for the whole talk; 16 kHz PCM goes up, 24 kHz PCM comes back, the screen goes
 * up as a picture when it changes, and the model's function calls run on [hands].
 */
internal class GeminiLiveSession(
    private val http: HttpClient,
    private val apiKey: String?,
    private val audio: LiveAudioSource,
    private val outputFactory: () -> VoiceOutput,
    private val hands: GeminiLiveHands,
    private val muted: () -> Boolean,
) : LiveTransport {
    override val kind = LiveVoiceTransport.GeminiLive

    private val interrupts = Channel<Unit>(Channel.CONFLATED)
    private var resumption: String? = null

    override suspend fun interrupt() {
        interrupts.trySend(Unit)
    }

    override suspend fun onMuteChanged(muted: Boolean) = Unit

    override suspend fun run(events: LiveTransportEvents) {
        if (apiKey.isNullOrBlank()) {
            events.onError("Gemini Live needs a Google Gemini key: add it in Assistant settings, Providers")
            return
        }
        var reconnects = 0
        while (true) {
            events.onPhase(LiveVoicePhase.Connecting)
            var ready = false
            var why = "Connection lost"
            try {
                http.webSocket("$URL?key=$apiKey") {
                    converse(events) { ready = true }
                    closeReason.await()?.message?.takeIf { it.isNotBlank() }?.let { why = it }
                }
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (failure: Exception) {
                why = failure.message ?: why
            }
            // Every connection counts against the day's free requests: only an open talk is taken up again, and not forever.
            if (!ready || resumption == null || reconnects++ >= MAX_RECONNECTS) {
                events.onError("Gemini Live: " + why.replace(apiKey, "***").take(300))
                return
            }
            delay(RECONNECT_MILLIS)
        }
    }

    private suspend fun DefaultClientWebSocketSession.converse(events: LiveTransportEvents, onReady: () -> Unit) = coroutineScope {
        val output = outputFactory()
        val playback = Channel<ByteArray?>(Channel.UNLIMITED)
        var samples = WholeSamples()
        var speaking = false
        var echoCancelled = false
        var heard = ""
        var said = ""
        val calls = ConcurrentHashMap<String, Job>()
        val streams = mutableListOf<Job>()

        // A null in the queue marks the end of an answer: once it is heard, the app is listening again.
        val player = launch {
            for (pcm in playback) {
                if (pcm != null) {
                    output.play(pcm, OUTPUT_RATE)
                } else {
                    output.drain()
                    speaking = false
                    events.onPhase(if (muted()) LiveVoicePhase.Muted else LiveVoicePhase.Listening)
                }
            }
        }

        fun hush() {
            while (playback.tryReceive().isSuccess) { /* drop queued sound */ }
            output.flush()
            samples = WholeSamples()
            speaking = false
        }

        suspend fun sendJson(payload: JSONObject) {
            runCatching { send(Frame.Text(payload.toString())) }.onFailure { if (it is CancellationException && !isActive) throw it }
        }

        fun realtime(kind: String, mime: String, bytes: ByteArray) = JSONObject().put(
            "realtimeInput",
            JSONObject().put(kind, JSONObject().put("mimeType", mime).put("data", Base64.getEncoder().encodeToString(bytes))),
        )

        fun startStreams() {
            streams += launch {
                audio.frames(INPUT_RATE, onAec = { echoCancelled = it; events.onAecState(it) })
                    .catch { failure ->
                        if (failure is CancellationException) throw failure
                        events.onError(failure.message ?: "Microphone error")
                    }
                    // Without echo cancelling the model would hear itself and cut itself off.
                    .collect { pcm -> if (!muted() && (echoCancelled || !speaking)) sendJson(realtime("audio", "audio/pcm;rate=$INPUT_RATE", pcm)) }
            }
            streams += launch {
                var last = 0
                while (isActive) {
                    delay(SCREEN_MILLIS)
                    if (muted()) continue
                    val jpeg = runCatching { hands.glance() }.getOrNull() ?: continue
                    val print = jpeg.contentHashCode()
                    if (print != last) {
                        last = print
                        sendJson(realtime("video", "image/jpeg", jpeg))
                    }
                }
            }
            streams += launch {
                for (tap in interrupts) {
                    hush()
                    events.onPhase(if (muted()) LiveVoicePhase.Muted else LiveVoicePhase.Listening)
                }
            }
        }

        fun runCall(call: JSONObject) {
            val id = call.optString("id")
            val name = call.optString("name")
            val job = launch {
                val result = try {
                    hands.call(name, call.optJSONObject("args") ?: JSONObject())
                } catch (stopped: CancellationException) {
                    throw stopped
                } catch (failure: Exception) {
                    "Failed: ${failure.message}"
                }
                val response = JSONObject().put("id", id).put("name", name).put("response", JSONObject().put("result", result))
                if (hands.planned) response.put("scheduling", "WHEN_IDLE")
                sendJson(JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray().put(response))))
                calls.remove(id)
            }
            calls[id] = job
            if (job.isCompleted) calls.remove(id)
        }

        try {
            sendJson(setup())
            for (frame in incoming) {
                // The Live API sends its JSON as binary frames as often as text ones.
                val message = runCatching { JSONObject(frame.readBytes().decodeToString()) }.getOrNull() ?: continue
                if (message.has("setupComplete")) {
                    onReady()
                    startStreams()
                    events.onPhase(if (muted()) LiveVoicePhase.Muted else LiveVoicePhase.Listening)
                }
                message.optJSONObject("sessionResumptionUpdate")?.let { update ->
                    val handle = update.optString("newHandle")
                    if (handle.isNotBlank() && update.optBoolean("resumable", true)) resumption = handle
                }
                if (message.has("goAway")) break
                message.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { list ->
                    events.onPhase(LiveVoicePhase.Thinking)
                    for (i in 0 until list.length()) runCall(list.getJSONObject(i))
                }
                message.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
                    for (i in 0 until ids.length()) calls.remove(ids.optString(i))?.cancel()
                }
                val content = message.optJSONObject("serverContent") ?: continue
                if (content.optBoolean("interrupted")) {
                    hush()
                    events.onPhase(LiveVoicePhase.Interrupted)
                }
                content.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                    heard += it
                    events.onUserTranscript(heard.trim(), final = false)
                }
                content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                    said += it
                    events.onAssistantTranscript(said.trim(), final = false)
                }
                content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                    for (i in 0 until parts.length()) {
                        val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data").orEmpty()
                        if (data.isEmpty()) continue
                        val pcm = samples.of(Base64.getDecoder().decode(data))
                        if (pcm.isEmpty()) continue
                        if (!speaking) {
                            speaking = true
                            events.onPhase(LiveVoicePhase.Speaking)
                        }
                        playback.trySend(pcm)
                    }
                }
                if (content.optBoolean("turnComplete")) {
                    if (heard.isNotBlank() || said.isNotBlank()) events.onTurnCompleted(heard.trim(), said.trim())
                    heard = ""
                    said = ""
                    playback.trySend(null)
                }
            }
        } finally {
            streams.forEach(Job::cancel)
            calls.values.forEach(Job::cancel)
            playback.close()
            output.close()
            player.cancel()
        }
    }

    private fun setup(): JSONObject {
        val body = JSONObject()
            .put("model", "models/$MODEL")
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put("thinkingConfig", JSONObject().put("thinkingLevel", if (hands.planned) "LOW" else "MINIMAL")),
            )
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", hands.instructions))))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", hands.declarations())))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            .put("sessionResumption", JSONObject().apply { resumption?.let { put("handle", it) } })
        return JSONObject().put("setup", body)
    }

    internal companion object {
        const val MODEL = "gemini-4-live"
        private const val URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private const val INPUT_RATE = 16_000
        private const val OUTPUT_RATE = 24_000
        private const val SCREEN_MILLIS = 2_000L
        private const val RECONNECT_MILLIS = 1_000L
        private const val MAX_RECONNECTS = 3
    }
}
