package space.opensensor.data.local.database

import kotlinx.coroutines.flow.Flow
import space.opensensor.storage.DatabaseGate

/**
 * Every DAO of [database] behind [gate], and the only DAOs the apps hand out. A flow waits for the open
 * database and starts again after a failure ([DatabaseGate.whileOpen]). A failed read closes the gate and
 * throws ([DatabaseGate.read]), so no reader needs its own guard to bring the message. A failed write only
 * throws, unless it found damage ([DatabaseGate.write]).
 * No class delegates with `by`, so a new query does not compile until it is behind the gate too. The
 * `@Transaction` functions call the DAO's own, so they stay one transaction.
 */
class GatedDaos(database: AppDatabase, gate: DatabaseGate) {
    val knownDevices: KnownDeviceDao = GatedKnownDeviceDao(database.knownDeviceDao(), gate)
    val thingEpochs: ThingEpochDao = GatedThingEpochDao(database.thingEpochDao(), gate)
    val sensorInstallations: SensorInstallationDao = GatedSensorInstallationDao(database.sensorInstallationDao(), gate)
    val archivedFiles: ArchivedFileDao = GatedArchivedFileDao(database.archivedFileDao(), gate)
    val prunedFiles: PrunedFileDao = GatedPrunedFileDao(database.prunedFileDao(), gate)
    val listCursors: ListCursorDao = GatedListCursorDao(database.listCursorDao(), gate)
    val thingSources: ThingSourceDao = GatedThingSourceDao(database.thingSourceDao(), gate)
    val thingPlaces: ThingPlaceDao = GatedThingPlaceDao(database.thingPlaceDao(), gate)
    val metricBuckets: MetricBucketDao = GatedMetricBucketDao(database.metricBucketDao(), gate)
    val derivedDays: DerivedDayDao = GatedDerivedDayDao(database.derivedDayDao(), gate)
}

private class GatedKnownDeviceDao(private val dao: KnownDeviceDao, private val gate: DatabaseGate) : KnownDeviceDao {
    override fun observeAll(): Flow<List<KnownDevice>> = gate.whileOpen(dao.observeAll())
    override suspend fun get(address: String): KnownDevice? = gate.read { dao.get(address) }
    override suspend fun upsert(device: KnownDevice) = gate.write { dao.upsert(device) }
    override suspend fun insertIfAbsent(device: KnownDevice): Long = gate.write { dao.insertIfAbsent(device) }
    override suspend fun touch(address: String, name: String?, epochMs: Long) = gate.write { dao.touch(address, name, epochMs) }
    override suspend fun setLanToken(address: String, tokenHex: String?, port: Int?) = gate.write { dao.setLanToken(address, tokenHex, port) }
    override suspend fun clearLanTokenIfStored(address: String, expected: String): Int = gate.write { dao.clearLanTokenIfStored(address, expected) }
    override suspend fun recordConnection(address: String, name: String?, thing: String?, deviceId: String?, firmware: String?, epochMs: Long) = gate.write { dao.recordConnection(address, name, thing, deviceId, firmware, epochMs) }
    override suspend fun recordRepinnedConnection(address: String, savedName: String?, name: String?, thing: String?, deviceId: String?, firmware: String?, epochMs: Long) = gate.write { dao.recordRepinnedConnection(address, savedName, name, thing, deviceId, firmware, epochMs) }
    override suspend fun findByThing(thing: String): KnownDevice? = gate.read { dao.findByThing(thing) }
    override suspend fun setAutoSync(address: String, enabled: Boolean) = gate.write { dao.setAutoSync(address, enabled) }
    override suspend fun autoSyncDevices(): List<KnownDevice> = gate.read { dao.autoSyncDevices() }
    override suspend fun allByLastConnected(): List<KnownDevice> = gate.read { dao.allByLastConnected() }
    override fun observeAutoSyncCount(): Flow<Int> = gate.whileOpen(dao.observeAutoSyncCount())
    override suspend fun setCompanionAssociation(address: String, associationId: Int?) = gate.write { dao.setCompanionAssociation(address, associationId) }
    override suspend fun autoSyncLanCount(): Int = gate.read { dao.autoSyncLanCount() }
    override suspend fun delete(address: String) = gate.write { dao.delete(address) }
    override suspend fun deleteThingEpochs(address: String) = gate.write { dao.deleteThingEpochs(address) }
    override suspend fun forget(address: String) = gate.write { dao.forget(address) }
}

