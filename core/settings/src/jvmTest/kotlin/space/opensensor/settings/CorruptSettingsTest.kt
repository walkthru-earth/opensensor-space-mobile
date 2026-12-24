package space.opensensor.settings

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the shared store of both phones reads when its file is damaged or missing. */
class CorruptSettingsTest {
    private fun withFile(block: suspend (File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("settings-corrupt").toFile()
        try {
            block(File(dir, SettingsKeys.RELATIVE_PATH))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aDamagedFileKeepsPublicSensorsOffUntilThePersonTurnsThemOn() = withFile { file ->
        file.parentFile.mkdirs()
        file.writeText("not a settings file")
        val repo = SettingsRepository(createSettingsDataStore(file.absolutePath))
        // The choice is lost with the file and may have been off, so it stays off.
        assertEquals(AppPrefs(showPublicSensors = false), repo.current())
        repo.setShowPublicSensors(true)
        assertTrue(repo.current().showPublicSensors)
    }

    @Test
    fun aFreshInstallKeepsTheDefault() = withFile { file ->
        assertEquals(AppPrefs(), SettingsRepository(createSettingsDataStore(file.absolutePath)).current())
    }
}
