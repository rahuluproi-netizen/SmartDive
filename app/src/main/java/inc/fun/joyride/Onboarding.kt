package inc.`fun`.joyride

import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * First-run onboarding logic (pure, unit-tested) plus the one network call
 * setup makes: validating the user's own free Gemini API key against
 * Google. The key is sent only as the x-goog-api-key header to Google,
 * never logged, never stored anywhere except Keystore-encrypted on device.
 */
internal object OnboardingLogic {
    enum class Step { WELCOME, API_KEY, PERMISSIONS, DONE }

    /** Where a launch should land. Returning users go straight home. */
    fun initialStep(setupDone: Boolean, hasKey: Boolean): Step = when {
        setupDone && hasKey -> Step.DONE
        hasKey -> Step.PERMISSIONS
        else -> Step.WELCOME
    }

    fun next(step: Step): Step = when (step) {
        Step.WELCOME -> Step.API_KEY
        Step.API_KEY -> Step.PERMISSIONS
        Step.PERMISSIONS -> Step.DONE
        Step.DONE -> Step.DONE
    }

    /** Step indicator text, e.g. "Step 2 of 3". Empty when done. */
    fun stepLabel(step: Step): String = when (step) {
        Step.WELCOME -> "Step 1 of 3"
        Step.API_KEY -> "Step 2 of 3"
        Step.PERMISSIONS -> "Step 3 of 3"
        Step.DONE -> ""
    }

    data class PermissionState(
        val accessibility: Boolean,
        val overlay: Boolean,
        val microphone: Boolean,
        val notifications: Boolean,
    ) {
        val grantedCount: Int
            get() = listOf(accessibility, overlay, microphone, notifications)
                .count { it }
        val allGranted: Boolean get() = grantedCount == 4
        /** Accessibility + microphone are the two a session cannot run without. */
        val essentialsGranted: Boolean get() = accessibility && microphone

        fun missingLabels(): List<String> = buildList {
            if (!accessibility) add("Accessibility")
            if (!overlay) add("Display over other apps")
            if (!microphone) add("Microphone")
            if (!notifications) add("Notifications")
        }

        /** Start stays available; the label says plainly what is missing. */
        fun startLabel(): String = when {
            allGranted -> "Start"
            essentialsGranted -> "Start anyway"
            else -> "Start anyway"
        }

        fun summary(): String = when {
            allGranted -> "All set. Everything Smart Dive needs is on."
            essentialsGranted ->
                "Ready to start. Still off: " + missingLabels().joinToString(", ") + "."
            else ->
                "Still needed: " + missingLabels().joinToString(", ") +
                    ". You can turn these on later in Settings."
        }
    }
}

/** Typed outcome of checking a Gemini API key with Google. */
internal object KeyValidation {
    enum class Kind { SUCCESS, INVALID_KEY, QUOTA, NETWORK, HTTP_ERROR, MALFORMED }

    data class Result(
        val kind: Kind,
        val message: String,
        val modelCount: Int = 0,
    ) {
        val ok: Boolean get() = kind == Kind.SUCCESS
    }

    /**
     * Parse the models-list response. Pure so it is unit-tested without
     * network. Never echoes the key or the raw body back to the user.
     */
    fun parseResponse(httpStatus: Int, body: String?): Result {
        if (httpStatus == 200) {
            val models = runCatching {
                JSONObject(body ?: "").optJSONArray("models")
            }.getOrNull() ?: return Result(Kind.MALFORMED,
                "Google replied, but the answer was not readable. Try again.")
            return Result(Kind.SUCCESS, "Key works.", models.length())
        }
        val errorText = runCatching {
            JSONObject(body ?: "").optJSONObject("error")
                ?.let { it.optString("status") + " " + it.optString("message") }
                ?: ""
        }.getOrDefault("")
        val lower = errorText.lowercase()
        return when {
            httpStatus == 429 || "quota" in lower ||
                "resource_exhausted" in lower ->
                Result(Kind.QUOTA,
                    "This key is out of free quota for now. Try again later, or make a new free key.")
            httpStatus == 400 || httpStatus == 401 || httpStatus == 403 ||
                "api key" in lower || "api_key" in lower ||
                "permission" in lower ->
                Result(Kind.INVALID_KEY,
                    "Google did not accept that key. Check you copied the whole key, then try again.")
            else -> Result(Kind.HTTP_ERROR,
                "Google returned an error (HTTP $httpStatus). Try again in a moment.")
        }
    }

    fun networkError(): Result = Result(Kind.NETWORK,
        "Could not reach Google. Check your internet connection and try again.")

    fun emptyKey(): Result = Result(Kind.INVALID_KEY,
        "Paste your Gemini API key first.")

    fun implausibleKey(): Result = Result(Kind.INVALID_KEY,
        "That does not look like a complete Gemini API key. Copy the whole key and try again.")
}

/** Real lightweight validation call. Bounded, typed, key never logged. */
internal object GeminiKeyValidator {
    private const val MODELS_URL =
        "https://generativelanguage.googleapis.com/v1beta/models"
    private const val TIMEOUT_MS = 8_000
    private const val MAX_BODY_BYTES = 256 * 1024

    fun validate(rawKey: String): KeyValidation.Result {
        val key = rawKey.trim()
        if (key.isEmpty()) return KeyValidation.emptyKey()
        if (!GeminiProtocol.KeyCrypto.looksLikeKey(key)) {
            return KeyValidation.implausibleKey()
        }
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(MODELS_URL).openConnection()
                as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("x-goog-api-key", key)
                setRequestProperty("User-Agent", "SmartDive/0.8.0-public")
                setRequestProperty("Accept", "application/json")
            }
            val status = connection.responseCode
            val stream: InputStream? =
                if (status in 200..299) connection.inputStream
                else connection.errorStream
            val body = stream?.use { readBounded(it) } ?: ""
            KeyValidation.parseResponse(status, body)
        } catch (e: Exception) {
            // Deliberately no logging of the exception message: it must
            // never carry the key or request details anywhere.
            KeyValidation.networkError()
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun readBounded(input: InputStream): String {
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > MAX_BODY_BYTES) break
            out.write(buffer, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
