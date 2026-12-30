package space.opensensor.data.background

import android.app.Application
import android.app.Notification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import space.opensensor.data.SyncProgress

/** The notification of a running sync shows no count before its file list is read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class SyncNotificationTextTest {
    private val notifications = SyncNotifications(RuntimeEnvironment.getApplication(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)

    private fun shown(progress: SyncProgress) = notifications.progress("Balcony", progress, stopIntent = null).extras

    @Test
    fun `the count waits for the file list`() {
        val listing = shown(SyncProgress(running = true))
        assertEquals("Balcony · preparing sync…", listing.getString(Notification.EXTRA_TITLE))
        assertEquals("Listing files on the sensor…", listing.getString(Notification.EXTRA_TEXT))
        assertTrue(listing.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))

        val known = shown(SyncProgress(running = true, filesTotal = 53, bytesTotal = 1_000))
        assertTrue(known.getString(Notification.EXTRA_TITLE).orEmpty().startsWith("Balcony · 0/53 files"))
        assertFalse(known.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
    }
}
