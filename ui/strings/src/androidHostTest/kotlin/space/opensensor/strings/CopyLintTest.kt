package space.opensensor.strings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The repository copy lint (docs/screens.md, Copy and the info affordance). Every user-facing
 * string in every Android `strings.xml` and Compose `strings.xml` follows the copy rules. No em or
 * en dashes, no semicolons (the Arabic semicolon included) and no colons in sentences. Every
 * language copy (`values-ar`) is linted like the English default. Format placeholders (`%1$s`) and clock-like
 * numbers are not sentence colons. Compose resources show a backslash literally, so an escaped
 * apostrophe there is a mistake.
 */
class CopyLintTest {
    @Test
    fun everyCatalogueIsFound() {
        val found = Catalogues.all().map(Catalogues::relative)
        val expected = listOf(
            "app/src/main/res/values/strings.xml",
            "feature/discover/src/commonMain/composeResources/values/strings.xml",
            "feature/history/src/commonMain/composeResources/values/strings.xml",
            "feature/settings/src/commonMain/composeResources/values/strings.xml",
            "ui/designsystem/src/commonMain/composeResources/values/strings.xml",
            "ui/map/src/commonMain/composeResources/values/strings.xml",
            "ui/strings/src/commonMain/composeResources/values/strings.xml",
        ).flatMap { listOf(it, it.replace("/values/", "/values-ar/")) }
        assertTrue(found.containsAll(expected), "catalogues found $found")
        // A catalogue that parses to nothing would pass the lint silently.
        val sizes = Catalogues.all().associate { Catalogues.relative(it) to Catalogues.parse(it).size }
        assertTrue(expected.all { (sizes[it] ?: 0) > 0 }, "empty catalogues in $sizes")
        assertTrue(sizes.getValue("feature/settings/src/commonMain/composeResources/values/strings.xml") > 20)
    }

    @Test
    fun noDashesSemicolonsOrSentenceColons() {
        val broken = Catalogues.all().flatMap { file ->
            val compose = Catalogues.isCompose(file)
            Catalogues.parse(file).filter { (_, text) -> violates(text, compose) }.map { (key, text) -> "${Catalogues.relative(file)} $key = $text" }
        }
        assertTrue(broken.isEmpty(), "copy rule violations\n${broken.joinToString("\n")}")
    }

    /**
     * Compose resources never unescape `%%`. The runtime only substitutes `%1$d` and `%1$s`, so a
     * doubled percent shows on screen as two. A literal percent is a single `%` there.
     */
    @Test
    fun composeResourcesHaveNoDoubledPercent() {
        val broken = Catalogues.all().filter(Catalogues::isCompose).flatMap { file ->
            Catalogues.parse(file).filter { (_, text) -> "%%" in text }.map { (key, text) -> "${Catalogues.relative(file)} $key = $text" }
        }
        assertTrue(broken.isEmpty(), "doubled percent shows literally in Compose\n${broken.joinToString("\n")}")
    }

    @Test
    fun theRuleCatchesEachMark() {
        listOf("A — B", "A – B", "A; B", "Note: B", "أ؛ ب").forEach { assertTrue(violates(it, compose = false), it) }
        assertTrue(violates("It\\'s", compose = true))
        listOf("Status %1\$s", "At 12:30", "It\\'s", "Wi-Fi · Connected").forEach { assertEquals(false, violates(it, compose = false), it) }
    }

