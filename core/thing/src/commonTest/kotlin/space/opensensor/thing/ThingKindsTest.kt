package space.opensensor.thing

import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.DeviceGatt
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LanProtocol
import space.opensensor.data.sync.ThingSource
import space.opensensor.family.air.AirFamily
import space.opensensor.model.Capability
import space.opensensor.model.DerivedMetricProvider
import space.opensensor.publicfeed.CellsTable
import space.opensensor.publicfeed.FeedPartition
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.publicfeed.PublicFeed
import space.opensensor.thing.testkit.ThingKindContract
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A kind for the registry and gate checks, with [source] and no evidence of its own. */
class FakeKind(
    id: String,
    override val source: DataSource,
    override val derivedMetrics: List<DerivedMetricProvider> = emptyList(),
) : ThingKind {
    override val id = KindId(id)
    override val contractVersion = 1

    override fun recognize(evidence: Evidence): Recognition? = null
}

/** A feed that publishes nothing. */
private object EmptyFeed : PublicFeed {
    override val available = true
    override suspend fun latest(): FeedPartition? = null
    override suspend fun cells(partition: FeedPartition, window: FeedWindow, res: Int, ranges: List<LongRange>?): CellsTable = CellsTable.EMPTY
}

val healthKind = FakeKind("health", DataSource.PrivateRead(object : PrivateSourcePort {}))
val feedKind = FakeKind("public-feed", DataSource.RemoteFeed(EmptyFeed))
val localOnlyKind = FakeKind("local-only", DataSource.PullSync(PublishPolicy.Never))

class ThingKindsTest {
    init {
        AirFamily.install()
    }

    /** The CoreS3 dictionary, pinned. */
    private val coreS3Dict = "66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6"

    @Test
    fun theBoardSourceIsTheOneTheVersion3MigrationWrites() {
        // core:database Migration2To3 writes these literals for every Thing stored before version 3.
        assertEquals(ThingSource("thing-a", "opensensor-board", 1, "{}"), OpenSensorBoardKind.sourceFor("thing-a"))
    }

    @Test
    fun theBoardKindPassesTheContract() {
        ThingKindContract.check(
            OpenSensorBoardKind,
            recognized = listOf(
                Evidence.BleAdvert(listOf(DeviceGatt.SERVICE.uppercase())),
                Evidence.LanService(LanProtocol.SERVICE_TYPE),
                Evidence.LanService(LanProtocol.SERVICE_TYPE_DOT),
                Evidence.Info(DeviceInfo(proto = 3, dict = coreS3Dict)),
            ),
            foreign = listOf(
                Evidence.BleAdvert(listOf("0000180f-0000-1000-8000-00805f9b34fb")),
                Evidence.BleAdvert(emptyList()),
                Evidence.LanService("_http._tcp"),
                Evidence.Info(DeviceInfo()),
            ),
        )
    }

    @Test
    fun kindsThatNeverPublishPassTheContract() {
        for (kind in listOf(healthKind, feedKind, localOnlyKind)) ThingKindContract.check(kind, recognized = emptyList(), foreign = emptyList())
    }

    @Test
    fun boardInfoGivesItsThingAndCapabilities() {
        val thing = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
        val recognition = assertNotNull(OpenSensorBoardKind.recognize(Evidence.Info(DeviceInfo(proto = 3, dict = coreS3Dict, thing = thing))))
        assertEquals(thing, recognition.thing)
        assertTrue(Capability.LIVE in recognition.capabilities)
        assertTrue(Capability.CONFIG in recognition.capabilities)
    }

    @Test
    fun repeatedKindIdsAreRefused() {
        assertFailsWith<IllegalArgumentException> { ThingKinds(listOf(OpenSensorBoardKind, FakeKind("opensensor-board", DataSource.PullSync(PublishPolicy.Never)))) }
    }

    @Test
    fun recognizeAsksEachKindInOrder() {
        val kinds = ThingKinds(listOf(healthKind, OpenSensorBoardKind))
        assertEquals(OpenSensorBoardKind.id, kinds.recognize(Evidence.LanService(LanProtocol.SERVICE_TYPE))?.kind)
        assertNull(kinds.recognize(Evidence.LanService("_http._tcp")))
        assertEquals(OpenSensorBoardKind, kinds[KindId("opensensor-board")])
        assertNull(kinds[KindId("phone")])
    }

    @Test
    fun theKindsFeedTheMetricCatalog() {
        val kinds = ThingKinds(listOf(OpenSensorBoardKind, FakeKind("air-again", DataSource.PullSync(PublishPolicy.Never), listOf(AirFamily))))
        assertEquals(listOf<DerivedMetricProvider>(AirFamily), kinds.metricProviders)
        assertEquals(emptyList(), OpenSensorBoardKind.derivedMetrics)
        try {
            Metrics.install(ThingKinds(listOf(healthKind)).metricProviders)
            assertNull(MetricCatalog.shared.byId(AirFamily.PM25_CORRECTED_ID))
            Metrics.install(kinds.metricProviders)
            assertEquals(listOf<DerivedMetricProvider>(AirFamily), Metrics.providers)
            assertNotNull(MetricCatalog.shared.byId(AirFamily.PM25_CORRECTED_ID))
            AirFamily.install(kinds.metricProviders)
            assertEquals(listOf<DerivedMetricProvider>(AirFamily), Metrics.providers)
        } finally {
            Metrics.install(emptyList())
        }
    }
}
