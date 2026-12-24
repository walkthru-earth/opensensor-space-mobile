package space.opensensor.model

/** Assertions are on in Gradle tests and off on Android. */
internal actual val strictByDefault: Boolean = LaunchCheck::class.java.desiredAssertionStatus()
