package space.opensensor.shell

import org.jetbrains.compose.resources.getString
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** The page is no phone app, so its words name neither a phone nor an installed app. */
class DatabaseCopyWebTest {
    private fun names(language: String, forbidden: List<String>) = renderTests {
        inLanguage(language) {
            val words = with(databaseCopy) { listOf(fullTitle, fullBody, newerBody, otherTitle, otherBody, safe) }.map { getString(it) }
            assertEquals(emptyList(), words.filter { line -> forbidden.any { line.contains(it, ignoreCase = true) } })
        }
    }

    @Test
    fun inEnglish() = names("en", listOf("phone", "install", "sensor"))

    @Test
    fun inArabic() = names("ar", listOf("موبايل", "تثبيت", "حساس"))
}
