package inc.`fun`.joyride

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure, unit-tested planning logic for shade / quick-settings system
 * controls (volume, brightness, tiles, notification dismiss).
 *
 * No Android APIs and no device coordinates: every target is derived from
 * real accessibility node metadata (text, content description, class,
 * view id, bounds, range info) supplied by the caller.
 */
internal object SystemControl {

    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = max(0, right - left)
        val height get() = max(0, bottom - top)
        val centerX get() = (left + right) / 2
        val centerY get() = (top + bottom) / 2
        val isEmpty get() = width <= 0 || height <= 0
    }

    /** Snapshot of one accessibility node, decoupled from Android types. */
    data class NodeSnap(
        val text: String = "",
        val desc: String = "",
        val className: String = "",
        val viewId: String = "",
        val bounds: Bounds = Bounds(0, 0, 0, 0),
        val clickable: Boolean = false,
        val checkable: Boolean = false,
        val checked: Boolean = false,
        val enabled: Boolean = true,
        val visible: Boolean = true,
        val rangeValue: Float? = null,
        val rangeMin: Float = 0f,
        val rangeMax: Float = 1f,
        val dismissable: Boolean = false,
        val stateDesc: String = "",
    ) {
        val label get() = (text.ifBlank { desc }).trim()
        val isSlider get() = rangeValue != null ||
            className.contains("SeekBar", ignoreCase = true) ||
            className.contains("Slider", ignoreCase = true)
    }

    enum class ScreenKind { SHADE, QUICK_SETTINGS, SETTINGS, DIALOG, APP, UNKNOWN }

    /**
     * Classify the current screen from package + node metadata so the
     * planner can tell the notification shade and quick settings apart
     * from system Settings, app settings and dialogs. Capability-based:
     * works on AOSP and Samsung One UI ids/labels alike.
     */
    fun screenKind(pkg: String, nodes: List<NodeSnap>): ScreenKind {
        val ids = nodes.joinToString(" ") { it.viewId.lowercase() }
        val labels = nodes.joinToString(" ") { it.label.lowercase() }
        if (pkg == "com.android.settings" || pkg.endsWith(".settings")) {
            return ScreenKind.SETTINGS
        }
        if (pkg == "com.android.systemui") {
            val qs = listOf("qs_", "quick_settings", "quicksettings", "tile",
                "brightness", "volume_seekbar", "slider").any { ids.contains(it) } ||
                (nodes.any { it.isSlider } && labels.contains("brightness")) ||
                // One UI QS: vertical pill sliders + icon-only round tiles,
                // often with no useful ids/labels at all.
                nodes.count { isVerticalPill(it) } >= 1 ||
                nodes.count { it.clickable && it.visible &&
                    it.bounds.width in 80..420 &&
                    kotlin.math.abs(it.bounds.width - it.bounds.height) <
                        it.bounds.width / 3 } >= 6
            val shade = listOf("notification", "notif").any { ids.contains(it) } ||
                labels.contains("notifications")
            return when {
                qs && shade -> ScreenKind.QUICK_SETTINGS
                qs -> ScreenKind.QUICK_SETTINGS
                shade -> ScreenKind.SHADE
                nodes.any { it.isSlider } -> ScreenKind.QUICK_SETTINGS
                else -> ScreenKind.DIALOG
            }
        }
        if (pkg.isBlank()) return ScreenKind.UNKNOWN
        return ScreenKind.APP
    }

    /** True when [kind] already shows shade/QS controls (no Settings needed). */
    fun isPanel(kind: ScreenKind): Boolean =
        kind == ScreenKind.SHADE || kind == ScreenKind.QUICK_SETTINGS

    private val tileSynonyms = mapOf(
        "wifi" to listOf("wi-fi", "wifi", "wi fi", "wlan"),
        "bluetooth" to listOf("bluetooth"),
        "airplane" to listOf("airplane", "flight mode", "aeroplane"),
        "mobile_data" to listOf("mobile data", "data roaming", "cellular data"),
        "hotspot" to listOf("hotspot", "tethering", "mobile hotspot"),
        "torch" to listOf("torch", "flashlight"),
        "location" to listOf("location", "gps"),
        "nfc" to listOf("nfc"),
        "rotation" to listOf("auto rotate", "rotation", "portrait", "landscape"),
        "dnd" to listOf("do not disturb", "dnd"),
        "sound" to listOf("sound", "vibrate", "mute"),
    )

    fun tileNames(tile: String): List<String> =
        tileSynonyms[tile.lowercase()] ?: listOf(tile.lowercase().replace('_', ' '))

    /** Score a node as the quick-settings tile for [tile]; 0 = not it. */
    fun tileScore(node: NodeSnap, tile: String): Int {
        if (!node.visible || node.bounds.isEmpty) return 0
        val label = (node.label + " " + node.stateDesc).trim().lowercase()
        val id = node.viewId.lowercase()
        val idTokens = id.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        var score = 0
        for (name in tileNames(tile)) {
            if (label == name) score = max(score, 100)
            else if (label.startsWith(name)) score = max(score, 85)
            else if (label.contains(name)) score = max(score, 70)
            val compact = name.replace("-", "").replace(" ", "")
            if (id.contains(name.replace("-", "").replace(" ", "_")) ||
                id.contains(compact) || compact in idTokens)
                score = max(score, 60)
        }
        // One UI icon tiles: view-id tokens like wifi_tile / bt_tile.
        val idAliases = mapOf("wifi" to listOf("wifi", "wlan"),
            "bluetooth" to listOf("bluetooth", "bt"),
            "airplane" to listOf("airplane", "flight"),
            "torch" to listOf("torch", "flashlight"),
            "mobile_data" to listOf("mobiledata", "data"),
            "hotspot" to listOf("hotspot", "tether"),
            "dnd" to listOf("dnd", "zen"),
            "rotation" to listOf("rotation", "rotate"),
            "location" to listOf("location", "gps"),
            "nfc" to listOf("nfc"))
        if ((idAliases[tile.lowercase()] ?: emptyList()).any { it in idTokens })
            score = max(score, 65)
        if (score == 0) return 0
        if (node.clickable) score += 10
        if (node.checkable) score += 10
        if (!node.enabled) score -= 30
        // A settings list row also matches by label; tiles live in System UI
        // and are usually checkable/clickable squares. Caller restricts the
        // search to the panel, scoring only ranks candidates.
        return score
    }

    /** Best tile candidate index, or -1. Ties break toward clickable. */
    fun bestTile(nodes: List<NodeSnap>, tile: String): Int {
        var best = -1
        var bestScore = 0
        nodes.forEachIndexed { i, node ->
            val s = tileScore(node, tile)
            if (s > bestScore) { bestScore = s; best = i }
        }
        return if (bestScore >= 60) best else -1
    }

    /**
     * Tile on/off state from checked flag or state words in the label
     * ("Wi-Fi, On", "Bluetooth Off"). Null when genuinely unknown.
     */
    fun tileState(node: NodeSnap): Boolean? {
        if (node.checkable) return node.checked
        val label = (node.label + " " + node.stateDesc).trim().lowercase()
        val tail = label.substringAfterLast(',').trim()
            .ifBlank { label.substringAfterLast(' ').trim() }
        return when (tail) {
            "on", "connected", "enabled" -> true
            "off", "disconnected", "disabled" -> false
            else -> when {
                label.endsWith(" on") -> true
                label.endsWith(" off") -> false
                else -> null
            }
        }
    }

    /** One UI vertical pill slider: tall rounded bar, often no range/text. */
    fun isVerticalPill(node: NodeSnap): Boolean {
        val b = node.bounds
        return node.visible && !b.isEmpty && b.height >= b.width * 2 &&
            b.height >= 120 && b.width in 50..450
    }

    fun isVertical(bounds: Bounds): Boolean = bounds.height > bounds.width

    /** Score a node as the [which] slider ("volume" | "brightness" | "top"). */
    fun sliderScore(node: NodeSnap, which: String): Int {
        if (!node.visible || node.bounds.isEmpty) return 0
        val pill = isVerticalPill(node)
        if (!node.isSlider && !pill) return 0
        // Reject square lookalikes unless they carry real range info.
        if (!pill && node.bounds.width < node.bounds.height &&
            node.rangeValue == null) return 0
        val label = (node.label + " " + node.stateDesc).lowercase()
        val id = node.viewId.lowercase()
        var score = if (pill && !node.isSlider) 30 else 40
        when (which.lowercase()) {
            "brightness" -> {
                if (label.contains("brightness") || id.contains("brightness")) score += 60
                if (label.contains("volume") || id.contains("volume") ||
                    label.contains("media") || id.contains("media")) score -= 60
            }
            "volume" -> {
                if (label.contains("volume") || id.contains("volume") ||
                    label.contains("media") || id.contains("media") ||
                    label.contains("sound") || id.contains("sound")) score += 60
                if (label.contains("brightness") || id.contains("brightness")) score -= 60
            }
            else -> {
                if (label.contains("brightness") || label.contains("volume")) score += 20
            }
        }
        if (node.rangeValue != null) score += 10
        if (pill && node.clickable) score += 5
        if (!node.enabled) score -= 40
        return max(0, score)
    }

    fun bestSlider(nodes: List<NodeSnap>, which: String): Int {
        var best = -1
        var bestScore = 0
        nodes.forEachIndexed { i, node ->
            val s = sliderScore(node, which)
            val better = s > bestScore ||
                (which == "top" && s == bestScore && s > 0 && best >= 0 &&
                    node.bounds.top < nodes[best].bounds.top)
            if (better) { bestScore = s; best = i }
        }
        if (bestScore >= 40) return best
        // Unlabeled One UI pills: leftmost tall pill is volume, the next
        // is brightness (matches the One UI QS layout). Only trust this
        // when at least the expected pill exists in the top region.
        val pills = nodes.indices.filter { isVerticalPill(nodes[it]) }
            .sortedBy { nodes[it].bounds.left }
        if (pills.isEmpty()) return -1
        return when (which.lowercase()) {
            "volume", "top" -> pills.first()
            "brightness" -> pills.getOrNull(1) ?: -1
            else -> pills.first()
        }
    }

    /** Current slider fraction 0..1 from range info, null if unknown. */
    fun sliderFraction(node: NodeSnap): Float? {
        val value = node.rangeValue ?: return null
        val span = node.rangeMax - node.rangeMin
        if (span <= 0f) return null
        return ((value - node.rangeMin) / span).coerceIn(0f, 1f)
    }

    /**
     * X coordinate for [fraction] inside slider [bounds], inset from the
     * ends by [insetPx] so the gesture lands on the track, not past it.
     */
    fun sliderX(bounds: Bounds, fraction: Float, insetPx: Int): Int {
        val f = fraction.coerceIn(0f, 1f)
        val inset = min(max(0, insetPx), bounds.width / 4)
        val usable = max(1, bounds.width - inset * 2)
        return bounds.left + inset + (usable * f).toInt()
    }

    /** Y for [fraction] in a VERTICAL slider: up = increase. */
    fun sliderY(bounds: Bounds, fraction: Float, insetPx: Int): Int {
        val f = fraction.coerceIn(0f, 1f)
        val inset = min(max(0, insetPx), bounds.height / 4)
        val usable = max(1, bounds.height - inset * 2)
        return bounds.bottom - inset - (usable * f).toInt()
    }

    /** Guard decision: shade/QS allowed; password/permission/installer not. */
    fun systemUiAllowed(hasPanelControls: Boolean, hasPasswordField: Boolean,
                        blockedPackage: Boolean): Boolean =
        hasPanelControls && !hasPasswordField && !blockedPackage

    /** Target fraction for a direction/level request. */
    fun targetFraction(
        current: Float,
        direction: String?,
        levelPercent: Int?,
        amount: String?,
    ): Float {
        if (levelPercent != null) return levelPercent.coerceIn(0, 100) / 100f
        val delta = when (amount?.lowercase()) {
            "small", "thoda" -> 0.12f
            "half", "aadha", "aadhi" -> return 0.5f
            "full", "max" -> return if (direction == "left" || direction == "down") 0f else 1f
            else -> 0.25f
        }
        return when (direction?.lowercase()) {
            "left", "down", "kam", "decrease" -> (current - delta).coerceIn(0f, 1f)
            else -> (current + delta).coerceIn(0f, 1f)
        }
    }

    /** Element-match score for click-by-text with structural context. */
    fun elementScore(node: NodeSnap, wanted: String): Int {
        if (!node.visible || node.bounds.isEmpty) return 0
        val label = node.label.lowercase()
        val want = wanted.trim().lowercase()
        if (want.isEmpty() || label.isEmpty()) return 0
        var score = when {
            label == want -> 100
            label.startsWith(want) -> 80
            label.contains(want) -> 60
            want.contains(label) && label.length >= 3 -> 40
            else -> 0
        }
        if (score == 0) return 0
        if (node.clickable) score += 15
        if (node.checkable) score += 5
        if (!node.enabled) score -= 50
        return score
    }

    fun bestElement(nodes: List<NodeSnap>, wanted: String): Int {
        var best = -1
        var bestScore = 0
        nodes.forEachIndexed { i, node ->
            val s = elementScore(node, wanted)
            if (s > bestScore) { bestScore = s; best = i }
        }
        return if (bestScore >= 40) best else -1
    }

    /** Bounded retry policy: at most [maxAttempts], never destructive. */
    fun shouldRetry(attempt: Int, maxAttempts: Int, destructive: Boolean): Boolean =
        !destructive && attempt < max(1, maxAttempts)

    /** Verify a numeric level actually moved toward the target. */
    fun levelMoved(before: Int, after: Int, target: Int): Boolean =
        after == target || abs(after - target) < abs(before - target)

    /** Scale a point between screen sizes (rotation / density change). */
    fun scalePoint(x: Float, y: Float, fromW: Int, fromH: Int,
                   toW: Int, toH: Int): Pair<Float, Float> {
        if (fromW <= 0 || fromH <= 0 || toW <= 0 || toH <= 0) return x to y
        return (x * toW / fromW).coerceIn(0f, (toW - 1).toFloat()) to
            (y * toH / fromH).coerceIn(0f, (toH - 1).toFloat())
    }
}
