package space.opensensor.strings

/** A language the app ships. [ownName] is written in that language, so it is never translated. */
data class Language(val tag: String, val ownName: String)

/**
 * The one list of languages the app ships, English first. Settings, both platforms and
 * `TranslationsTest` read it. `TranslationsTest` fails when it differs from the `values-*`
 * catalogues, so a new translation adds one line here and changes no screen.
 */
object Languages {
    val shipped: List<Language> = listOf(Language("en", "English"), Language("ar", "العربية"))

    /** The shipped language of [tag], by its language subtag. Null is Automatic, also for a language the app does not ship. */
    fun of(tag: String?): Language? {
        val language = tag?.substringBefore('-')?.substringBefore('_')
        return shipped.firstOrNull { it.tag == language }
    }
}
