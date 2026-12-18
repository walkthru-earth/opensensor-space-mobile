package space.opensensor.stac

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assume.assumeTrue
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.protocol.CollectionState
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every case of firmware `tools/fixtures/stac/collection_cases.json`, the cases the board's Collection
 * builder is proven against (stac-opensensor dbcc4a41 `buildCollection`, #145), built by the phone from
 * the same inputs. Each `collections` entry gives the board template (a path under `tools/fixtures/stac`
 * or the edited JSON), the footer values of the latest file, the `owner.json` with its upload `target`,
 * and the uploaded files. The phone reaches the storage through the board's upload target
 * ([OwnerTargets], [CollectionStorage.of]), which must equal the case `target`, picks the same latest
 * file, and builds a Collection equal to the case `collection` as JSON values. Each `refused` entry gives
 * no Collection, and each `latest` list picks the same file.
 *
 * The checkout is found as [FirmwareCollectionStorageTest] finds it. The weekly `live-key-drift` job
 * runs this against firmware main, `verify.yml` against the pinned commit.
 */
class FirmwareCollectionCasesTest {
    private fun root(): File? {
        System.getenv(DIR_ENV)?.let { dir ->
            return File(dir, STAC).takeIf { File(it, CASES).isFile } ?: fail("no $STAC/$CASES in $DIR_ENV=$dir")
        }
        return generateSequence(File("").absoluteFile) { it.parentFile }.map { File(File(it, FIRMWARE), STAC) }.firstOrNull { File(it, CASES).isFile }
    }

    private fun cases(): Pair<File, JsonObject> {
        val root = root()
        assumeTrue("no $STAC/$CASES in $DIR_ENV or beside this repository", root != null)
        return checkNotNull(root) to Json.parseToJsonElement(File(root, CASES).readText()).jsonObject
    }

    @Test
    fun everyFirmwareCollectionCaseIsBuiltAsTheBoardBuildsIt() {
        val (root, all) = cases()
        val collections = all["collections"]!!.jsonArray.map { it.jsonObject }
        assertTrue(collections.size >= 29, "the firmware lists ${collections.size} Collection cases")
        collections.forEach { case ->
            val name = case.text("name")
            val (template, footer) = board(root, case)
            val owner = owner(case)
            val files = case["files"]!!.jsonArray.map { file(it.jsonObject) }
            assertEquals(case["latest"]!!.jsonPrimitive.int, UploadedFile.latest(files), "$name latest file")
            val ledger = assertNotNull(CollectionLedger.ofFiles(files), name)
            // The cases run the board's writer alone, not its page 11 gate, so refusal may differ (see
            // ThingCollections.refusal, the U+3000 host of "host named like the producer").
            val built = assertNotNull(ThingCollections.build(template, footer, owner, ledger), "$name refused")
            val expected = case["collection"]!!.jsonObject
            val at = CanonicalJson.difference(expected, built)
            assertNull(at, "$name differs at $at\n$built\nfrom the board's\n$expected")
        }
    }

    @Test
    fun everyRefusedFirmwareCaseGivesNoCollection() {
        val (root, all) = cases()
        val bases = all["collections"]!!.jsonArray.map { it.jsonObject }.associateBy { it.text("name") }
        val refused = all["refused"]!!.jsonArray.map { it.jsonObject }
        assertTrue(refused.isNotEmpty())
        refused.forEach { case ->
            val name = case.text("name")
            assertEquals("no-source-url", case.text("error"), "$name firmware error")
            val owner = owner(case)
            assertEquals(CollectionState.NO_SOURCE_URL, ThingCollections.refusal(owner), name)
            // The base case's template, footer and files, with this owner, give no Collection.
            val base = assertNotNull(bases[case.text("base")], "$name base")
            val (template, footer) = board(root, base)
            val ledger = assertNotNull(CollectionLedger.ofFiles(base["files"]!!.jsonArray.map { file(it.jsonObject) }), name)
            assertNull(ThingCollections.build(template, footer, owner, ledger), name)
        }
    }

    @Test
    fun theLatestFileIsTheOneTheBoardPicks() {
        val (_, all) = cases()
        val lists = all["latest"]!!.jsonArray.map { it.jsonObject }
        assertTrue(lists.isNotEmpty())
        lists.forEach { case ->
            val files = case["files"]!!.jsonArray.map { file(it.jsonObject, bbox = listOf(0.0, 0.0, 0.0, 0.0)) }
            assertEquals(case["latest"]!!.jsonPrimitive.int, UploadedFile.latest(files), files.toString())
        }
    }

    /** The board template of [case], a path under [root] or the JSON, and the footer of its latest file. */
    private fun board(root: File, case: JsonObject): Pair<JsonObject, CollectionFooter> {
        val name = case.text("name")
        val template = when (val t = case["template"]) {
            is JsonPrimitive -> Json.parseToJsonElement(File(root, t.content).readText()).jsonObject
            else -> assertNotNull(t as? JsonObject, "$name template")
        }
        val footer = assertNotNull(
            CollectionFooter.of(
                OpenSensorFooter(
                    thingId = case.text("thing"),
                    mobility = assertNotNull(OpenSensorFooter.Mobility.of(case.text("mobility")), name),
                    templateHref = case.text("template_href"),
                    templateSha256 = case.text("template_sha256"),
                ),
            ),
            name,
        )
        return template to footer
    }

    /** The owner config of [case], at the storage its `target` gives, checked against the case `target`. */
    private fun owner(case: JsonObject): ThingOwner {
        val name = case.text("name")
        val ownerJson = case["owner"]!!.jsonObject
        val storage = assertNotNull(OwnerTargets.storage(ownerJson), "$name target")
        val target = case["target"]!!.jsonObject
        assertEquals(target.text("glob").substringBefore("/thing="), "${storage.globScheme}://${storage.location}", "$name glob")
        val schemes = target["schemes"]?.takeIf { it != JsonNull }
        assertEquals(schemes, FirmwareStorageCases.schemesOf(storage), "$name schemes")
        return ThingOwner.parse(ownerJson.toString(), storage)
    }

    private fun file(f: JsonObject, bbox: List<Double>? = null) = UploadedFile(
        name = f.text("name"),
        windowUs = f["window_us"]!!.jsonPrimitive.long,
        startUs = f["start_us"]!!.jsonPrimitive.long,
        endUs = f["end_us"]!!.jsonPrimitive.long,
        bbox = bbox ?: f["bbox"]!!.jsonArray.map { it.jsonPrimitive.double },
    )

    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content

    private companion object {
        const val DIR_ENV = "OPENSENSOR_FIRMWARE_DIR"
        const val FIRMWARE = "opensensor-space-firmware"
        const val STAC = "tools/fixtures/stac"
        const val CASES = "collection_cases.json"
    }
}
