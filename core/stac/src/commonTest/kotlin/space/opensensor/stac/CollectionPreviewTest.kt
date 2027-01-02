package space.opensensor.stac

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.protocol.AzureTarget
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.SourceCoopTarget
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.model.ThingSite
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Cloud upload card preview (#266) holds the board's Collection as far as the owner config decides
 * it. Every member it names equals the same member of the stac-opensensor example Collection,
 * and it names every member but the template and ledger ones. A refused config names the page 11 reason.
 */
class CollectionPreviewTest {
    @Test
    fun theFixedExamplePreviewMatchesItsCollection() = assertPreviewMatches(Example.CORES3)

    @Test
    fun theMovingExamplePreviewMatchesItsCollection() = assertPreviewMatches(Example.WAVESHARE)

    @Test
    fun theEmailHostExamplePreviewMatchesItsCollection() = assertPreviewMatches(Example.CROWPANEL)

    @Test
    fun theFactsNameTheTitleTheHostTheMirrorTheStorageAndTheLicense() {
        val ready = assertIs<CollectionPreview.Ready>(CollectionPreview.of(owner(SITE, MIRROR), THING, OpenSensorFooter.Mobility.FIXED))
        assertEquals("Osu roof air", ready.title)
        assertEquals("Osu school", ready.producer?.name)
        assertEquals("Walkthru.Earth", ready.host.name)
        assertEquals("https://walkthru.earth", ready.host.url)
        assertEquals("https://opensensor.space", ready.mirrorOf)
        assertEquals("s3://osu-air/dev/", ready.location)
        assertEquals("CC-BY-4.0", ready.license)
        assertEquals("s3://osu-air/dev/thing=$THING/year=*/month=*/day=*/*.parquet", ready.json["partition:glob"]?.jsonPrimitive?.content)
        assertEquals(THING, ready.json["id"]?.jsonPrimitive?.content)
        assertEquals("fixed", ready.json["opensensor:mobility"]?.jsonPrimitive?.content)
        assertTrue(links(ready.json).any { it["rel"]?.jsonPrimitive?.content == "via" })
    }

    @Test
    fun aMirrorSourceThatNamesAStandInHrefKeepsItsViaLink() {
        for (source in listOf("https://stand-in.invalid/template.json", "https://stand-in.invalid/dictionary.txt")) {
            val ready = assertIs<CollectionPreview.Ready>(CollectionPreview.of(owner(SITE, MIRROR.copy(sourceUrl = source)), THING, null))
            val via = links(ready.json).filter { it["rel"]?.jsonPrimitive?.content == "via" }
            assertEquals(listOf(source), via.map { it["href"]?.jsonPrimitive?.content }, source)
        }
    }

    @Test
    fun anOwnerWhoHostsIsNoMirror() {
        val ready = assertIs<CollectionPreview.Ready>(CollectionPreview.of(owner(SITE, OWN_HOST), THING, OpenSensorFooter.Mobility.MOVING))
        assertEquals("Osu school", ready.host.name)
        assertEquals("https://example.org/osu", ready.host.url)
        assertNull(ready.mirrorOf)
        assertFalse(links(ready.json).any { it["rel"]?.jsonPrimitive?.content == "via" })
        assertEquals("moving", ready.json["opensensor:mobility"]?.jsonPrimitive?.content)
    }

    @Test
    fun eachPage11ReasonIsTheRefusal() {
        assertEquals(CollectionPreview.Refused(CollectionState.NO_PROVIDER), CollectionPreview.of(owner(SITE.copy(provider = ""), OWN_HOST), THING, null))
        assertEquals(CollectionPreview.Refused(CollectionState.NO_HOST_URL), CollectionPreview.of(owner(SITE.copy(url = ""), OWN_HOST), THING, null))
        assertEquals(CollectionPreview.Refused(CollectionState.NO_HOST_URL), CollectionPreview.of(owner(SITE, MIRROR.copy(hostUrl = "")), THING, null))
        assertEquals(CollectionPreview.Refused(CollectionState.NO_SOURCE_URL), CollectionPreview.of(owner(SITE, MIRROR.copy(sourceUrl = "")), THING, null))
    }

    @Test
    fun anOwnerEditChangesThePreview() {
        val before = assertIs<CollectionPreview.Ready>(CollectionPreview.of(owner(SITE, OWN_HOST), THING, null))
        val after = assertIs<CollectionPreview.Ready>(CollectionPreview.of(owner(SITE.copy(title = "Osu yard air"), OWN_HOST), THING, null))
        assertEquals("Osu roof air", before.json["title"]?.jsonPrimitive?.content)
        assertEquals("Osu yard air", after.json["title"]?.jsonPrimitive?.content)
        assertEquals("Osu yard air", after.title)
        val moved = assertIs<CollectionPreview.Ready>(CollectionPreview.of(owner(SITE, OWN_HOST.copy(prefix = "air/osu")), THING, null))
        assertEquals("s3://osu-air/air/osu/", moved.location)
    }

    @Test
    fun aBlankTitleOrDescriptionIsLeftToTheBoard() {
        val ready = assertIs<CollectionPreview.Ready>(CollectionPreview.of(owner(SITE.copy(title = " \u3000", description = ""), OWN_HOST), THING, null))
        assertNull(ready.title)
        assertNull(ready.json["title"])
        assertNull(ready.json["description"])
        val text = ready.json.toString()
        assertFalse("stand in" in text, text)
        assertFalse("stand-in" in text, text)
        assertFalse("00000000-0000" in text, text)
    }

    @Test
    fun anUnknownThingOrMobilityIsLeftOut() {
        val ready = assertIs<CollectionPreview.Ready>(CollectionPreview.of(owner(SITE, OWN_HOST), "not-a-uuid", null))
        assertNull(ready.json["id"])
        assertNull(ready.json["partition:glob"])
        assertNull(ready.json["opensensor:mobility"])
        assertEquals("hive", ready.json["partition:scheme"]?.jsonPrimitive?.content)
        assertFalse("00000000-0000" in ready.json.toString())
    }

    @Test
    fun aTitleTheBoardWriterRefusesIsNotWritten() {
        assertEquals(CollectionPreview.NotWritten, CollectionPreview.of(owner(SITE.copy(title = "Osu\u0007roof"), OWN_HOST), THING, null))
    }

    @Test
    fun noPreviewNamesAKey() {
        val targets = listOf(
            OWN_HOST.copy(s3 = OWN_HOST.s3!!.copy(keyIdSet = true, secretSet = true)),
            UploadTarget(kind = UploadKind.SOURCE_COOP, sourceCoop = SourceCoopTarget(account = "osu", product = "air", keySet = true), endpoint = "", prefix = ""),
            UploadTarget(kind = UploadKind.AZURE_SAS, azure = AzureTarget(account = "osuair", container = "air", sasSet = true, sasExpiry = 1_900_000_000), endpoint = "", prefix = ""),
        )
        for (target in targets) {
            val ready = assertIs<CollectionPreview.Ready>(CollectionPreview.of(owner(SITE, target), THING, null), "$target")
            val keys = keysOf(ready.json)
            val secretish = keys.filter { k -> listOf("key_id", "access_key", "secret", "sas", "token", "password", "sck").any { it in k.lowercase() } }
            assertTrue(secretish.isEmpty(), "preview names $secretish")
        }
    }

    private fun assertPreviewMatches(example: Example) {
        val expected = example.collection()
        val footer = assertNotNull(OpenSensorFooter.parse(example.footerJson().toString()))
        val preview = assertIs<CollectionPreview.Ready>(CollectionPreview.of(example.owner(), footer.thingId, footer.mobility))
        assertEquals(expected.keys - CollectionPreview.LEFT_OUT, preview.json.keys, "$example members")
        assertEquals(expected.keys.filter { it in preview.json }, preview.json.keys.toList(), "$example member order")
        for ((key, value) in preview.json) {
            if (key == "links") continue
            // The newest file decides the version in the two stac-opensensor URLs, which the card does not hold.
            val board = assertNotNull(expected[key]).let { if (key == "stac_extensions") Json.parseToJsonElement("$it".replace("/v${footer.version}/", "/v0.2.0/")) else it }
            val at = CanonicalJson.difference(board, value)
            assertNull(at, "$example $key differs at $at")
        }
        val boardOnly = expected["links"]!!.let { it as JsonArray }.map { it.jsonObject }.filterNot { link ->
            val rel = link["rel"]?.jsonPrimitive?.content
            val type = link["type"]?.jsonPrimitive?.content
            rel == "child" || (rel == "describedby" && type != "text/markdown")
        }
        assertNull(CanonicalJson.difference(JsonArray(boardOnly), JsonArray(links(preview.json))), "$example links")
    }

    private fun links(json: JsonObject) = (json["links"] as JsonArray).map { it.jsonObject }

    private fun keysOf(e: JsonElement): List<String> = when (e) {
        is JsonObject -> e.keys.toList() + e.values.flatMap(::keysOf)
        is JsonArray -> e.flatMap(::keysOf)
        is JsonPrimitive -> emptyList()
    }

    private fun owner(site: ThingSite, target: UploadTarget) = assertNotNull(ThingOwner.of(site, target), "$target")

    private enum class Example(val thing: String, val board: String) {
        CORES3("3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13", "m5stack-cores3"),
        WAVESHARE("7c1e4b9a-3d52-4f86-a0b7-e9d2c5f81a46", "waveshare-esp32-s3-sim7670g"),
        CROWPANEL("b4d9e2a7-5c31-4f08-9e6a-1a7c3f2d8e54", "elecrow-crowpanel-epaper-42"),
        ;

        fun collection() = json("$SPEC/examples/thing=$thing/collection.json")

        fun ownerJson() = json("$SPEC/fixtures/thing=$thing/owner.json")

        fun owner() = ThingOwner.parse(text("$SPEC/fixtures/thing=$thing/owner.json"), assertNotNull(OwnerTargets.storage(ownerJson()), "$this target"))

        fun footerJson() = json("$SPEC/footers/$board.json")
    }

    private companion object {
        const val SPEC = "spec"
        const val THING = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
        val SITE = ThingSite(title = "Osu roof air", provider = "Osu school", url = "https://example.org/osu", description = "Air on the school roof.")
        val OWN_HOST = UploadTarget(
            kind = UploadKind.S3,
            s3 = S3Target(flavor = S3Flavor.AWS, region = "eu-central-1", bucket = "osu-air", style = S3Style.VIRTUAL),
            endpoint = "",
            prefix = "dev",
            hostName = "",
            hostUrl = "",
            sourceUrl = "",
        )
        val MIRROR = OWN_HOST.copy(hostName = "Walkthru.Earth", hostUrl = "https://walkthru.earth", sourceUrl = "https://opensensor.space")

        fun text(path: String): String = stacFile(path).decodeToString()

        fun json(path: String): JsonObject = Json.parseToJsonElement(text(path)).jsonObject
    }
}
