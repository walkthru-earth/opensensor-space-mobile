package space.opensensor.uitest

import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import kotlin.test.assertTrue

/** How one phone shows a page. 320 by 568 dp with text at 200 percent is the smallest phone at the largest text of Android. */
data class Phone(val arabic: Boolean = false, val font: Float = 1f, val width: Int = 320, val height: Int = 568) {
    override fun toString() = "$width by $height dp, font $font, ${if (arabic) "Arabic" else "English"}"
}

/** Small phones, each language at normal and at the largest text. */
val SmallPhones: List<Phone> = listOf(false, true).flatMap { arabic -> listOf(1f, 2f).map { Phone(arabic, it) } }

/** Phones on their side with the largest text, where the cards stand in the middle of a low window. */
val SidePhones: List<Phone> = listOf(false, true).flatMap { arabic -> listOf(800 to 360, 915 to 412).map { (w, h) -> Phone(arabic, font = 2f, width = w, height = h) } }

/** One page in a real window of Robolectric, which needs `GraphicsMode.NATIVE`. Every size is in px, and one dp is two of them. */
class PhonePage(private val phone: Phone, content: @Composable () -> Unit) : AutoCloseable {
    private val controller = run {
        RuntimeEnvironment.setQualifiers("${if (phone.arabic) "ar-rEG" else "en-rUS"}-w${phone.width}dp-h${phone.height}dp-xhdpi")
        RuntimeEnvironment.setFontScale(phone.font)
        // A frame every 16 ms of the time that [settle] lets pass. Else the clock runs on with every frame, and a
        // page with a progress ring never rests.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        // No title bar of the window, as in the app, so the page starts where the window does.
        Robolectric.buildActivity(ComponentActivity::class.java).apply { get().setTheme(android.R.style.Theme_Material_Light_NoActionBar) }.setup()
    }

    val activity: ComponentActivity get() = controller.get()

    /** The window of the page. */
    val decor: View = controller.get().window.decorView

    /** The window of an open sheet or dialog, which is one of its own on Android. */
    val sheet: View? get() = WindowInspector.getGlobalWindowViews().firstOrNull { it !== decor && it.isAttachedToWindow }

    init {
        val activity = controller.get()
        activity.enableEdgeToEdge()
        // The test activity has Arabic words but not their direction, which the app sets from its manifest.
        val direction = if (phone.arabic) LayoutDirection.Rtl else LayoutDirection.Ltr
        decor.compositionContext = decor.createLifecycleAwareWindowRecomposer(Dispatchers.Main + OwnFrames, activity.lifecycle)
        activity.setContent { CompositionLocalProvider(LocalLayoutDirection provides direction, content = content) }
        settle()
    }

    val width: Int get() = phone.width * PX
    val height: Int get() = phone.height * PX

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    fun nodes(merged: Boolean = false, window: View = decor): List<SemanticsNode> = checkNotNull(root(window)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = merged)

