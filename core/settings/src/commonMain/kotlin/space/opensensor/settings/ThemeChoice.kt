package space.opensensor.settings

/** The colour theme chosen in Settings. Display only. */
enum class ThemeChoice {
    /** Follows the phone, the default. */
    SYSTEM,
    LIGHT,
    DARK,
    ;

    /** Whether the app draws dark, on a phone that is dark when [systemDark]. */
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        /** A missing or unknown name follows the phone. */
        fun parse(name: String?): ThemeChoice = entries.firstOrNull { it.name == name } ?: SYSTEM
    }
}
