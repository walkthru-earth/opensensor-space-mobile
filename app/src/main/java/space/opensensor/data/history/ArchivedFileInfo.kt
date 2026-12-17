package space.opensensor.data.history

import space.opensensor.data.local.database.ArchivedFile

/** The plain record the pure history module works with, the Room row's twin of [space.opensensor.archive.ArchiveRecord.info]. */
fun ArchivedFile.info(): IndexedFileInfo = IndexedFileInfo(name, bootId, purpose, isIndexed, rows, utcRows, firstUtcNs, lastUtcNs, firstMonoUs, lastMonoUs)
