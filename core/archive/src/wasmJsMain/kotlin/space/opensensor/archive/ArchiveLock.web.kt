package space.opensensor.archive

/** The browser runs all of this code on one thread, so a section that never suspends needs no lock. */
internal actual class ArchiveLock actual constructor() {
    actual fun <T> withLock(block: () -> T): T = block()
}
