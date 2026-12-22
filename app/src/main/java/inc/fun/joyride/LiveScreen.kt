package inc.`fun`.joyride

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Optional user-consented Live Screen: MediaProjection frames are captured
 * into a small on-device ring buffer as JPEGs with timestamps, screen
 * generation and change detection, and stream to Gemini Live (with the
 * user's own key) only while it is on. Consent is per session, as Android
 * requires; the token is used for exactly one VirtualDisplay.
 */
internal class LiveScreen(
    private val context: Context,
    private val generation: () -> Long,
    private val onStopped: (String) -> Unit,
) {
    data class Frame(
        val jpeg: ByteArray,
        val width: Int,
        val height: Int,
        val screenWidth: Int,
        val screenHeight: Int,
    )

    private val buffer = FrameRingBuffer<Frame>(8)
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    @Volatile var active = false
        private set
    @Volatile var lastError = ""
        private set
    @Volatile private var lastCaptureAt = 0L
    @Volatile private var lastEncodeAt = 0L
    @Volatile private var lastChangeAt = 0L
    @Volatile private var lastSampleHash = Long.MIN_VALUE
    @Volatile private var unchangedStreak = 0

    /**
     * Starts capture from a consent result. Caller must already be running
     * as a mediaProjection foreground service (Android 14+ requirement).
     */
    fun start(resultCode: Int, data: android.content.Intent): Boolean {
        stopInternal()
        return try {
            val manager = context.getSystemService(MediaProjectionManager::class.java)
                ?: throw IllegalStateException("MediaProjection unavailable")
            val mp = manager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("Screen capture consent was denied")
            projection = mp
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    val wasActive = active
                    stopInternal()
                    if (wasActive) onStopped("Live Screen stopped by Android")
                }
            }, Handler(context.mainLooper))
            val dm = context.resources.displayMetrics
            val scale = minOf(1f, 540f / max(1, dm.widthPixels))
            val width = max(1, (dm.widthPixels * scale).toInt())
            val height = max(1, (dm.heightPixels * scale).toInt())
            val imageReader = ImageReader.newInstance(
                width, height, PixelFormat.RGBA_8888, 2)
            reader = imageReader
            val handlerThread = HandlerThread("SmartDiveLive").apply { start() }
            thread = handlerThread
            val handler = Handler(handlerThread.looper)
            imageReader.setOnImageAvailableListener({ r ->
                val image = runCatching { r.acquireLatestImage() }.getOrNull()
                    ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    // Adaptive policy: fast while a task runs or the
                    // screen changes, slow when idle; unchanged frames
                    // are skipped before JPEG encode (heartbeat only).
                    val taskRunning = TaskEngine.isRunning()
                    val interval = Phase2.FramePolicy.intervalMs(
                        taskRunning, now - lastChangeAt, unchangedStreak)
                    if (now - lastCaptureAt < interval)
                        return@setOnImageAvailableListener
                    lastCaptureAt = now
                    val hash = sampleImageHash(image)
                    val changed = hash != lastSampleHash
                    if (changed) {
                        lastSampleHash = hash
                        lastChangeAt = now
                        unchangedStreak = 0
                    } else unchangedStreak++
                    if (!Phase2.FramePolicy.shouldEncode(now, lastEncodeAt,
                            changed, taskRunning, now - lastChangeAt,
                            unchangedStreak))
                        return@setOnImageAvailableListener
                    lastEncodeAt = now
                    val frame = imageToFrame(image, dm.widthPixels, dm.heightPixels)
                        ?: return@setOnImageAvailableListener
                    buffer.add(frame, now, generation(),
                        FrameRingBuffer.sampleHash(frame.jpeg))
                } catch (e: Exception) {
                    lastError = e.message ?: e.toString()
                } finally {
                    image.close()
                }
            }, handler)
            display = mp.createVirtualDisplay(
                "SmartDiveLive", width, height, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface, null, handler)
                ?: throw IllegalStateException("Could not create virtual display")
            active = true
            lastError = ""
            true
        } catch (e: Exception) {
            lastError = e.message ?: e.toString()
            stopInternal()
            false
        }
    }

    /** Cheap sampled hash of raw pixels, before any JPEG encode. */
    private fun sampleImageHash(image: Image): Long {
        val plane = image.planes.firstOrNull() ?: return 0
        val buf = plane.buffer.duplicate()
        val size = buf.remaining()
        if (size == 0) return 0
        var hash = 1469598103934665603L
        val step = maxOf(1, size / 2048)
        var i = 0
        while (i < size) {
            hash = (hash xor (buf.get(i).toLong() and 0xff)) *
                1099511628211L
            i += step
        }
        return hash xor size.toLong()
    }

    private fun imageToFrame(image: Image, screenWidth: Int, screenHeight: Int): Frame? {
        val plane = image.planes.firstOrNull() ?: return null
        val bufferBytes = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val bitmapWidth = image.width + if (pixelStride > 0) rowPadding / pixelStride else 0
        val bitmap = Bitmap.createBitmap(bitmapWidth, image.height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(bufferBytes)
        val cropped = if (bitmapWidth != image.width) {
            Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
                .also { bitmap.recycle() }
        } else bitmap
        val out = ByteArrayOutputStream()
        cropped.compress(Bitmap.CompressFormat.JPEG, 60, out)
        val frame = Frame(out.toByteArray(), cropped.width, cropped.height,
            screenWidth, screenHeight)
        cropped.recycle()
        return frame
    }

    fun latestJson(): JSONObject? {
        val entry = buffer.latest() ?: return null
        val frame = entry.value
        return JSONObject()
            .put("ok", true).put("action", "frame")
            .put("source", "live_screen")
            .put("format", "jpeg")
            .put("width", frame.width).put("height", frame.height)
            .put("screen_width", frame.screenWidth)
            .put("screen_height", frame.screenHeight)
            .put("frame_timestamp_ms", entry.timestampMs)
            .put("frame_age_ms", System.currentTimeMillis() - entry.timestampMs)
            .put("frame_generation", entry.generation)
            .put("frame_changed", entry.changed)
            .put("image_base64",
                Base64.encodeToString(frame.jpeg, Base64.NO_WRAP))
    }

    /** Latest frame for Gemini Live video streaming (jpeg, changed, ts). */
    fun latestFrame(): Triple<ByteArray, Boolean, Long>? {
        val entry = buffer.latest() ?: return null
        return Triple(entry.value.jpeg, entry.changed, entry.timestampMs)
    }

    fun statsJson(): JSONObject = JSONObject()
        .put("live_screen_active", active)
        .put("live_frames_buffered", buffer.size())
        .put("live_frames_total", buffer.totalFrames)
        .put("live_frames_changed", buffer.changedFrames)
        .put("live_screen_error", lastError)
        .put("live_frame_age_ms", buffer.latest()?.let {
            System.currentTimeMillis() - it.timestampMs } ?: -1)
        .put("live_frame_interval_ms", Phase2.FramePolicy.intervalMs(
            TaskEngine.isRunning(),
            System.currentTimeMillis() - lastChangeAt, unchangedStreak))

    fun stop() {
        val wasActive = active
        stopInternal()
        if (wasActive) onStopped("Live Screen stopped")
    }

    private fun stopInternal() {
        active = false
        runCatching { display?.release() }
        display = null
        runCatching { reader?.close() }
        reader = null
        runCatching { projection?.stop() }
        projection = null
        runCatching { thread?.quitSafely() }
        thread = null
        buffer.clear()
    }
}
