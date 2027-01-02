package space.opensensor.devices

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import space.opensensor.designsystem.MinTouchTarget
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * At the end of My devices, Collect from all and its info button stand clear of Scan, which floats over the
 * list (#146). The info button keeps its full touch target there. Rendered headless on the iOS simulator at
 * 100, 200 and 310 percent font, left to right and right to left, with a short and a long list, idle and
 * scanning. `ScanButtonTest` holds that the list goes on beside Scan.
 */
@OptIn(ExperimentalTestApi::class)
class ScanClearanceTest {
    private class Setup(val known: Int, val fontScale: Float, val direction: LayoutDirection, val scanning: Boolean) {
        override fun toString() = "$known known, font ${fontScale}x, $direction, scanning $scanning"
    }

    private val setups = listOf(2, 8).flatMap { known ->
        listOf(1f, 2f, 3.1f).flatMap { scale ->
            listOf(LayoutDirection.Ltr, LayoutDirection.Rtl).flatMap { direction ->
                listOf(false, true).map { Setup(known, scale, direction, it) }
            }
        }
    }

    private class PhoneWindow(override val containerSize: IntSize) : WindowInfo {
        override val isWindowFocused = true
    }

    private fun state(setup: Setup): DevicesUiState {
        val rows = (1..setup.known).map {
            DeviceRow(
                id = "AA:BB:CC:DD:EE:" + it.toString().padStart(2, '0'),
                name = "OS-$it",
                thing = null,
                rssi = null,
                bonded = true,
                known = true,
                wifi = null,
                lastSeenMs = null,
                archive = null,
            )
        }
        return DevicesUiState(list = DeviceList(known = rows, knownCount = rows.size), scanning = setup.scanning)
    }

    @Test
    fun scanNeverCoversCollectFromAll() {
        for (setup in setups) check(setup)
    }

    private fun ComposeUiTest.info(): Rect? =
        onAllNodes(hasContentDescription("More about Collect from all", substring = true))
            .fetchSemanticsNodes().firstOrNull()?.boundsInRoot

    private fun ComposeUiTest.scan(): Rect = onNode(hasTestTag(SCAN_BUTTON_TAG)).fetchSemanticsNode().boundsInRoot

    private fun check(setup: Setup) = runComposeUiTest {
        setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(
                // The window of the test is a wide one, where the cards stand in the middle with room beside them.
                LocalWindowInfo provides PhoneWindow(with(base) { IntSize(360.dp.roundToPx(), 640.dp.roundToPx()) }),
                LocalDensity provides Density(base.density, setup.fontScale),
                LocalLayoutDirection provides setup.direction,
            ) {
                MaterialTheme {
                    Box(Modifier.size(360.dp, 640.dp)) {
                        MyDevicesScreen(
                            state = state(setup),
                            level = DetailLevel.SIMPLE,
                            bluetooth = RuntimeAccess(AccessKind.BLUETOOTH),
                            platform = DevicesPlatform(collectInBackground = true),
                            onAction = {},
                        )
                    }
                }
            }
        }
        // Scrolled to the end. The progress row, the guide, the known header, the rows and Collect from all.
        waitForIdle()
        onNode(hasScrollToIndexAction()).performScrollToIndex(3 + setup.known)
        waitForIdle()
        val info = checkNotNull(info()) { "$setup: no info button at the end of the list" }
        val scan = scan()
        val minPx = with(density) { MinTouchTarget.toPx() }
        assertTrue(info.height >= minPx - 0.5f, "$setup: info button is ${info.height} px tall, less than $minPx")
        assertTrue(info.bottom <= scan.top, "$setup: info button ends at ${info.bottom} px, Scan starts at ${scan.top}")
    }
}
