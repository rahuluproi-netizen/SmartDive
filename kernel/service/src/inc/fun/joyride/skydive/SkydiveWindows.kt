package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.app.KeyguardManager
import android.content.Intent
import android.os.PowerManager
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.accessibility.*
import android.view.inputmethod.EditorInfo
import inc.`fun`.joyride.ClaudeForeground
import inc.`fun`.joyride.Speed
import inc.`fun`.joyride.StartWidget

class SkydiveWindows : AccessibilityService() {
    companion object {
        var instance: SkydiveWindows? = null
            private set
    }
    override fun onServiceConnected() {
        inc.`fun`.joyride.CrashCapture.install(this)
        instance = this
        // Restore Joy if Android killed the previous process before the session could end.
        StartWidget.refresh(this)
        ClaudeForeground.notifyChanged()
    }
    override fun onUnbind(intent: Intent): Boolean {
        dismissEndAlert()
        binding = null
        instance = null
        ClaudeForeground.active?.end()
        ClaudeForeground.notifyChanged()
        return super.onUnbind(intent)
    }
    override fun onInterrupt() { ClaudeForeground.active?.end() }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // Wake event-driven settle waits in the task engine.
        Speed.ScreenEvents.notifyChanged()
        val active = ClaudeForeground.active ?: return
        if (event.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) active.interruptInput()
        active.observe()
    }

    // The non-interactive pill outlives the foreground session.
    private var endAlert: View? = null

    internal fun dismissEndAlert() {
        val banner = endAlert ?: return
        endAlert = null
        if (banner.parent != null) getSystemService(WindowManager::class.java)?.removeViewImmediate(banner)
    }

    internal fun keepEndPill(pill: View, durationMs: Long) {
        dismissEndAlert()
        endAlert = pill
        pill.postDelayed({ if (endAlert === pill) dismissEndAlert() }, durationMs)
    }

    // Some editors offer an Android input connection without exposing a view tree.
    // A new input session retires old pictures, even for two fields in the same window.
    class Binding(val window: Int, val app: String) {
        fun matches(id: Int, pkg: String?, type: Int) =
            window == id && app.isNotBlank() && app == pkg &&
                type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT && !SkydiveEditor.sensitive(type)
    }
    private var binding: Binding? = null

    internal fun clearBinding() { binding = null }

    override fun onCreateInputMethod() = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            val active = ClaudeForeground.active ?: return
            val window = windows.firstOrNull { it.isFocused }
            binding = if (window != null && window.isActive && attribute.packageName != null)
                Binding(window.id, attribute.packageName) else null
            active.observe()
        }
        override fun onFinishInput() {
            super.onFinishInput()
            binding = null
            ClaudeForeground.active?.observe()
        }
    }

    data class Target(val id: Int, val app: String, val keyboard: Int?, val editor: AccessibilityNodeInfo?,
                      val input: Binding? = null)
    fun target(): Target? {
        if (instance !== this || getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked ||
            !getSystemService(PowerManager::class.java)!!.isInteractive) return null
        val all = windows
        val focused = all.firstOrNull { it.isFocused } ?: return null
        if (focused.displayId != 0) return null
        if (binding?.window != focused.id) binding = null
        val root = focused.root
        // A system window must identify itself through its tree, never a stale editor binding.
        if (focused.type != AccessibilityWindowInfo.TYPE_APPLICATION && root == null) return null
        val input = if (root == null) {
            val bound = binding ?: return null
            val ime = inputMethod ?: return null
            val info = ime.currentInputEditorInfo ?: return null
            if (!focused.isActive || !ime.currentInputStarted || ime.currentInputConnection == null ||
                !bound.matches(focused.id, info.packageName, info.inputType)) return null
            bound
        } else null
        val pkg = root?.packageName?.toString() ?: input?.app ?: return null
        if (pkg == packageName || !navigationAllowed(focused.type, pkg, root)) return null
        val field = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (field != null && (field.isPassword || SkydiveEditor.sensitive(field.inputType))) return null
        return Target(focused.id, pkg, all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.id,
            field?.takeIf { it.isEditable }, input)
    }
}

// Match specific panel contents because System UI also owns confirmation dialogs.
// Capability-based (v0.7): AOSP ids alone miss Samsung One UI shade/QS, which
// made every shade tap guard-blocked on Galaxy devices. A System UI window is
// a navigation panel when its tree actually contains panel controls: sliders,
// QS tiles, notification rows/scrollers, or brightness/volume controls.
// Password fields, permission dialogs and the installer stay blocked in
// target()/navigationAllowed regardless.
private val systemPanelIds = listOf(
    "notification_stack_scroller", "qs_panel", "quick_settings_panel",
    "volume_panel_expand_view_contents", "qs_container",
    "quick_settings_container", "notification_panel", "brightness_slider",
    "volume_seekbar", "qs_tile", "notification_row"
)

private fun AccessibilityNodeInfo.isNavigationPanel(): Boolean {
    if (systemPanelIds.any { findAccessibilityNodeInfosByViewId("com.android.systemui:id/$it").isNotEmpty() })
        return true

    // Walk a bounded slice of the tree looking for real panel controls.
    // Compose exposes VolumePanel on a virtual node that ID search can miss;
    // One UI uses its own ids/labels, so class + label checks matter most.
    val pending = ArrayDeque<AccessibilityNodeInfo>()
    pending.add(this)
    var verticalPills = 0
    var squareTiles = 0
    var remaining = 900
    while (pending.isNotEmpty() && remaining > 0) {
        val node = pending.removeFirst()
        remaining--
        val id = node.viewIdResourceName?.lowercase().orEmpty()
        val cls = node.className?.toString().orEmpty()
        val label = (node.text?.toString().orEmpty() + " " +
            node.contentDescription?.toString().orEmpty()).lowercase()
        if (id == "com.android.systemui:id/volumepanel") return true
        if (cls.contains("SeekBar", ignoreCase = true) ||
            cls.contains("Slider", ignoreCase = true)) return true
        if (listOf("qs_", "quick_settings", "notification", "brightness",
                "volume", "tile").any { id.contains(it) }) return true
        if (label.contains("brightness") &&
            (node.isClickable || node.rangeInfo != null)) return true
        // One UI QS geometry: vertical pill sliders + icon-only round
        // tiles, frequently with no ids/labels (Galaxy screenshot).
        val rect = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        val w = rect.width(); val h = rect.height()
        if (node.isVisibleToUser && h >= w * 2 && h >= 120 && w in 50..450)
            verticalPills++
        if (node.isVisibleToUser && node.isClickable && w in 80..420 &&
            kotlin.math.abs(w - h) < w / 3) squareTiles++
        if (verticalPills >= 1 && squareTiles >= 3) return true
        if (verticalPills >= 2) return true
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let(pending::addLast)
        }
    }
    return false
}

internal fun navigationAllowed(type: Int, pkg: String, root: AccessibilityNodeInfo?): Boolean {
    if (type != AccessibilityWindowInfo.TYPE_APPLICATION && type != AccessibilityWindowInfo.TYPE_SYSTEM) return false
    return when (pkg) {
        "com.android.systemui" -> root?.isNavigationPanel() == true
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller" -> false
        else -> type == AccessibilityWindowInfo.TYPE_APPLICATION
    }
}
