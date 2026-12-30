package space.opensensor.model

/** Kotlin/Wasm code cannot tell a debug build from a release one, so a web app sets [LaunchCheck.strict] from its build. */
internal actual val strictByDefault: Boolean = false
