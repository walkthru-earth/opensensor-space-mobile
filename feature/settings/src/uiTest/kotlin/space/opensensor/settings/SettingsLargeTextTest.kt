package space.opensensor.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.AccessStatus
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * At 3.1x text, the largest iOS size, on a 320 dp phone no word of Settings is split over two lines or
 * cut, in English and Arabic, with the lines for a failed save and a failed clear on the page.
 */
@OptIn(ExperimentalTestApi::class)
class SettingsLargeTextTest {
    private class Store : DataStore<Preferences> {
        var full = false
        val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(state.value).also { if (full) error("full") else state.value = it }
    }

    private class Storage : StorageControls {
        override suspend fun usage() = StorageUsage(sensorFilesBytes = 1240 * MB, historyCacheBytes = 340 * MB, mapCacheBytes = 120 * MB, temporaryBytes = 0)
        override suspend fun clearHistoryCache() = Unit
        override suspend fun clearMapCache() = error("full")
        override suspend fun archiveDays(): OldFilesRange? = null
        override suspend fun findOldFiles(dates: OldFilesChoice) = OldFilesPlan(files = 1203, bytes = 150 * MB, things = 1, dates = dates, skipped = 12, handle = "plan")
        override suspend fun removeOldFiles(plan: OldFilesPlan) = OldFilesResult(removed = 1200, bytes = plan.bytes, kept = 1, failed = 2, rebuildFailed = true, mayReturn = 3)
        override suspend fun removedFiles(): Int = 1200
        override suspend fun downloadRemovedAgain() = Unit
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val store = Store()
    private val controller = SettingsController(scope, SettingsRepository(store), Storage())

    @AfterTest
    fun tearDown() = scope.cancel()

    private suspend fun ComposeUiTest.show(language: String) {
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 3.1f),
                LocalLayoutDirection provides if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                OpenSensorTheme {
                    Box(Modifier.width(320.dp)) {
                        // Content rather than Screen, so the Help row shows with an address set.
                        SettingsContent(
                            controller, "1.0", UnitSystem.METRIC, { "{}" }, Modifier, PrivacyPolicy.Bundled, DetailLevel.entries,
                            { title, body, modifier -> InfoButton(InfoContent(title, body), modifier) },
                            LanguageControl.InApp(null) {},
                            mapOf(
                                AccessKind.BLUETOOTH to AccessStatus.RESTRICTED,
                                AccessKind.APPROX_LOCATION to AccessStatus.NOT_DETERMINED,
                                AccessKind.NOTIFICATIONS to AccessStatus.DENIED,
                                AccessKind.LOCAL_NETWORK to AccessStatus.GRANTED,
                            ),
                            {}, "help@example.org",
                        )
                    }
                }
            }
        }
        awaitContent()
    }

    /** Every text on screen, a dialog's too, breaks only between words and shows all of them. */
    private fun ComposeUiTest.assertWholeWords(where: String) {
        val nodes = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(nodes.size > 3, "$where has only ${nodes.size} texts")
        val broken = nodes.flatMap { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val text = node.config[SemanticsProperties.Text].joinToString()
            layouts.take(1).mapNotNull { layout ->
                val split = (0 until layout.lineCount - 1).map { layout.getLineEnd(it) }.filter { text[it - 1].isLetterOrDigit() && text[it].isLetterOrDigit() }
                val cut = layout.didOverflowHeight || (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
                if (split.isEmpty() && !cut) null else "'$text' split at $split, cut $cut"
            }
        }
        assertTrue(broken.isEmpty(), "$where\n${broken.joinToString("\n")}")
    }

    private fun everyRowKeepsItsWords(language: String, historyCache: String, removeOld: String, again: String) = renderTests {
        inLanguage(language) {
            render {
                show(language)
                assertTrue(onAllNodesWithText(historyCache).fetchSemanticsNodes().isNotEmpty(), "the page is not in $language")
                assertWholeWords("the page")

                controller.setOldFilesDates(OldFilesChoice.EveryDate)
                controller.findOldFiles()
                controller.clearMapCache()
                store.full = true
                controller.setUnitSystem(UnitSystem.IMPERIAL)
                awaitContent()
                assertWholeWords("found files, a failed clear and a failed save")

                onNodeWithContentDescription(removeOld).performSemanticsAction(SemanticsActions.OnClick)
                awaitContent()
                assertWholeWords("the question before a removal")
                controller.removeOldFiles()
                awaitContent()
                assertWholeWords("the result of a removal")
                onNodeWithContentDescription(again).performSemanticsAction(SemanticsActions.OnClick)
                awaitContent()
                assertWholeWords("the question before Download again")
            }
        }
    }

    private fun theLanguageDialogKeepsItsWords(language: String, row: String) = renderTests {
        inLanguage(language) {
            render {
                show(language)
                onNodeWithText(row).performSemanticsAction(SemanticsActions.OnClick)
                awaitContent()
                onNodeWithText("العربية").assertExists()
                assertWholeWords("the language dialog")
            }
        }
    }

    @Test
    fun theLanguageDialogKeepsItsWordsInEnglish() = theLanguageDialogKeepsItsWords("en", "Language")

    @Test
    fun theLanguageDialogKeepsItsWordsInArabic() = theLanguageDialogKeepsItsWords("ar", "اللغة")

    @Test
    fun noWordIsSplitInEnglish() = everyRowKeepsItsWords("en", "History cache", "Remove old format files", "Download again, Removed files")

    @Test
    fun noWordIsSplitInArabic() = everyRowKeepsItsWords("ar", AR_HISTORY, AR_REMOVE, AR_AGAIN)

    private companion object {
        const val MB = 1_048_576L
        const val AR_HISTORY = "ذاكرة السجل المؤقتة"
        const val AR_REMOVE = "حذف الملفات ذات التنسيق القديم"
        const val AR_AGAIN = "التنزيل مرة أخرى، ملفات محذوفة"
    }
}
