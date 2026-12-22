package inc.`fun`.joyride

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turn-based local voice: on-device/system SpeechRecognizer (hi-IN first,
 * en-IN fallback) + TextToSpeech replies. One utterance is recognized and
 * local quick commands run instantly; anything else gets an honest failure
 * in the user's language (Gemini Live is the realtime path).
 */
internal object Voice {
    @Volatile var listening = false
        private set
    @Volatile var speaking = false
        private set
    @Volatile var muted = false
        private set
    @Volatile var partial = ""
        private set
    @Volatile var lastTranscript = ""
        private set
    @Volatile var lastReply = ""
        private set
    @Volatile var rmsDb = 0f
        private set
    @Volatile var lastError = ""
        private set

    /** Executes a local command JSON; set by the active session. */
    @Volatile var executor: ((JSONObject) -> JSONObject)? = null

    /** Opens a feature screen (learning/teach/permissions/home). */
    @Volatile var screenOpener: ((String) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var queuedSpeech: String? = null
    private var triedEnglishFallback = false
    /** Bumped per recognition session; stale recognizer callbacks and
     *  results arriving after stop/mute are ignored. */
    @Volatile private var recognitionGen = 0
    @Volatile private var recognitionPending = false
    private var lastRmsNotifyAt = 0L
    private val utteranceLock = Any()

    fun addListener(listener: () -> Unit) = synchronized(listeners) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) = synchronized(listeners) { listeners.remove(listener) }

    private fun notifyChanged() {
        val copy = synchronized(listeners) { listeners.toList() }
        main.post { copy.forEach { runCatching { it() } } }
        ClaudeForeground.notifyChanged()
    }

    fun setMuted(value: Boolean) {
        muted = value
        CursorBus.update(mode = if (value) CursorMode.MUTED else CursorMode.IDLE,
            label = if (value) "Mic muted" else "")
        if (value) stopListening()
        notifyChanged()
    }

    fun speak(context: Context, text: String) {
        if (text.isBlank()) return
        lastReply = text
        Store.appendTranscript(context, "assistant", text)
        notifyChanged()
        main.post {
            val app = context.applicationContext
            if (tts == null) {
                queuedSpeech = text
                tts = TextToSpeech(app) { status ->
                    ttsReady = status == TextToSpeech.SUCCESS
                    if (!ttsReady) {
                        // Reset so the next speak() retries init instead
                        // of queueing into a dead engine forever.
                        runCatching { tts?.shutdown() }
                        tts = null
                        queuedSpeech = null
                        speaking = false
                        lastError = "Text to speech could not start"
                        notifyChanged()
                    } else {
                        val r = tts?.setLanguage(Locale("hi", "IN"))
                        if (r == TextToSpeech.LANG_MISSING_DATA ||
                            r == TextToSpeech.LANG_NOT_SUPPORTED) {
                            tts?.setLanguage(Locale.ENGLISH)
                        }
                        tts?.setSpeechRate(1.05f)
                        tts?.setOnUtteranceProgressListener(
                            object : UtteranceProgressListener() {
                                override fun onStart(id: String?) {
                                    speaking = true; notifyChanged()
                                }
                                override fun onDone(id: String?) {
                                    speaking = false; notifyChanged()
                                }
                                override fun onStop(id: String?,
                                                    interrupted: Boolean) {
                                    speaking = false; notifyChanged()
                                }
                                @Deprecated("deprecated")
                                override fun onError(id: String?) {
                                    speaking = false; notifyChanged()
                                }
                                override fun onError(id: String?, code: Int) {
                                    speaking = false; notifyChanged()
                                }
                            })
                        queuedSpeech?.let { speakNow(it); queuedSpeech = null }
                    }
                }
            } else if (ttsReady) speakNow(text) else queuedSpeech = text
        }
    }