private class GatedThingEpochDao(private val dao: ThingEpochDao, private val gate: DatabaseGate) : ThingEpochDao {
    override suspend fun recordIfAbsent(epoch: ThingEpoch): Long = gate.write { dao.recordIfAbsent(epoch) }
    override suspend fun forDevice(address: String): List<ThingEpoch> = gate.read { dao.forDevice(address) }
    override fun observeForDevice(address: String): Flow<List<ThingEpoch>> = gate.whileOpen(dao.observeForDevice(address))
}

private class GatedSensorInstallationDao(private val dao: SensorInstallationDao, private val gate: DatabaseGate) : SensorInstallationDao {
    override fun observeCurrent(address: String): Flow<SensorInstallation?> = gate.whileOpen(dao.observeCurrent(address))
    override fun observeHistory(address: String): Flow<List<SensorInstallation>> = gate.whileOpen(dao.observeHistory(address))
    override suspend fun current(address: String): SensorInstallation? = gate.read { dao.current(address) }
    override suspend fun closeCurrent(address: String, atEpochMs: Long) = gate.write { dao.closeCurrent(address, atEpochMs) }
    override suspend fun insert(installation: SensorInstallation) = gate.write { dao.insert(installation) }
    override suspend fun record(installation: SensorInstallation) = gate.write { dao.record(installation) }
}

private class GatedArchivedFileDao(private val dao: ArchivedFileDao, private val gate: DatabaseGate) : ArchivedFileDao {
    override fun observeAll(): Flow<List<ArchivedFile>> = gate.whileOpen(dao.observeAll())
    override fun observeForThing(thing: String): Flow<List<ArchivedFile>> = gate.whileOpen(dao.observeForThing(thing))
    override suspend fun forThing(thing: String): List<ArchivedFile> = gate.read { dao.forThing(thing) }
    override fun observeIdentitiesForThing(thing: String): Flow<List<ArchivedFileIdentity>> = gate.whileOpen(dao.observeIdentitiesForThing(thing))
    override suspend fun identitiesForThing(thing: String): List<ArchivedFileIdentity> = gate.read { dao.identitiesForThing(thing) }
    override fun observeThingGlances(): Flow<List<ThingArchiveGlance>> = gate.whileOpen(dao.observeThingGlances())
    override fun observeThingTemplateKeys(): Flow<List<ThingTemplateKey>> = gate.whileOpen(dao.observeThingTemplateKeys())
    override fun observeUploadedThings(): Flow<List<String>> = gate.whileOpen(dao.observeUploadedThings())
    override fun observeAnyNeverIndexed(): Flow<Boolean> = gate.whileOpen(dao.observeAnyNeverIndexed())
    override fun observeLatestTimed(): Flow<List<ThingTimedEnd>> = gate.whileOpen(dao.observeLatestTimed())
    override suspend fun get(thing: String, name: String): ArchivedFile? = gate.read { dao.get(thing, name) }
    override fun observeCount(): Flow<Int> = gate.whileOpen(dao.observeCount())
    override suspend fun upsert(file: ArchivedFile) = gate.write { dao.upsert(file) }
    override suspend fun insertIfAbsent(file: ArchivedFile): Long = gate.write { dao.insertIfAbsent(file) }
    override suspend fun update(thing: String, name: String, transform: (ArchivedFile) -> ArchivedFile) = gate.write { dao.update(thing, name, transform) }
    override suspend fun unindexed(limit: Int): List<ArchivedFile> = gate.read { dao.unindexed(limit) }
    override suspend fun withUtcBetween(thing: String, fromNs: Long, toNs: Long): List<ArchivedFile> = gate.read { dao.withUtcBetween(thing, fromNs, toNs) }
    override suspend fun indexedForThing(thing: String): List<ArchivedFile> = gate.read { dao.indexedForThing(thing) }
    override suspend fun anyIndexedNames(descs: List<String>, dicts: List<String>, pinned: List<String>): Boolean = gate.read { dao.anyIndexedNames(descs, dicts, pinned) }
    override suspend fun things(): List<String> = gate.read { dao.things() }
    override suspend fun delete(thing: String, name: String) = gate.write { dao.delete(thing, name) }
    override suspend fun deleteAll(thing: String, names: List<String>): Int = gate.write { dao.deleteAll(thing, names) }
    override suspend fun withSha256(thing: String, sha256: String): List<ArchivedFile> = gate.read { dao.withSha256(thing, sha256) }
    override suspend fun markUploaded(thing: String, name: String, sha256: String, atEpochMs: Long): Int = gate.write { dao.markUploaded(thing, name, sha256, atEpochMs) }
}

