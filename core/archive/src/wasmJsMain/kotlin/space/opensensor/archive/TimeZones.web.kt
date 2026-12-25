@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.archive

/** The IANA zones of kotlinx-datetime in the browser. Loading the package registers them. */
@JsModule("@js-joda/timezone")
private external object TimeZoneDatabase : JsAny

/**
 * Loads [TimeZoneDatabase] with every program that links this module, the lowest one that takes a
 * `TimeZone`. Without it the browser knows only its own zone and fixed offsets.
 */
@Suppress("unused")
@OptIn(ExperimentalStdlibApi::class)
@EagerInitialization
private val timeZoneDatabase: JsAny = TimeZoneDatabase
