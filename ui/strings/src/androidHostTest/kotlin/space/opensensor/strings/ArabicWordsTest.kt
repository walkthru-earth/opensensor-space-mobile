package space.opensensor.strings

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One Arabic in the whole app, simple Egyptian with one word for each thing. A word that was replaced does
 * not come back. `ui/strings/owner-arabic.txt` names the few texts that keep one, as only the owner changes them.
 */
class ArabicWordsTest {
    @Test
    fun replacedWordsStayAway() {
        val owner = ownerKeys()
        val broken = texts().filter { it.key !in owner }.mapNotNull { text ->
            replacedIn(text.words).takeIf { it.isNotEmpty() }?.let { "${text.place} ${text.key} has ${it.joinToString()} = ${text.words}" }
        }
        assertTrue(broken.isEmpty(), "${broken.size} texts with replaced Arabic words\n${broken.joinToString("\n")}")
    }

    /** A key that is gone, or whose text is Egyptian by now, leaves the list. */
    @Test
    fun theOwnerListOnlyShrinks() {
        val formal = texts().filter { replacedIn(it.words).isNotEmpty() }.map { it.key }.toSet()
        assertEquals(emptySet(), ownerKeys() - formal, "take these out of ui/strings/owner-arabic.txt")
    }

    @Test
    fun theRuleCatchesEachWord() {
        listOf("أضف مستشعرك", "للمستشعرات", "على هاتفك", "حاول مجددًا", "تعذّر الحفظ", "جارٍ التحميل", "هذه الملفات", "لا يمكن", "الأجهزة القريبة", "القائمة العامة", "عبر Wi-Fi", "حذف الملفات", "مفعّل")
            .forEach { assertTrue(replacedIn(it).isNotEmpty(), it) }
        listOf("الحساس ده", "الموبايل", "محاولة تانية", "جاري التحميل", "الأجهزة المجاورة", "ما يمكنش", "القايمة العامة", "المتصل", "Wi-Fi")
            .forEach { assertEquals(emptyList(), replacedIn(it), it) }
    }

    private class Text(val place: String, val key: String, val words: String)

    private fun texts(): List<Text> {
        val catalogues = Catalogues.all().filter { it.parentFile.name == "values-ar" }.flatMap { file ->
            Catalogues.parse(file).map { (key, words) -> Text(Catalogues.relative(file), key.substringBefore('/'), words) }
        }
        val permissions = File(Catalogues.root, INFO_PLIST).readText()
        val reasons = REASON.findAll(permissions).map { Text(INFO_PLIST, it.groupValues[1], it.groupValues[2]) }.toList()
        // The web page shows these before the app and its catalogues are there.
        val page = WEB_PAGE.flatMap { name ->
            File(Catalogues.root, name).readLines().filter { line -> ARABIC.containsMatchIn(line) }.mapIndexed { i, line -> Text(name, "line $i", line.trim()) }
        }
        assertTrue(catalogues.size > 1_500 && reasons.size >= 4 && page.size >= 10, "${catalogues.size} ${reasons.size} ${page.size}")
        return catalogues + reasons + page
    }

    private fun ownerKeys(): Set<String> = File(Catalogues.root, "ui/strings/owner-arabic.txt").readLines()
        .map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()

    private fun replacedIn(text: String): List<String> {
        val plain = text.replace(MARKS, "")
        return REPLACED.filter { it.value.containsMatchIn(plain) }.keys.toList()
    }

    private companion object {
        const val INFO_PLIST = "ios/App/InfoPlist.xcstrings"
        val WEB_PAGE = listOf("index.html", "404.html", "start.js").map { "web/src/wasmJsMain/resources/$it" }
        val REASON = Regex(""""(NS\w+UsageDescription)"[\s\S]*?"ar"[\s\S]*?"value"\s*:\s*"([^"]+)"""")
        val ARABIC = Regex("[\u0621-\u064A]")

        /** Short vowels and doubling, which the same word has in one text and not in the other. */
        val MARKS = Regex("[\u064B-\u0652]")

        /** A word with what Arabic writes onto its front, and onto its end where [open]. */
        fun word(stem: String, open: Boolean = false) =
            Regex("(?<![\u0621-\u064A])[\u0648\u0641]?[\u0628\u0643\u0644]?(\u0627\u0644|\u0644)?($stem)" + if (open) "" else "(?![\u0621-\u064A])")

        /** The word that went, without its marks, and how it is found. `docs/screens.md` has the word for each thing. */
        val REPLACED: Map<String, Regex> = mapOf(
            "مستشعر" to word("مستشعر", open = true),
            "هاتف" to word("هاتف|هواتف", open = true),
            "الآن" to word("آن"),
            "مجددا" to word("مجددا"),
            "مرة أخرى" to word("مرة أخرى"),
            "تعذر" to word("تعذر|تعذرت|يتعذر"),
            "جار" to word("جار"),
            "هذا" to word("هذا|هذه|هذان|هؤلاء"),
            "الذي" to word("ذي|تي|ذين"),
            "يمكن" to word("يمكن|يمكنك|يمكنه"),
            "يوجد" to word("يوجد|توجد"),
            "ليس" to word("ليس|ليست"),
            "لم" to word("لم|لن"),
            "برنامج ثابت" to word("برنامج الثابت|برنامجه الثابت|برنامج ثابت"),
            "بطاقة" to word("بطاقة|بطاقته"),
            "الرمز الشريطي" to word("رمز الشريطي|شريطي"),
            "المزامنة الذكية" to word("مزامنة الذكية"),
            "الأجهزة القريبة" to word("أجهزة القريبة"),
            "ميغابايت" to word("ميغابايت|غيغابايت"),
            "الاقتران" to word("اقتران"),
            "القائمة" to word("قائمة|قوائم"),
            "الخرائط" to word("خرائط"),
            "عبر" to word("عبر"),
            "فقط" to word("فقط"),
            "أيضا" to word("أيضا"),
            "لكن" to word("لكن|لكنه|لكنها"),
            "ثم" to word("ثم"),
            "بلا" to Regex("(?<![\u0621-\u064A])[\u0648\u0641]?(بلا|دون)(?![\u0621-\u064A])"),
            "منذ" to word("منذ"),
            "أدنى" to word("أدنى"),
            "حذف" to word("حذف|احذف|يحذف|حذفت"),
            "مفعل" to word("مفعل|مفعلة|فعل|تفعيل"),
            "متوقف" to word("متوقف|متوقفة"),
            "إغلاق" to word("إغلاق|أغلق|مغلق|مغلقة"),
            "باسورد" to word("باسورد"),
        )
    }
}
