package space.opensensor.files

import androidx.compose.ui.test.ExperimentalTestApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.jetbrains.compose.resources.getString
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Files in a browser offers no export and claims no sync and no phone storage. */
@OptIn(ExperimentalTestApi::class)
class FilesWebTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    @AfterTest
    fun tearDown() = scope.cancel()

    private fun saysNothingOfThePhone(language: String, forbidden: List<String>) = renderTests {
        inLanguage(language) {
            for (level in DetailLevel.entries) {
                render {
                    val controller = archiveOf(scope, listOf(keptFile))
                    setContent { OpenSensorTheme { FilesScreen(controller, level, onOpenFileMetrics = { _, _ -> }) } }
                    awaitContent()
                    val shown = words()
                    assertTrue(getString(filesCopy.kept) in shown, shown)
                    assertEquals(emptyList(), forbidden.filter { shown.contains(it, ignoreCase = true) }, shown)
                }
            }
            for (reason in FailReason.entries) {
                render {
                    setContent { OpenSensorTheme { FileMetricsScreen(FileMetricsState.Failed(reason), DetailLevel.DEVELOPER, keptFile.name, RowsState.Idle, {}, {}) } }
                    awaitContent()
                    val shown = words()
                    assertEquals(emptyList(), forbidden.filter { shown.contains(it, ignoreCase = true) }, shown)
                }
            }
        }
    }

    @Test
    fun inEnglish() = saysNothingOfThePhone("en", listOf("phone", "sync", "share", "zip", "More"))

    @Test
    fun inArabic() = saysNothingOfThePhone("ar", listOf("موبايل", "مزامنة", "مشاركة", "المزيد"))

    @Test
    fun noFilesYetSaysWhereTheyComeFrom() = renderTests {
        for ((language, words) in listOf("en" to "Open files exported from the phone app.", "ar" to "افتح الملفات اللي اتصدّرت من تطبيق الموبايل.")) {
            inLanguage(language) {
                render {
                    val controller = archiveOf(scope, emptyList())
                    setContent { OpenSensorTheme { FilesScreen(controller, DetailLevel.SIMPLE, onOpenFileMetrics = { _, _ -> }) } }
                    awaitContent()
                    assertTrue(words in words(), words())
                }
            }
        }
    }
}
