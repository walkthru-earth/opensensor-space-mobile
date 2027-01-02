package space.opensensor.device

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The optional fields about the place are folded while empty, and never while something in them can become public. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SiteFoldTest {
    private val empty = DeviceConfigUiState(DeviceConfigSnapshot(connection = ConnectionState.Ready(247)), site = DeviceSiteState(supported = true))

    @Test
    fun theyStandOpenBeforeAYesToUpload() {
        assertFalse(empty.siteStaysOpen)
        assertTrue(empty.copy(site = empty.site.copy(stored = ThingSite(title = "Roof"))).siteStaysOpen)
        assertTrue(empty.copy(site = empty.site.copy(draft = ThingSite(description = "North side"))).siteStaysOpen)
        assertTrue(empty.copy(pointer = DeviceConfigPointer.Site(SiteField.PROVIDER, reached = false)).siteStaysOpen, "the owner is sent to a field")
        assertTrue(empty.copy(site = empty.site.copy(result = DeviceSiteResult.READ_FAILED)).siteStaysOpen)
        val target = UploadTarget(on = false, complete = true, gen = 1, kind = UploadKind.S3, endpoint = "https://s3.example.org")
        assertTrue(empty.copy(upload = DeviceUploadState(supported = true, stored = target)).siteStaysOpen)
    }

    private fun List<SemanticsNode>.says(text: String) = any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

    @Test
    fun aTapOpensAndClosesThem() = PhonePage(Phone(height = 1_600)) { OpenSensorTheme { Column { DeviceLocationCard(empty, onAction = {}) } } }.use { page ->
        fun title(merged: Boolean) = page.nodes(merged).first { node -> "About this place" in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        fun fold() = title(merged = true)
        fun state() = fold().config[SemanticsProperties.StateDescription]
        assertEquals("Collapsed", state())
        assertFalse(page.nodes().says("Organisation"))
        assertTrue(fold().boundsInRoot.width > page.width / 2f, "the whole line, not the arrow alone")
        page.tap(title(merged = false).boundsInRoot.center)
        assertTrue(page.nodes().says("Organisation"))
        assertEquals("Expanded", state())
        // The info button stands in the middle and keeps its own tap, so this one goes to the arrow at the end.
        page.tap(fold().boundsInRoot.centerRight.let { Offset(it.x - 12f, it.y) })
        assertFalse(page.nodes().says("Organisation"))
        assertEquals("Collapsed", state())
    }
}