    private fun speakNow(text: String) {
        val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null,
            "smart-dive")
        // If the engine rejects it no progress callback will ever fire,
        // so do not leave `speaking` stuck true.
        speaking = result == TextToSpeech.SUCCESS
        if (!speaking) lastError = "Text to speech failed"
        notifyChanged()
    }

    fun listen(context: Context): Boolean {
        if (muted) {
            lastError = "Microphone is muted"
            notifyChanged()
            return false
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            lastError = "Speech recognition is not available on this phone"
            notifyChanged()
            return false
        }
        if (listening || recognitionPending) return true
        triedEnglishFallback = false
        recognitionPending = true
        val gen = ++recognitionGen
        main.post { startRecognition(context.applicationContext, "hi-IN", gen) }
        // If the recognizer never becomes ready or errors, do not wedge
        // every future listen() behind the pending flag.
        main.postDelayed({
            if (gen == recognitionGen && recognitionPending && !listening) {
                recognitionPending = false
                lastError = "Speech recognizer did not start. Please try again."
                notifyChanged()
            }
        }, 6_000)
        return true
    }

    fun stopListening() {
        // Invalidate the session first: a result delivered after stop,
        // mute or session end must not execute as a fresh command.
        recognitionGen++
        recognitionPending = false
        main.post {
            runCatching { recognizer?.cancel() }
            listening = false
            notifyChanged()
        }
    }

    private fun startRecognition(app: Context, language: String, gen: Int) {
        runCatching { recognizer?.destroy() }
        val rec = SpeechRecognizer.createSpeechRecognizer(app)
        recognizer = rec
        rec.setRecognitionListener(object : RecognitionListener {
            private fun stale() = gen != recognitionGen
            override fun onReadyForSpeech(params: Bundle?) {
                if (stale()) return
                recognitionPending = false
                listening = true; partial = ""; lastError = ""
                CursorBus.update(mode = CursorMode.LISTENING, label = "Listening…")
                notifyChanged()
            }
            override fun onBeginningOfSpeech() {
                if (stale()) return
                listening = true; notifyChanged()
            }
            override fun onRmsChanged(rmsdB: Float) {
                if (stale()) return
                rmsDb = rmsdB
                // RMS fires many times a second; notifying each time
                // floods the main thread with UI updates.
                val now = System.currentTimeMillis()
                if (listening && now - lastRmsNotifyAt >= 120) {
                    lastRmsNotifyAt = now
                    notifyChanged()
                }
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                if (stale()) return
                listening = false
                CursorBus.update(mode = CursorMode.THINKING, label = "")
                notifyChanged() }
            override fun onError(error: Int) {
                if (stale()) return
                recognitionPending = false
                listening = false
                val languageError = error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                if (languageError && !triedEnglishFallback) {
                    triedEnglishFallback = true
                    startRecognition(app, "en-IN", gen)
                    return
                }
                lastError = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "Microphone audio error"
                    SpeechRecognizer.ERROR_CLIENT -> "Speech recognizer client error"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        "Microphone permission not granted"
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "Speech recognition network error"
                    SpeechRecognizer.ERROR_NO_MATCH -> "Did not catch that. Please say it again."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer busy"
                    SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Heard nothing. Please say it again."
                    else -> "Speech recognition error $error"
                }
                notifyChanged()
            }
            override fun onResults(results: Bundle?) {
                if (stale()) return
                recognitionPending = false
                listening = false
                val matches = results?.getStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    // Dispatch can block for seconds (gestures, waits,
                    // sequences) and this callback runs on the main
                    // thread — never execute a command here.
                    Thread({
                        runCatching { handleUtterance(app, text) }
                            .onFailure {
                                Log.w("SmartDiveVoice",
                                    "action: utterance_failed " +
                                        it.javaClass.simpleName)
                            }
                    }, "SmartDiveVoiceUtterance")
                        .apply { isDaemon = true; start() }
                }
                else {
                    lastError = "Did not catch that. Please say it again."
                    notifyChanged()
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (stale()) return
                val matches = partialResults?.getStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION)
                partial = matches?.firstOrNull().orEmpty()
                notifyChanged()
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.packageName)
        }
        try {
            rec.startListening(intent)
        } catch (e: Exception) {
            recognitionPending = false
            listening = false
            lastError = "Could not start speech recognition"
            notifyChanged()
        }
    }

    /** Runs one recognized utterance. Returns the spoken reply.
     *  Serialized: two utterances must not dispatch concurrently. */
    fun handleUtterance(context: Context, raw: String): String =
        synchronized(utteranceLock) { handleUtteranceLocked(context, raw) }

    private fun handleUtteranceLocked(context: Context, raw: String): String {
        val text = raw.trim()
        lastTranscript = text
        partial = ""
        Store.setVoiceLast(context, text)
        Store.appendTranscript(context, "user", text)
        notifyChanged()
        // Language auto-switch: override phrases persist; otherwise the
        // language of this very message decides the reply language.
        LanguageDetector.overrideFrom(text)?.let { lang ->
            FeatureStore.setLanguageOverride(context, lang)
            FeatureStore.setCurrentLanguage(context, lang)
            val reply = LanguageDetector.reply(lang,
                "Okay, I will reply in English now.",
                "Theek hai, ab Hinglish me jawab dunga.",
                "Thik ba, ab Bhojpuri me jawab deb.")
            speak(context, reply)
            return reply
        }
        val lang = LanguageDetector.resolve(text,
            FeatureStore.languageOverride(context))
        FeatureStore.setCurrentLanguage(context, lang)
        fun say(en: String, hi: String, bh: String): String {
            val reply = LanguageDetector.reply(lang, en, hi, bh)
            speak(context, reply)
            return reply
        }
        // Correction: the last tap/click was wrong -> learn from it.
        if (Learner.isCorrectionPhrase(text)) {
            val exec = executor
            if (exec != null) {
                val result = runCatching {
                    exec(JSONObject().put("action", "mark_wrong"))
                }.getOrNull()
                val learned = result?.optBoolean("rule_learned") == true
                return say(
                    if (learned) "Sorry. I logged that mistake and saved a correction for next time."
                    else "Sorry. I logged that mistake; I will not auto-learn from risky actions.",
                    if (learned) "Sorry, galti note kar li aur agli baar ke liye correction seekh liya."
                    else "Sorry, galti note kar li. Risky action se khud nahi seekhunga.",
                    if (learned) "Maaf kari, galti note kar le bani aur agli baar khatir correction seekh le bani."
                    else "Maaf kari, galti note kar le bani. Risky action se khud na seekhab.")
            }
        }
        // Complex-task engine: confirmation answers, cancel, repeat and
        // multi-step goals route to the planner loop; simple commands
        // keep the instant local path below.
        if (TaskEngine.phase == TaskEngine.Phase.AWAITING_CONFIRM) {
            val answer = TaskPlan.confirmAnswer(text)
            if (answer != null) {
                TaskEngine.confirm(answer)
                return say(
                    if (answer) "Confirmed. Continuing." else "Okay, stopped.",
                    if (answer) "Confirm ho gaya, aage badhta hoon."
                    else "Theek hai, rok diya.",
                    if (answer) "Confirm ho gaile, aage badhat bani."
                    else "Thik ba, rok deli.")
            }
        }
        if (TaskEngine.isRunning() && TaskPlan.isCancelPhrase(text)) {
            TaskEngine.cancel()
            return say("Okay, task cancelled.",
                "Theek hai, task band kar diya.",
                "Thik ba, task band kar deli.")
        }
        // Phase 2: save/run named skills, schedule tasks by voice.
        Phase2.parseSkillSave(text)?.let { name ->
            val skill = Phase2Store.saveSkillFromTrace(context, name)
            return if (skill != null) say(
                "Saved as skill: " + skill.name + ". Say \"" + skill.name +
                    " chalao\" to run it again.",
                "Skill save ho gayi: " + skill.name + ". Dobara chalane " +
                    "ke liye bolo \"" + skill.name + " chalao\".",
                "Skill save ho gaile: " + skill.name + ". Dobara chalave " +
                    "khatir boli \"" + skill.name + " chalao\".")
            else say(
                "No successful task to save yet. Finish a task first, then save it.",
                "Abhi save karne ke liye koi successful task nahi hai. Pehle ek task pura karo, phir save karo.",
                "Abhi save kare khatir koi successful task nahi ba. Pahile ek task pura kari, phir save kari.")
        }
        Phase2.matchSkillRun(text, Phase2Store.skills(context))?.let { skill ->
            if (executor == null) return say(
                "Start a session first, then say " + skill.name + " chalao.",
                "Pehle session start karo, phir bolo " + skill.name + " chalao.",
                "Pahile session start kari, phir boli " + skill.name + " chalao.")
            val r = Phase2Store.runSkill(context, skill)
            return if (r.optBoolean("ok")) say(
                "Running skill: " + skill.name + ". I will confirm before anything risky.",
                "Skill chala raha hoon: " + skill.name + ". Risky step se pehle confirm karunga.",
                "Skill chala rahal bani: " + skill.name + ". Current screen par risky step se pahile confirm karab.")
            else say(r.optString("error", "Could not run that skill."),
                r.optString("error", "Skill nahi chal payi."),
                r.optString("error", "Skill na chal paile."))
        }
        if (Phase2.parseSchedule(text) != null) {
            val (schedule, error) = Phase2Store.createSchedule(context, text)
            return if (schedule != null) say(
                "Scheduled: " + schedule.label() +
                    if (schedule.exact) "."
                    else ". Android may run it a few minutes late; allow exact alarms in Settings for on-time runs.",
                "Schedule ho gaya: " + schedule.label() +
                    if (schedule.exact) "."
                    else ". Android kuch minute late kar sakta hai; exact alarm allow karne se time par chalega.",
                "Schedule ho gaile: " + schedule.label() + ".")
            else say(error, error, error)
        }
        if (TaskPlan.isRepeatPhrase(text)) {
            val last = Store.lastTaskGoal(context)
            if (last != null && executor != null) {
                val r = runCatching { executor!!(JSONObject()
                    .put("action", "complex_task").put("goal", last)) }
                    .getOrNull()
                if (r?.optBoolean("ok") == true) return say(
                    "Repeating: $last", "Phir se karta hoon: $last",
                    "Phir se karat bani: $last")
            }
            return say("No successful task to repeat yet.",
                "Abhi koi successful task repeat karne ko nahi hai.",
                "Abhi koi successful task repeat kare ke nahi ba.")
        }
        if (TaskPlan.isComplexGoal(text) && executor != null &&
            GeminiKeyStore.hasKey(context)) {
            val r = runCatching { executor!!(JSONObject()
                .put("action", "complex_task").put("goal", text)) }
                .getOrNull()
            if (r?.optBoolean("ok") == true) return say(
                "On it. I will plan it step by step and confirm before anything risky.",
                "Kar raha hoon. Step by step plan karke karunga, risky step se pehle confirm karunga.",
                "Karat bani. Step by step plan karke karab, risky step se pahile confirm karab.")
            val err = r?.optString("error").orEmpty()
            if (err.isNotEmpty()) return say(err, err, err)
        }
        // Teach mode: local step-by-step guides.
        val normalized = Logic.normalizeVoice(text)
        if (Teach.isTeachRequest(text)) {
            val guide = Teach.find(text)
            if (guide != null) {
                if (normalized.contains("show me") ||
                    normalized.contains("dikhao")) {
                    main.post { screenOpener?.invoke(guide.screen) }
                }
                val reply = Teach.render(guide, lang)
                speak(context, reply)
                return reply
            }
            return say("I do not have a guide for that yet. Ask Gemini Live and it will walk you through it.",
                "Iske liye mere paas guide nahi hai. Gemini Live se poochho, wo step by step samjha dega.",
                "Ekra khatir hamra paas guide nahi ba. Gemini Live se poochhi, u step by step samjha di.")
        }
        val previousReply = lastReply
        val reply = when (val intent = Logic.parseVoice(text)) {
            is Logic.VoiceIntent.Reply -> intent.reply
            Logic.VoiceIntent.Repeat ->
                previousReply.ifEmpty { "Abhi kuch bola hi nahi" }
            Logic.VoiceIntent.Time ->
                "Abhi " + SimpleDateFormat("h:mm a", Locale.ENGLISH)
                    .format(Date()) + " baje hain"
            Logic.VoiceIntent.Date ->
                "Aaj " + SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH)
                    .format(Date()) + " hai"
            is Logic.VoiceIntent.Battery -> {
                val i = context.registerReceiver(
                    null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val pct = if (level < 0) -1 else Math.round(level * 100f / scale)
                if (pct < 0) "Battery pata nahi chal rahi"
                else "Battery $pct percent hai"
            }
            is Logic.VoiceIntent.Command -> {
                val exec = executor
                if (exec == null) {
                    LanguageDetector.reply(lang,
                        "Start a session first, then ask again.",
                        "Pehle session start karo, phir dobara bolo.",
                        "Pahile session start kari, phir dobara boli.")
                } else {
                    val result = runCatching { exec(intent.command) }
                        .getOrElse { JSONObject().put("ok", false)
                            .put("error", it.message ?: "error") }
                    if (result.optBoolean("ok")) intent.doneReply
                    else {
                        // Honest failure; nothing is queued anywhere.
                        LanguageDetector.reply(lang,
                            "That did not work here. Try Gemini Live, or say it another way.",
                            "Ye yahan nahi ho paya. Gemini Live try karo, ya dusre tareeke se bolo.",
                            "Ii yahan na ho paile. Gemini Live try kari, ya dusra tareeka se boli.")
                    }
                }
            }
            is Logic.VoiceIntent.Unknown ->
                LanguageDetector.reply(lang, intent.replyEn,
                    intent.replyHi, intent.replyBh)
        }
        speak(context, reply)
        return reply
    }

    fun stateJson(): JSONObject = JSONObject()
        .put("voice_listening", listening)
        .put("voice_speaking", speaking)
        .put("mic_muted", muted)
        .put("voice_partial", partial)
        .put("voice_last", lastTranscript)
        .put("voice_reply", lastReply)
        .put("voice_error", lastError)
}
