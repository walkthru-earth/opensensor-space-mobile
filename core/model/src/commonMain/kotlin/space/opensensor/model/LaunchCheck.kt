package space.opensensor.model

import kotlin.concurrent.Volatile

/**
 * Makes a missed launch visible. A registry the app fills at launch (`AppFamilies.launch`) reads its
 * content through [installedOr], so the first read before that fails in a debug build and in tests,
 * where the app would only look like one without families. A release build never fails here.
 */
object LaunchCheck {
    /**
     * True where a missed launch fails, in tests and in a debug binary. Android runs no assertions, so
     * OpenSensorApplication sets it from its build type.
     */
    @Volatile
    var strict: Boolean = strictByDefault

    /** [value], or [fallback] when nothing installed [registry] yet and the build is not [strict]. */
    fun <T : Any> installedOr(value: T?, registry: String, fallback: T): T {
        check(value != null || !strict) { "$registry was read before AppFamilies.launch" }
        return value ?: fallback
    }
}

/** True when this build is for tests or debugging, false in every release build. */
internal expect val strictByDefault: Boolean