private class GatedPrunedFileDao(private val dao: PrunedFileDao, private val gate: DatabaseGate) : PrunedFileDao {
    override fun observeAll(): Flow<List<PrunedFileEntity>> = gate.whileOpen(dao.observeAll())
    override suspend fun forThing(thing: String): List<PrunedFileEntity> = gate.read { dao.forThing(thing) }
    override suspend fun upsert(file: PrunedFileEntity) = gate.write { dao.upsert(file) }
    override suspend fun delete(thing: String, name: String) = gate.write { dao.delete(thing, name) }
    override suspend fun clear(): Int = gate.write { dao.clear() }
}

private class GatedListCursorDao(private val dao: ListCursorDao, private val gate: DatabaseGate) : ListCursorDao {
    override suspend fun get(thing: String): ListCursorEntity? = gate.read { dao.get(thing) }
    override suspend fun upsert(cursor: ListCursorEntity) = gate.write { dao.upsert(cursor) }
}

private class GatedThingSourceDao(private val dao: ThingSourceDao, private val gate: DatabaseGate) : ThingSourceDao {
    override suspend fun get(thing: String): ThingSourceEntity? = gate.read { dao.get(thing) }
    override suspend fun all(): List<ThingSourceEntity> = gate.read { dao.all() }
    override suspend fun insertIfAbsent(source: ThingSourceEntity): Long = gate.write { dao.insertIfAbsent(source) }
}

private class GatedThingPlaceDao(private val dao: ThingPlaceDao, private val gate: DatabaseGate) : ThingPlaceDao {
    override fun observeAll(): Flow<List<ThingPlaceEntity>> = gate.whileOpen(dao.observeAll())
    override suspend fun put(place: ThingPlaceEntity) = gate.write { dao.put(place) }
    override suspend fun remove(thing: String) = gate.write { dao.remove(thing) }
}

private class GatedMetricBucketDao(private val dao: MetricBucketDao, private val gate: DatabaseGate) : MetricBucketDao {
    override fun observe(thing: String, metricId: String, resolution: Long, fromS: Long, toS: Long): Flow<List<MetricBucket>> = gate.whileOpen(dao.observe(thing, metricId, resolution, fromS, toS))
    override fun observeFirstDay(thing: String): Flow<Long?> = gate.whileOpen(dao.observeFirstDay(thing))
    override fun observeLastDay(thing: String): Flow<Long?> = gate.whileOpen(dao.observeLastDay(thing))
    override fun observeDayCount(thing: String): Flow<Int> = gate.whileOpen(dao.observeDayCount(thing))
    override fun observeTooLargeDays(thing: String): Flow<Int> = gate.whileOpen(dao.observeTooLargeDays(thing))
    override fun observeAllDays(metricId: String): Flow<List<MetricBucket>> = gate.whileOpen(dao.observeAllDays(metricId))
    override suspend fun deleteBetween(thing: String, fromS: Long, toS: Long) = gate.write { dao.deleteBetween(thing, fromS, toS) }
    override suspend fun insertAll(rows: List<MetricBucket>) = gate.write { dao.insertAll(rows) }
    override suspend fun replaceDay(thing: String, dayStartS: Long, rows: List<MetricBucket>) = gate.write { dao.replaceDay(thing, dayStartS, rows) }
}

private class GatedDerivedDayDao(private val dao: DerivedDayDao, private val gate: DatabaseGate) : DerivedDayDao {
    override suspend fun forThing(thing: String): List<DerivedDay> = gate.read { dao.forThing(thing) }
    override suspend fun get(thing: String, epochDay: Long): DerivedDay? = gate.read { dao.get(thing, epochDay) }
    override suspend fun upsert(day: DerivedDay) = gate.write { dao.upsert(day) }
    override suspend fun upsertAll(days: List<DerivedDay>) = gate.write { dao.upsertAll(days) }
    override suspend fun replaceSignature(thing: String, epochDay: Long, expected: String, signature: String) = gate.write { dao.replaceSignature(thing, epochDay, expected, signature) }
    override suspend fun delete(thing: String, epochDay: Long) = gate.write { dao.delete(thing, epochDay) }
    override fun observeCount(): Flow<Int> = gate.whileOpen(dao.observeCount())
    override suspend fun things(): List<String> = gate.read { dao.things() }
}
