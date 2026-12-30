package space.opensensor.archive

/** A final is gone only when the store said so. No browser API error stands for it here. */
internal actual fun isMissingFile(error: Throwable): Boolean = error is ArchiveFileMissingException
