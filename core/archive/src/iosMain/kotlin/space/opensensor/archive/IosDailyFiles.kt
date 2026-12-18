package space.opensensor.archive

import space.opensensor.archive.IosFiles.Kind
import space.opensensor.data.history.parquet.LocalFileReader

/**
 * Every regular file under [root] as an [ExportEntry] named `<prefix>/<relative path>`, for the daily
 * export of the derived files in `Library/Caches/derived/v1` (#301). The names match the JVM
 * `directoryEntries` of Android. A link is never listed or followed. A file gone by the time the zip
 * opens it throws [ArchiveFileMissingException], so the zip leaves it out (#168).
 */
fun directoryEntries(root: String, prefix: String): List<ExportEntry> {
    val base = root.trimEnd('/')
    return IosFiles.walk(base).mapNotNull { relative ->
        val path = "$base/$relative"
        if (IosFiles.kind(path) != Kind.FILE) return@mapNotNull null
        ExportEntry("$prefix/$relative", IosFiles.modifiedEpochMs(path) ?: 0L) { openListed(path) }
    }
}

private fun openListed(path: String): LocalFileReader {
    when (IosFiles.kind(path)) {
        Kind.FILE -> Unit
        Kind.ABSENT -> if (IosFiles.isGone(path)) throw ArchiveFileMissingException("derived file is gone") else error("derived file cannot be read")
        else -> error("derived file is not a file")
    }
    return LocalFileReader(path)
}
