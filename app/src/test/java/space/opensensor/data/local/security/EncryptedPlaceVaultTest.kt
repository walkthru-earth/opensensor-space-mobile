package space.opensensor.data.local.security

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyStoreException
import javax.crypto.AEADBadTagException

private const val THING = "123e4567-e89b-12d3-a456-426614174000"
private const val OTHER = "123e4567-e89b-12d3-a456-426614174001"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class EncryptedPlaceVaultTest {
    private val context = RuntimeEnvironment.getApplication()
    private val folder = File(context.noBackupFilesDir, EncryptedPlaceVault.FOLDER)
    private var failure: Exception? = null
    private val vault = EncryptedPlaceVault(folder, Dispatchers.Unconfined, { it.reversed() }, { stored -> failure?.let { throw it } ?: stored.reversed() })

    @Test
    fun eachSensorHasItsOwnText() = runTest {
        assertNull(vault.read(THING))
        vault.remove(THING)
        vault.write(THING, "1 first")
        vault.write(OTHER, "1 second")
        vault.write(THING, "1 third")
        assertEquals("1 third", vault.read(THING))
        vault.remove(THING)
        assertNull(vault.read(THING))
        assertEquals("1 second", vault.read(OTHER))
    }

    /** The folder is the one Android leaves out of each backup and transfer, and no include of the rules names it. */
    @Test
    fun nothingOfItIsInABackupOrReadableInAFile() = runTest {
        vault.write(THING, "1 first")
        val files = context.dataDir.walk().filter(File::isFile).toList()
        val own = files.single { "tsrif" in it.readText() }
        assertTrue(own.startsWith(context.noBackupFilesDir))
        assertFalse(own.startsWith(context.filesDir))
        assertTrue(files.none { file -> listOf("1 first", THING).any { it in file.readText() || it in file.path } })
    }

    @Test
    fun aTextThatIsLostForGoodCountsAsNoneAndAFailureThatCanPassDoesNot() = runTest {
        vault.write(THING, "1 first")
        for (dead in listOf(AEADBadTagException(), IllegalArgumentException(KeystoreText.MALFORMED))) {
            failure = dead
            assertNull(vault.read(THING))
        }
        failure = KeyStoreException("busy")
        assertEquals(failure, runCatching { vault.read(THING) }.exceptionOrNull())
        failure = null
        assertEquals("1 first", vault.read(THING))
    }
}
