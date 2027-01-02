package space.opensensor.thing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.history.UtcColumns
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetCodec
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.model.BundledCatalog
import space.opensensor.model.ThingId
import space.opensensor.publicfeed.H3Index
import space.opensensor.publicfeed.platformH3Grid
import space.opensensor.stac.FileItemResult
import space.opensensor.stac.FileItems
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PublishGateTest {
    private val thing = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
    private val phoneKind = FakeKind("phone-log", DataSource.PhoneLog(PublishPolicy.OptInCcBy(publishedRes = 8, trimSessionEnds = true)))
    private val kinds = ThingKinds(listOf(OpenSensorBoardKind, healthKind, feedKind, localOnlyKind, phoneKind))
    private val optedIn = UploadConsent { it == thing }

    @Test
    fun nothingIsPublishedByDefault() {
        val gate = PublishGate(kinds)
        for (kind in kinds.kinds) assertNull(gate.ticket(kind.id, thing), "${kind.id} without an opt in")
        assertNull(gate.ticket(phoneKind.id, PHONE.uuid), "the phone's own Thing without an opt in")
    }

    @Test
    fun healthFeedAndNeverKindsGetNoTicketEvenOptedIn() {
        val gate = PublishGate(kinds, optedIn)
        assertNull(gate.ticket(healthKind.id, thing))
        assertNull(gate.ticket(feedKind.id, thing))
        assertNull(gate.ticket(localOnlyKind.id, thing))
        assertNull(gate.ticket(KindId("phone"), thing), "a kind this app does not list")
    }

    @Test
    fun anOptedInBoardGetsATicketForItsThingOnly() {
        val gate = PublishGate(kinds, optedIn)
        val ticket = assertNotNull(gate.ticket(OpenSensorBoardKind.id, thing))
        assertEquals(8, ticket.policy.publishedRes)
        assertEquals(OpenSensorBoardKind.PUBLISHED_RES, ticket.policy.publishedRes)
        assertNull(gate.ticket(OpenSensorBoardKind.id, "0b7e0f53-8f5e-4c3a-9d55-1a2b3c4d5e6f"))
    }

    @Test
    fun aBoardFileIsClearedWithTheBoardsOwnSidecarText() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val boardItem = boardItem(bytes, cell)
        // The board prints its Item its own way. The phone carries those bytes, not the text it rebuilt.
        val sidecar = PRETTY.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(boardItem.json))
        val publication = cleared(boardGate().boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), footer(thing), template, sidecar))
        assertEquals(sidecar, publication.itemJson)
        assertNotEquals(boardItem.json, publication.itemJson)
        assertEquals(ItemWriter.BOARD, publication.writer)
        assertEquals(boardItem.sidecarPath, publication.sidecarPath)
        assertEquals(thing, publication.thing)
        val item = Json.parseToJsonElement(publication.itemJson).jsonObject
        assertEquals("H3-${H3Index.toHex(cell)}", item["properties"]!!.jsonObject["grid:code"]!!.jsonPrimitive.content)
    }

    @Test
    fun aSidecarWithAnotherParentLinkIsNotCleared() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val item = Json.parseToJsonElement(boardItem(bytes, cell).json).jsonObject
        assertEquals(PublishCheck.SidecarDiffers("$.links[1].href"), boardCheck(bytes, withParent(item, "../../../collection.json")))
        assertIs<PublishCheck.SidecarDiffers>(boardCheck(bytes, withParent(item, null)))
        val links = item["links"]!!.jsonArray
        assertIs<PublishCheck.SidecarDiffers>(boardCheck(bytes, JsonObject(item + ("links" to JsonArray(links + links[1])))))
    }

    @Test
    fun aReasonOfTheFileComesBeforeWhateverTheSidecarHolds() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val sidecar = Json.parseToJsonElement(boardItem(bytes, cell).json).jsonObject
        assertEquals(PublishCheck.NoItem(FileItemResult.WindowMismatch("1315", "1300")), boardCheck(bytes, sidecar, name = "data_1315.parquet"))
        val rotated = footer(thing).copy(rotationIntervalS = 300)
        assertEquals(PublishCheck.NoItem(FileItemResult.NoRotationWindow), boardCheck(bytes, withParent(sidecar, "../../catalog.json"), footer = rotated))
    }

    @Test
    fun aSidecarOfAnotherProfileVersionIsNotCleared() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val item = Json.parseToJsonElement(boardItem(bytes, cell).json).jsonObject
        val next = "https://walkthru-earth.github.io/stac-opensensor/v0.1.0/profile.json"
        val extensions = item["stac_extensions"]!!.jsonArray.map { if (it.jsonPrimitive.content == FileItems.profileUrl("0.2.0")) JsonPrimitive(next) else it }
        val sidecar = JsonObject(item + ("stac_extensions" to JsonArray(extensions)))
        assertEquals(PublishCheck.UnknownProfileVersion(next), boardCheck(bytes, sidecar))
        // The version is checked before the parent link, so an unknown parent does not hide it.
        assertEquals(PublishCheck.UnknownProfileVersion(next), boardCheck(bytes, withParent(sidecar, "../../catalog.json")))
    }

    /** The Item of a file names the version of its own footer, and where its Thing stands. Written out here, not built. */
    @Test
    fun aSidecarOfAnyVersion02IsClearedWhenItFollowsItsOwnFooter() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val old = boardItem(bytes, cell).json
        fun sidecar(version: String, placement: String?): JsonObject {
            val answer = placement?.let { ",\"opensensor:placement\":\"$it\"" }.orEmpty()
            val mobility = "\"opensensor:mobility\":\"fixed\""
            return Json.parseToJsonElement(old.replace("/v0.2.0/", "/v$version/").replace(mobility, mobility + answer)).jsonObject
        }
        val indoor = footer(thing).copy(version = "0.2.1", placement = OpenSensorFooter.Placement.INDOOR)
        for ((footer, sidecar) in listOf(
            indoor to sidecar("0.2.1", "indoor"),
            indoor.copy(placement = OpenSensorFooter.Placement.OUTDOOR) to sidecar("0.2.1", "outdoor"),
            indoor.copy(placement = null) to sidecar("0.2.1", null),
            indoor.copy(version = "0.2.4") to sidecar("0.2.4", "indoor"),
            footer(thing) to sidecar("0.2.0", null),
        )) {
            assertIs<PublishCheck.Cleared>(boardCheck(bytes, sidecar, footer = footer), "$footer")
        }
        // Another version than its own file is not cleared, in both directions.
        val base = "https://walkthru-earth.github.io/stac-opensensor"
        assertEquals(PublishCheck.UnknownProfileVersion("$base/v0.2.0/schema.json"), boardCheck(bytes, sidecar("0.2.0", "indoor"), footer = indoor))
        assertEquals(PublishCheck.UnknownProfileVersion("$base/v0.2.1/schema.json"), boardCheck(bytes, sidecar("0.2.1", null)))
        // An answer the file does not give, or a missing one, is a difference.
        val at = "$.properties.opensensor:placement"
        assertEquals(PublishCheck.SidecarDiffers(at), boardCheck(bytes, sidecar("0.2.1", "outdoor"), footer = indoor))
        for (differs in listOf(
            boardCheck(bytes, sidecar("0.2.1", null), footer = indoor),
            boardCheck(bytes, sidecar("0.2.1", "indoor"), footer = indoor.copy(placement = null)),
            boardCheck(bytes, sidecar("0.2.0", "indoor")),
        )) {
            assertIs<PublishCheck.SidecarDiffers>(differs)
        }
    }

    /** The app parses no footer of an older version, so such a file states no Thing and is refused. */
    @Test
    fun aFileOfAnOldFooterVersionIsNotCleared() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val old = OpenSensorFooter.of(mapOf(OpenSensorFooter.KEY to """{"version":"0.1.0","thing":{"id":"$thing","mobility":"fixed"},"file":{"purpose":"telemetry"}}"""))
        val refused = PublishCheck.NoItem(FileItemResult.NoThingId)
        assertEquals(refused, boardGate().boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), old, template, boardItem(bytes, cell).json))
    }

    @Test
    fun aStrayStacOpensensorUrlIsADifferenceNotAnotherVersion() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val item = Json.parseToJsonElement(boardItem(bytes, cell).json).jsonObject
        val stray = "https://walkthru-earth.github.io/stac-opensensor/v0.2.0/template.json"
        val sidecar = JsonObject(item + ("stac_extensions" to JsonArray(item["stac_extensions"]!!.jsonArray + JsonPrimitive(stray))))
        val check = boardCheck(bytes, sidecar)
        assertTrue(check is PublishCheck.SidecarDiffers, "$check")
    }

    @Test
    fun aBoardSidecarThatDiffersIsNotCleared() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val board = Json.parseToJsonElement(boardItem(bytes, cell).json).jsonObject
        val moved = JsonObject(board + ("collection" to JsonPrimitive("0b7e0f53-8f5e-4c3a-9d55-1a2b3c4d5e6f")))
        val gate = boardGate()
        assertEquals(PublishCheck.SidecarDiffers("$.collection"), gate.boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), footer(thing), template, moved.toString()))
        assertEquals(PublishCheck.SidecarUnreadable, gate.boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), footer(thing), template, "[1]"))
        assertEquals(PublishCheck.SidecarUnreadable, gate.boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), footer(thing), template, "{"))
        assertEquals(PublishCheck.NoSidecar, gate.boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), footer(thing), template, null))
    }

    /** The phone uploads the sidecar bytes as they came, so a key the profile Item lacks must stop them. */
    @Test
    fun aBoardSidecarWithAnAddedPropertyIsNotCleared() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val board = Json.parseToJsonElement(boardItem(bytes, cell).json).jsonObject
        val gate = boardGate()
        val topLevel = JsonObject(board + ("note" to JsonPrimitive("extra")))
        assertEquals(PublishCheck.SidecarDiffers("$"), gate.boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), footer(thing), template, topLevel.toString()))
        val properties = board["properties"]!!.jsonObject
        val nested = JsonObject(board + ("properties" to JsonObject(properties + ("owner:note" to JsonPrimitive("extra")))))
        assertEquals(
            PublishCheck.SidecarDiffers("$.properties"),
            gate.boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), footer(thing), template, nested.toString()),
        )
    }

    @Test
    fun aFileFinerThanResolution8IsNotPublished() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 10)
        assertEquals(PublishCheck.NoItem(FileItemResult.WrongResolution(10)), boardCheck(cell))
    }

    @Test
    fun aFileCoarserThanResolution8IsNotPublished() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 7)
        assertEquals(PublishCheck.NoItem(FileItemResult.WrongResolution(7)), boardCheck(cell))
    }

    /** What the gate says about a fixed board file whose rows sit in [cell], with the board's own sidecar. */
    private fun boardCheck(cell: Long): PublishCheck {
        val bytes = deviceFile(cell)
        val sidecar = (FileItems.build(FILE_NAME, ByteArrayReader(bytes), footer(thing), template, 8) as? FileItemResult.Item)?.json
        return boardGate().boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), footer(thing), template, sidecar)
    }

    @Test
    fun noItemThePhoneBuildsForABoardFileReachesTheUpload() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        // A gate that knows this phone, with the board and the phone both opted in.
        val gate = PublishGate(kinds, UploadConsent { it == thing || it == PHONE.uuid }, PHONE)
        val boardTicket = assertNotNull(gate.ticket(OpenSensorBoardKind.id, thing))
        // The phone path refuses a board ticket, and a phone ticket for a file whose footer names a board.
        assertEquals(PublishCheck.NotThePhone, gate.phoneFile(boardTicket, FILE_NAME, ByteArrayReader(bytes), footer(thing), template))
        val phoneTicket = assertNotNull(gate.ticket(phoneKind.id, PHONE.uuid))
        assertEquals(PublishCheck.NotThePhone, gate.phoneFile(phoneTicket, FILE_NAME, ByteArrayReader(bytes), footer(thing), template))
        // A gate without a phone Thing, the default, clears nothing on the phone path.
        val plain = PublishGate(kinds, UploadConsent { true })
        val plainTicket = assertNotNull(plain.ticket(phoneKind.id, PHONE.uuid))
        assertEquals(PublishCheck.NotThePhone, plain.phoneFile(plainTicket, FILE_NAME, ByteArrayReader(bytes), footer(PHONE.uuid), template))
        // The board path refuses a phone ticket, and without the board's sidecar it clears nothing.
        assertEquals(PublishCheck.NotABoard, gate.boardFile(phoneTicket, FILE_NAME, ByteArrayReader(bytes), footer(PHONE.uuid), template, null))
        assertEquals(PublishCheck.NoSidecar, gate.boardFile(boardTicket, FILE_NAME, ByteArrayReader(bytes), footer(thing), template, null))
    }

    @Test
    fun aBoardKindTicketForThePhonesOwnThingIsRefusedOnThePhonePath() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val gate = PublishGate(kinds, UploadConsent { it == PHONE.uuid }, PHONE)
        // The Thing and the footer both name this phone, so only the board kind refuses it.
        val ticket = assertNotNull(gate.ticket(OpenSensorBoardKind.id, PHONE.uuid))
        assertEquals(PublishCheck.NotThePhone, gate.phoneFile(ticket, FILE_NAME, ByteArrayReader(deviceFile(cell)), footer(PHONE.uuid), template))
    }

    @Test
    fun thePhonesOwnFileIsClearedWithTheItemThePhoneBuilt() {
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val gate = PublishGate(kinds, UploadConsent { it == PHONE.uuid }, PHONE)
        val ticket = assertNotNull(gate.ticket(phoneKind.id, PHONE.uuid))
        val publication = cleared(gate.phoneFile(ticket, FILE_NAME, ByteArrayReader(deviceFile(cell)), footer(PHONE.uuid), template))
        assertEquals(ItemWriter.PHONE, publication.writer)
        val item = Json.parseToJsonElement(publication.itemJson).jsonObject
        assertEquals(PHONE.uuid, item["collection"]!!.jsonPrimitive.content)
        val parent = item["links"]!!.jsonArray.single { it.jsonObject["rel"]!!.jsonPrimitive.content == "parent" }
        assertEquals(FileItems.PARENT_HREF, parent.jsonObject["href"]!!.jsonPrimitive.content)
        assertEquals(FileItems.DATA_TITLE, item["assets"]!!.jsonObject["data"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        assertTrue(publication.sidecarPath.startsWith("thing=${PHONE.uuid}/"))
    }

    @Test
    fun optingOutAfterTheTicketClearsNothing() {
        var granted = true
        val gate = PublishGate(kinds, UploadConsent { granted && (it == thing || it == PHONE.uuid) }, PHONE)
        val ticket = assertNotNull(gate.ticket(OpenSensorBoardKind.id, thing))
        val phoneTicket = assertNotNull(gate.ticket(phoneKind.id, PHONE.uuid))
        granted = false
        val cell = platformH3Grid().latLngToCell(5.6018, -0.1881, 8)
        val bytes = deviceFile(cell)
        val sidecar = boardItem(bytes, cell).json
        assertEquals(PublishCheck.OptedOut, gate.boardFile(ticket, FILE_NAME, ByteArrayReader(bytes), footer(thing), template, sidecar))
        assertEquals(PublishCheck.OptedOut, gate.phoneFile(phoneTicket, FILE_NAME, ByteArrayReader(bytes), footer(PHONE.uuid), template))
        assertNull(gate.ticket(OpenSensorBoardKind.id, thing))
    }

    @Test
    fun aFileOfAnotherThingIsNotCleared() {
        val other = "0b7e0f53-8f5e-4c3a-9d55-1a2b3c4d5e6f"
        val bytes = deviceFile(0L)
        assertEquals(PublishCheck.OtherThing, boardGate().boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), footer(other), template, "{}"))
        assertEquals(PublishCheck.NoItem(FileItemResult.NoThingId), boardGate().boardFile(boardTicket(), FILE_NAME, ByteArrayReader(bytes), null, template, "{}"))
    }

    private fun boardGate() = PublishGate(kinds, optedIn)

    private fun boardTicket() = assertNotNull(boardGate().ticket(OpenSensorBoardKind.id, thing))

    /** The Item the board writes for its file [bytes], all rows in [cell]. */
    private fun boardItem(bytes: ByteArray, cell: Long): FileItemResult.Item =
        assertIs<FileItemResult.Item>(FileItems.build(FILE_NAME, ByteArrayReader(bytes), footer(thing), template, 8), "cell ${H3Index.toHex(cell)}")

    /** What the gate says about the fixed board file [bytes] with [sidecar], the board's Item as JSON. */
    private fun boardCheck(bytes: ByteArray, sidecar: JsonObject, name: String = FILE_NAME, footer: OpenSensorFooter = footer(thing)): PublishCheck =
        boardGate().boardFile(boardTicket(), name, ByteArrayReader(bytes), footer, template, sidecar.toString())

    /** [item] with its `parent` link pointing at [href], or with no `parent` link when [href] is null. */
    private fun withParent(item: JsonObject, href: String?): JsonObject {
        val links = item["links"]!!.jsonArray.mapNotNull { link ->
            val rel = link.jsonObject["rel"]!!.jsonPrimitive.content
            when {
                rel != "parent" -> link
                href == null -> null
                else -> JsonObject(link.jsonObject + ("href" to JsonPrimitive(href)))
            }
        }
        return JsonObject(item + ("links" to JsonArray(links)))
    }

    private fun cleared(check: PublishCheck): Publication = assertIs<PublishCheck.Cleared>(check, "cleared, not $check").publication

    private val template = checkNotNull(BundledCatalog.template("66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6"))

    private fun footer(thing: String) = OpenSensorFooter(
        version = "0.2.0",
        sampleIntervalMs = 10_000,
        thingId = thing,
        mobility = OpenSensorFooter.Mobility.FIXED,
        purpose = "telemetry",
        rotationIntervalS = 900,
        bootId = "0f3a9c2e5b7d41e8a6c3f0b2d9e4a713",
        fileCounter = 0,
    )

    /** Six rows 10 s apart from 2026-10-24T13:00:00Z in [cell]. */
    private fun deviceFile(cell: Long): ByteArray {
        val rows = 6
        val out = MemorySink()
        val columns = listOf(
            ParquetWriter.Column(UtcColumns.EVENT_US, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS),
            ParquetWriter.Column(FileItems.H3_CELL_COLUMN, ParquetType.INT64),
            ParquetWriter.Column(FileItems.SEQUENCE_COLUMN, ParquetType.INT64),
        )
        val w = ParquetWriter(out, columns, ParquetCodec.UNCOMPRESSED)
        w.begin()
        w.rowGroup(
            listOf(
                ColumnValues.Int64(LongArray(rows) { (HOUR_S + 10L * it) * 1_000_000L }, BooleanArray(rows) { true }),
                ColumnValues.Int64(LongArray(rows) { cell }, BooleanArray(rows) { true }),
                ColumnValues.Int64(LongArray(rows) { 100L + it }, BooleanArray(rows) { true }),
            ),
        )
        w.finish()
        return out.toByteArray()
    }

    private class MemorySink : ParquetSink {
        private val chunks = ArrayList<ByteArray>()

        override fun write(bytes: ByteArray) {
            chunks += bytes.copyOf()
        }

        fun toByteArray(): ByteArray {
            val out = ByteArray(chunks.sumOf { it.size })
            var at = 0
            for (c in chunks) {
                c.copyInto(out, at)
                at += c.size
            }
            return out
        }
    }

    private companion object {
        const val FILE_NAME = "data_1300.parquet"
        const val HOUR_S = 1_792_846_800L
        val PHONE = ThingId.PhoneInstall("5d1c7a2e-9b40-4f63-8e15-0a6b3c9d2f71")
        val PRETTY = Json { prettyPrint = true }
    }
}