    fun tagged(tag: String): SemanticsNode = nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    /** Lets [ms] pass frame by frame and lays every window out after each, as a phone does. Robolectric skips that for most frames. */
    fun settle(ms: Long = 500) = repeat((ms / FRAME_MS).toInt().coerceAtLeast(1)) {
        // A write outside a composition is told to the page here, since Compose starts to do so once for a whole run.
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))
        WindowInspector.getGlobalWindowViews().forEach { root(it)?.measureAndLayoutForTest() }
    }

    /** A finger down and up at [at], through the window as a person does it. */
    fun tap(at: Offset) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
            decor.dispatchTouchEvent(event)
            event.recycle()
            settle(50)
        }
        settle()
    }

    /** Opens a keyboard [dp] high over the end of [window], as an edge to edge window hears of it. */
    fun keyboard(dp: Int, window: View = decor) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, dp * PX))
            .setVisible(WindowInsetsCompat.Type.ime(), dp > 0)
            .build()
        ViewCompat.dispatchApplyWindowInsets(window, insets)
        settle()
    }

    private var keyboardTop = height

    /**
     * Taps [field], opens a keyboard of [dp] and fails when the field is then not whole above it. [end] is where the room
     * for the field ends with the keyboard open, for a page with a solid bar above the keyboard.
     */
    fun assertFieldAboveKeyboard(field: SemanticsNode, dp: Int = 260, end: () -> Float = { keyboardTop.toFloat() }) {
        tap(field.boundsInRoot.center)
        keyboard(dp)
        keyboardTop = height - dp * PX
        assertSeen(nodes().single { it.config.contains(SemanticsActions.SetText) && it.config.getOrNull(SemanticsProperties.Focused) == true }, end())
    }

    /** Fails when a part of [node] is not seen above [end], or above the keyboard. */
    fun assertSeen(node: SemanticsNode, end: Float = keyboardTop.toFloat()) {
        val seen = node.boundsInRoot
        assertTrue(seen.height >= node.size.height - 1 && seen.bottom <= minOf(end, keyboardTop.toFloat()), "$phone, of a control of ${node.size} only $seen is seen, the room ends at $end and the keyboard starts at $keyboardTop")
    }

    /** Scrolls the page down by [px] and says whether it moved. */
    fun scroll(px: Float): Boolean {
        val list = nodes().filter { it.config.contains(SemanticsActions.ScrollBy) && it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            .maxByOrNull { it.size.height } ?: return false
        // The places rather than the scroll position, since a large top bar takes the first part of a scroll for itself.
        val places = { nodes().map { it.id to it.positionInRoot } }
        val before = places()
        list.config[SemanticsActions.ScrollBy].action?.invoke(0f, px)
        settle()
        return places() != before
    }

    fun scrollToEnd() {
        var left = 200
        while (scroll(height / 2f) && left-- > 0) Unit
    }

    /**
     * What runs over an edge in the part of the page on screen. A text that is cut at the side, one that is wider or
     * taller than its own place, and one that ends in an ellipsis. What scrolls sideways may leave the page.
     */
    fun cutTexts(): List<String> = nodes().mapNotNull { node ->
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        val layout = layouts.firstOrNull() ?: return@mapNotNull null
        if (generateSequence(node.parent) { it.parent }.any { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) }) return@mapNotNull null
        val text = layout.layoutInput.text.text
        if (text.isBlank()) return@mapNotNull null
        val place = Rect(node.positionInRoot, Offset(node.positionInRoot.x + node.size.width, node.positionInRoot.y + node.size.height))
        val seen = node.boundsInRoot
        val onScreen = place.top < height && place.bottom > 0
        val problem = when {
            !onScreen -> null
            place.left < -1 || place.right > width + 1 -> "leaves the page"
            seen.width > 0 && seen.width < place.width - 1 -> "is cut at the side"
            // Not the width flag, which is also set for a line that fits.
            layout.didOverflowHeight -> "is cut below"
            (0 until layout.lineCount).any { layout.isLineEllipsized(it) } -> "ends in an ellipsis"
            node.size.width == 0 || node.size.height == 0 -> "has no room"
            else -> null
        }
        problem?.let { "'${text.take(50)}' $it at $place" }
    }

    /** [cutTexts] from the top of the page to its end. */
    fun cutTextsOfThePage(): Set<String> {
        val out = linkedSetOf<String>()
        var left = 100
        do out += cutTexts().map { it.substringBefore(" at ") } while (scroll(height / 2f) && left-- > 0)
        return out
    }

    /**
     * Frames straight from Android. The frame dispatcher of Compose lives as long as the process, and a test before this one
     * can leave it waiting for a frame that Robolectric threw away, after which it never asks for another.
     */
    private object OwnFrames : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = suspendCancellableCoroutine { waiting ->
            val callback = Choreographer.FrameCallback { now -> waiting.resumeWith(runCatching { onFrame(now) }) }
            Choreographer.getInstance().postFrameCallback(callback)
            waiting.invokeOnCancellation { Choreographer.getInstance().removeFrameCallback(callback) }
        }
    }

    override fun close() {
        controller.pause().stop().destroy()
        settle(50)
    }

    companion object {
        private const val PX = 2
        private const val FRAME_MS = 16L
    }
}
