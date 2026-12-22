package space.opensensor.data.local.database

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import space.opensensor.data.archive.toRecord

/**
 * Host fakes of [ArchivedFileDao] implement this instead, so the thing-scoped and aggregate
 * queries follow the fake's own `observeAll` and `forThing` with the same meaning as the SQL.
 */
interface DerivedArchivedFileQueries : ArchivedFileDao {
    private fun ArchivedFile.identity() = ArchivedFileIdentity(thing, name, bytes, crc32)

    private fun thingRows(thing: String): Flow<List<ArchivedFile>> = observeAll().map { rows -> rows.filter { it.thing == thing } }

    override fun observeIdentitiesForThing(thing: String): Flow<List<ArchivedFileIdentity>> =
        thingRows(thing).map { rows -> rows.sortedBy { it.name }.map { it.identity() } }

    override suspend fun identitiesForThing(thing: String): List<ArchivedFileIdentity> =
        forThing(thing).sortedBy { it.name }.map { it.identity() }

    override fun observeThingGlances(): Flow<List<ThingArchiveGlance>> = observeAll().map { rows ->
        rows.groupBy { it.thing }.map { (thing, list) ->
            ThingArchiveGlance(thing, list.size, list.maxOfOrNull { it.syncedAtEpochMs }, list.mapNotNull { it.lastUtcNs }.maxOrNull())
        }
    }

    override suspend fun anyIndexedNames(descs: List<String>, dicts: List<String>, pinned: List<String>): Boolean =
        observeAll().first().any { it.toRecord().mayResolveAnew(descs.toSet(), dicts.toSet(), pinned.toSet()) }

    override fun observeUploadedThings(): Flow<List<String>> =
        observeAll().map { rows -> rows.filter { it.uploadedAtEpochMs != null }.map { it.thing }.distinct() }

    override fun observeThingTemplateKeys(): Flow<List<ThingTemplateKey>> = observeAll().map { rows ->
        rows.filter { it.dictionarySha256 != null || it.templateSha256 != null }.groupBy { Triple(it.thing, it.dictionarySha256, it.templateSha256) }.map { (key, list) ->
            ThingTemplateKey(key.first, key.second, key.third, list.mapNotNull { it.lastUtcNs }.maxOrNull(), list.maxOf { it.syncedAtEpochMs })
        }
    }

    override fun observeAnyNeverIndexed(): Flow<Boolean> = observeAll().map { rows -> rows.any { it.indexedAtEpochMs == null } }

    override fun observeLatestTimed(): Flow<List<ThingTimedEnd>> = observeAll().map { rows ->
        rows.filter { r ->
            r.indexedAtEpochMs != null && r.indexError == null && (r.purpose == null || r.purpose == "telemetry") &&
                ((r.utcRows ?: 0) > 0 || (r.estFirstUtcNs != null && r.estLastUtcNs != null))
        }.groupBy { it.thing }.map { (thing, list) ->
            ThingTimedEnd(thing, list.mapNotNull { r -> if ((r.utcRows ?: 0) > 0) r.lastUtcNs else r.estLastUtcNs }.maxOrNull())
        }
    }
}
