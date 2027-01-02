package space.opensensor.data.settings

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import space.opensensor.app.R
import space.opensensor.settings.SettingsKeys
import space.opensensor.settings.ThemeChoice
import java.io.File

/**
 * `res/xml/data_extraction_rules.xml` against the files the app really writes. A section with an
 * include lets only the included paths leave the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class BackupRulesTest {
    private val context = RuntimeEnvironment.getApplication()

    /** The folder a `domain` stands for. A domain not listed here fails the test, so it cannot hide a path. */
    private fun folder(domain: String?): File = when (domain) {
        "root" -> context.dataDir
        "file" -> context.filesDir
        "database" -> File(context.dataDir, "databases")
        "sharedpref" -> File(context.dataDir, "shared_prefs")
        else -> error("add the folder of the domain $domain")
    }

    /** What the includes of each section let out, whatever their domain. An include with no path is its whole folder. */
    private fun includes(): Map<String, List<File>> {
        val found = mutableMapOf<String, MutableList<File>>()
        var section = ""
        val xml = context.resources.getXml(R.xml.data_extraction_rules)
        while (xml.next() != XmlPullParser.END_DOCUMENT) {
            if (xml.eventType != XmlPullParser.START_TAG) continue
            when (xml.name) {
                "cloud-backup", "device-transfer" -> section = xml.name
                "include" -> {
                    val path = File(folder(xml.getAttributeValue(null, "domain")), xml.getAttributeValue(null, "path").orEmpty())
                    found.getOrPut(section) { mutableListOf() } += path.normalize()
                }
            }
        }
        return found
    }

    @Test
    fun theSettingsLeaveThePhone() = runBlocking {
        SettingsModule.provideSettingsRepository(context).setTheme(ThemeChoice.DARK)
        val written = context.filesDir.walk().filter(File::isFile).toList()
        val leaving = includes().mapValues { (_, paths) -> written.filter { file -> paths.any(file::startsWith) }.map { it.name } }
        val settingsOnly = listOf("settings.preferences_pb")
        assertEquals(mapOf("cloud-backup" to settingsOnly, "device-transfer" to settingsOnly), leaving)
    }

    @Test
    fun theListOfSensorsNearbyOfAnEarlierVersionGoes() {
        val old = File(context.filesDir, "${SettingsKeys.OLD_DISMISSED_DIR}/dismissed_setups.preferences_pb")
        old.parentFile!!.mkdirs()
        old.writeText("aa:bb")
        SettingsModule.provideSettingsRepository(context)
        assertFalse(old.exists())
    }
}