    /**
     * One catalogue for shared copy (#305). A key name in more than one English catalogue is a second
     * copy of the same words. The ones left are listed in `ui/strings/repeated-keys.txt`, and the list may only
     * shrink. A new repeat fails, and so does a listed key that is no longer repeated, so the list
     * stays exact as copies move into `:ui:strings`.
     */
    @Test
    fun repeatedKeysOnlyShrink() {
        val owners = sortedMapOf<String, MutableSet<String>>()
        for (file in Catalogues.all().filter { it.parentFile.name == "values" }) {
            val module = Catalogues.relative(file).substringBefore("/src/")
            for (key in Catalogues.parse(file).keys) owners.getOrPut(key.substringBefore('/')) { sortedSetOf() } += module
        }
        val now = owners.filterValues { it.size > 1 }.map { (key, modules) -> "$key ${modules.joinToString(" ")}" }.toSet()
        val listed = java.io.File(Catalogues.root, "ui/strings/repeated-keys.txt").readText()
            .lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
        assertEquals(emptySet(), now - listed, "keys newly repeated across catalogues, keep one copy in :ui:strings")
        assertEquals(emptySet(), listed - now, "repeated-keys.txt lists keys that are no longer repeated, remove those lines")
    }

    /**
     * The same English words under more than one key are a second copy to correct (#305). The ones
     * left are listed in `ui/strings/repeated-values.txt`, one line per text with its owners as
     * `module/key`. The list may only shrink. A new repeat fails, and so does a listed line that no
     * longer matches.
     */
    @Test
    fun repeatedValuesOnlyShrink() {
        val owners = HashMap<String, MutableSet<String>>()
        for (file in Catalogues.all().filter { it.parentFile.name == "values" }) {
            val module = Catalogues.relative(file).substringBefore("/src/")
            for ((key, text) in Catalogues.parse(file)) owners.getOrPut(text.replace("\\'", "'")) { sortedSetOf() } += "$module/$key"
        }
        val now = owners.values.filter { it.size > 1 }.map { it.joinToString(" ") }.toSet()
        val listed = java.io.File(Catalogues.root, "ui/strings/repeated-values.txt").readText()
            .lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
        assertEquals(emptySet(), now - listed, "words newly repeated under another key, use the :ui:strings key")
        assertEquals(emptySet(), listed - now, "repeated-values.txt lists repeats that are gone, remove or update those lines")
    }

    /**
     * A key that `:ui:strings` owns and another catalogue still repeats says the same words there,
     * in every language, so the two apps never drift while the copy waits to move. Android escapes
     * an apostrophe with a backslash and Compose resources do not, so the shown text is compared.
     */
    @Test
    fun sharedKeysSayTheSameWhereRepeated() {
        val compared = mutableSetOf<String>()
        val drift = listOf("values", "values-ar").flatMap { folder ->
            val shared = Catalogues.parse(java.io.File(Catalogues.root, "ui/strings/src/commonMain/composeResources/$folder/strings.xml"))
            Catalogues.all().filter { it.parentFile.name == folder && !Catalogues.relative(it).startsWith("ui/strings/") }.flatMap { file ->
                val repeated = Catalogues.parse(file).filter { (key, _) -> key in shared }
                repeated.forEach { (key, _) -> compared += "${Catalogues.relative(file)} $key" }
                repeated.filter { (key, text) -> text.replace("\\'", "'") != shared.getValue(key) }
                    .map { (key, text) -> "${Catalogues.relative(file)} $key = $text, shared says ${shared.getValue(key)}" }
            }
        }
        // A wrong path or an empty parse would compare nothing and pass silently.
        val known = listOf("notif_device", "notif_verified", "notif_synced/other", "unit_bytes", "unit_megabytes").flatMap { key ->
            listOf("values", "values-ar").map { "app/src/main/res/$it/strings.xml $key" }
        }
        assertTrue(compared.containsAll(known), "compared only $compared")
        assertTrue(drift.isEmpty(), "repeated shared keys drift\n${drift.joinToString("\n")}")
    }

    private fun violates(text: String, compose: Boolean): Boolean {
        val sentence = text.replace(Regex("%\\d+\\$[a-z]"), "X").replace(Regex("\\d:\\d"), "0")
        return '—' in sentence || '–' in sentence || ';' in sentence || '؛' in sentence || ':' in sentence || (compose && "\\'" in sentence)
    }
}
