package space.opensensor.stac

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.model.ThingSite
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Collection rebuilt from each Thing's owner config, board template, footer and example Item equals
 * the example Collection of stac-opensensor v0.1.0 (commit
 * e9981360c2229a98d5659ef0038a3b6114953f73) as JSON values, as `scripts/check-profile.mjs` rebuilds it.
 * The fixtures and their source paths are listed in `fixtures/stac-opensensor/README.md`.
 */
class ThingCollectionsTest {
    @Test
    fun aRebuiltFixedCollectionEqualsTheExample() {
        assertSameCollection("collection-fixed.json", "owner-fixed.json", "footers/m5stack-cores3.json", FIXED_EXAMPLE)
    }

    @Test
    fun aRebuiltMovingCollectionEqualsTheExample() {
        assertSameCollection("collection-moving.json", "owner-moving.json", "footers/waveshare-esp32-s3-sim7670g.json", MOVING_EXAMPLE)
    }

    @Test
    fun theOwnerSiteGivesTheTitleDescriptionAndProducer() {
        val fixture = ThingOwner.parse(text("owner-fixed.json"))
        val site = ThingSite(
            title = fixture.title,
            provider = "Osu air sensor owner",
            url = "",
            description = fixture.description,
            deploymentId = "osu-roof-1",
        )
        val owner = ThingOwner.of(site, fixture.storage, HOST)
        assertEquals(fixture, owner.copy(columns = fixture.columns, scales = fixture.scales))
    }

    @Test
    fun anOwnerUrlIsTheProducersLinkAndEmptyValuesAreLeftOut() {
        val owner = ThingOwner.of(ThingSite(title = "", provider = "Osu school", url = "https://example.org/osu"), CollectionStorage.s3(PREFIX), HOST)
        assertNull(owner.title)
        assertNull(owner.description)
        assertEquals(listOf(StacProvider("Osu school", listOf("producer", "licensor"), "https://example.org/osu"), HOST), owner.providers)
        assertEquals(listOf(HOST), ThingOwner.of(ThingSite(provider = " "), CollectionStorage.s3(PREFIX), HOST).providers)
        val collection = build(owner)
        assertFalse("title" in collection)
        assertFalse("description" in collection)
    }

    @Test
    fun contactsAddTheContactsExtension() {
        val contact = buildJsonObject { put("name", "Osu school") }
        val collection = build(ThingOwner.of(ThingSite(provider = "Osu school"), CollectionStorage.s3(PREFIX), HOST).copy(contacts = JsonArray(listOf(contact))))
        val extensions = collection["stac_extensions"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(ThingCollections.EXTENSIONS, extensions)
        assertEquals(JsonArray(listOf(contact)), collection["contacts"])
        val none = build(ThingOwner.of(ThingSite(provider = "Osu school"), CollectionStorage.s3(PREFIX), HOST))
        assertEquals(ThingCollections.EXTENSIONS - ThingCollections.CONTACTS_EXTENSION, none["stac_extensions"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse("contacts" in none)
    }

    @Test
    fun scalesAreListedOnlyWhenAColumnNamesOne() {
        val titled = ThingOwner.of(ThingSite(provider = "Osu school"), CollectionStorage.s3(PREFIX), HOST)
            .copy(columns = mapOf("ambient_temperature_c" to ColumnLabel(title = "Air temperature")), scales = buildJsonObject { put("x", 1) })
        val collection = build(titled)
        assertFalse("opensensor:scales" in collection)
        val column = collection["item_assets"]!!.jsonObject["data"]!!.jsonObject["table:columns"]!!.jsonArray
            .map { it.jsonObject }.single { it["name"]!!.jsonPrimitive.content == "ambient_temperature_c" }
        assertEquals("Air temperature", column["title"]!!.jsonPrimitive.content)
    }

    @Test
    fun onlyTheScalesAColumnNamesAreListedTheOwnersOverTheTemplates() {
        fun scale(title: String) = buildJsonObject { put("title", title) }
        val scaled = ThingOwner.of(ThingSite(provider = "Osu school"), CollectionStorage.s3(PREFIX), HOST)
            .copy(columns = mapOf("ambient_temperature_c" to ColumnLabel(scale = "heat"), "relative_humidity_percent" to ColumnLabel(scale = "damp")))
        // A named scale that neither gives still lists the key, as buildCollection does.
        assertEquals(JsonObject(emptyMap()), build(scaled)["opensensor:scales"])
        val template = buildJsonObject {
            put("heat", scale("Template heat"))
            put("damp", scale("Template damp"))
            put("dust", scale("Template dust"))
        }
        val owner = scaled.copy(
            scales = buildJsonObject {
                put("heat", scale("Owner heat"))
                put("unused", scale("Unused"))
            }
        )
        val expected = buildJsonObject {
            put("heat", scale("Owner heat"))
            put("damp", scale("Template damp"))
        }
        assertEquals(expected, build(owner) { put(ThingCollections.SCALES, template) }["opensensor:scales"])
    }

    @Test
    fun theOwnersPrimaryWinsOverTheTemplates() {
        val owner = ThingOwner.of(ThingSite(provider = "Osu school"), CollectionStorage.s3(PREFIX), HOST)
        assertFalse("opensensor:primary" in build(owner))
        val fromTemplate = build(owner) { put(ThingCollections.PRIMARY, "ambient_temperature_c") }
        assertEquals("ambient_temperature_c", fromTemplate["opensensor:primary"]!!.jsonPrimitive.content)
        val fromOwner = build(owner.copy(primary = "relative_humidity_percent")) { put(ThingCollections.PRIMARY, "ambient_temperature_c") }
        assertEquals("relative_humidity_percent", fromOwner["opensensor:primary"]!!.jsonPrimitive.content)
        assertEquals("relative_humidity_percent", ThingOwner.parse("""{"prefix":"p","primary":"relative_humidity_percent"}""").primary)
    }

    @Test
    fun theOwnersDisplayHintsReplaceTheTemplatesKeyByKey() {
        val hints = """{"title":"Air","description":"Roof air","opensensor:title_i18n":{"ar":"الهواء"},"opensensor:description_i18n":{"ar":"هواء السطح"},""" +
            """"opensensor:decimals":1,"opensensor:group":"climate","opensensor:scale":"heat"}"""
        val owner = ThingOwner.parse("""{"prefix":"$PREFIX","columns":{"ambient_temperature_c":$hints}}""")
        val column = build(owner)["item_assets"]!!.jsonObject["data"]!!.jsonObject["table:columns"]!!.jsonArray
            .map { it.jsonObject }.single { it["name"]!!.jsonPrimitive.content == "ambient_temperature_c" }
        Json.parseToJsonElement(hints).jsonObject.forEach { (key, value) -> assertEquals(value, column[key], key) }
        assertEquals("ambient_temperature_c", column["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun providersAreCopiedAsTheOwnerGivesThem() {
        val given = Json.parseToJsonElement(
            """[{"name":"Osu school","description":"Runs the roof sensor","roles":["producer","licensor"],"url":"https://example.org/osu"},{"name":"Mirror"}]""",
        )
        val owner = ThingOwner.parse("""{"prefix":"$PREFIX","providers":$given}""")
        assertEquals("Runs the roof sensor", owner.providers.first().description)
        assertEquals(given, build(owner)["providers"])
        assertFailsWith<IllegalArgumentException> {
            ThingOwner.parse("""{"prefix":"$PREFIX","providers":[{"name":"Osu school","email":"a@example.org"}]}""")
        }
    }

    @Test
    fun anOwnerProviderFollowsStac() {
        val url = "https://例え.jp/a%20b?x=1#y\uD83D\uDE00"
        val roles = """["producer","licensor","processor","host"]"""
        assertEquals(url, ThingOwner.parse("""{"prefix":"p","providers":[{"name":"Osu","roles":$roles,"url":"$url"}]}""").providers.single().url)
        for (provider in listOf(
            """{"name":""}""",
            """{"name":"Osu","roles":["owner"]}""",
            """{"name":"Osu","url":""}""",
            """{"name":"Osu","url":"example.org"}""",
            """{"name":"Osu","url":"https://example.org/%ZZ"}""",
            """{"name":"Osu","url":"https://example.org/a b"}""",
            """{"name":"Osu","url":"例え:x"}""",
            """{"name":"Osu","url":"https://example.org/\u0085"}""",
            """{"name":"Osu","url":"https://example.org/\uD83D"}""",
        )) {
            assertFailsWith<IllegalArgumentException>(provider) { ThingOwner.parse("""{"prefix":"p","providers":[$provider]}""") }
        }
        assertFailsWith<IllegalArgumentException> { StacProvider("") }
        assertNull(ThingOwner.of(ThingSite(provider = "Osu", url = "example.org"), CollectionStorage.s3(PREFIX), HOST).providers.first().url)
    }

    @Test
    fun aTemplateHashThatIsNotSha256HexIsRefused() {
        val footer = assertNotNull(OpenSensorFooter.parse(json("footers/m5stack-cores3.json").toString()))
        assertNull(CollectionFooter.of(footer.copy(templateSha256 = "zz".repeat(32))))
    }

    @Test
    fun theTemplateLinkIsTheFooterTemplateHref() {
        val footerJson = json("footers/m5stack-cores3.json")
        val footer = assertNotNull(OpenSensorFooter.parse(footerJson.toString()))
        val href = footerJson["template"]!!.jsonObject["href"]!!.jsonPrimitive.content
        assertEquals(href, assertNotNull(CollectionFooter.of(footer)).templateHref)
        val moved = "https://example.org/moved/template.json"
        val built = ThingCollections.build(
            template = json(stacTemplatePath(footerJson)),
            footer = assertNotNull(CollectionFooter.of(footer.copy(templateHref = moved))),
            owner = ThingOwner.parse(text("owner-fixed.json")),
            ledger = assertNotNull(CollectionLedger.of(listOf(json(FIXED_EXAMPLE)))),
        )
        val template = built["links"]!!.jsonArray.map { it.jsonObject }.single {
            it["rel"]!!.jsonPrimitive.content == "describedby" && it["type"]!!.jsonPrimitive.content == "application/json"
        }
        assertEquals(moved, template["href"]!!.jsonPrimitive.content)
    }

    @Test
    fun aFooterWithoutATemplateHrefHasNoCollection() {
        val footer = assertNotNull(OpenSensorFooter.parse(json("footers/m5stack-cores3.json").toString()))
        assertNull(CollectionFooter.of(footer.copy(templateHref = null)))
    }

    @Test
    fun theLedgerIsTheEarliestStartAndTheUnionOfTheBoxes() {
        fun item(start: String, vararg bbox: Double) = buildJsonObject {
            put("bbox", JsonArray(bbox.map { JsonPrimitive(it) }))
            put("properties", buildJsonObject { put("start_datetime", start) })
        }
        val ledger = CollectionLedger.of(
            listOf(item("2026-10-24T13:15:00Z", 1.0, 2.0, 3.0, 4.0), item("2026-10-24T13:00:00.4Z", 0.5, 2.5, 2.0, 5.0)),
        )
        assertEquals(CollectionLedger("2026-10-24T13:00:00.4Z", listOf(0.5, 2.0, 3.0, 5.0)), ledger)
        assertNull(CollectionLedger.of(emptyList()))
        assertNull(CollectionLedger.of(listOf(buildJsonObject { put("properties", buildJsonObject { put("start_datetime", "x") }) })))
        // A start that is JSON null or a number is no start, never the text "null" or "1".
        val box = JsonArray(listOf(1.0, 2.0, 3.0, 4.0).map { JsonPrimitive(it) })
        for (start in listOf(JsonNull, JsonPrimitive(1))) {
            val item = buildJsonObject {
                put("bbox", box)
                put("properties", buildJsonObject { put("start_datetime", start) })
            }
            assertNull(CollectionLedger.of(listOf(item)), "start_datetime $start")
        }
    }

    @Test
    fun anOwnerConfigMayOnlyGiveAColumnDisplayHints() {
        for (column in listOf(
            """{"title":"A","unit":"K"}""",
            """{"opensensor:decimals":10}""",
            """{"opensensor:decimals":1.5}""",
            """{"opensensor:decimals":1.0000000000000001}""",
            """{"opensensor:decimals":1e400}""",
            """{"opensensor:decimals":"1"}""",
            """{"opensensor:decimals":-1}""",
            """{"opensensor:decimals":true}""",
            """{"opensensor:decimals":01}""",
            """{"opensensor:decimals":1.}""",
            """{"opensensor:decimals":+1}""",
            """{"opensensor:group":1}""",
            """{"opensensor:title_i18n":{"ar":1}}""",
            """{"title":""}""",
            """{"description":""}""",
            """{"opensensor:group":""}""",
            """{"opensensor:scale":""}""",
            """{"opensensor:title_i18n":{"ar":""}}""",
            """{"opensensor:description_i18n":{}}""",
            """{"opensensor:group":"climte"}""",
            """{"opensensor:scale":"Heat"}""",
            """{"opensensor:scale":"-heat"}""",
            """{"opensensor:title_i18n":{"":"Air"}}""",
            """{"opensensor:description_i18n":{"english":"Air"}}""",
            """{"description":[]}"""
        )) {
            assertFailsWith<IllegalArgumentException>(column) { ThingOwner.parse("""{"prefix":"p","columns":{"a":$column}}""") }
        }
        assertFailsWith<IllegalArgumentException> { ThingOwner.parse("""{"title":"no prefix"}""") }
        // JSON Schema takes any integral number as an integer, however it is spelled.
        for (decimals in listOf("1", "1.0", "1e0", "9", "0.5e1", "90e-1")) {
            ThingOwner.parse("""{"prefix":"p","columns":{"a":{"opensensor:decimals":$decimals}}}""")
        }
        ThingOwner.parse(
            """{"prefix":"p","columns":{"a":{"opensensor:group":"climate","opensensor:scale":"who.pm2_5-24h",""" +
                """"opensensor:title_i18n":{"ar":"هواء","en-US":"Air"}}}}""",
        )
    }

    @Test
    fun anOwnerMemberOfAnotherTypeIsRefused() {
        for (member in listOf(""""providers":{}""", """"columns":[]""", """"primary":1""", """"scales":[]""", """"contacts":{}""", """"providers":[{"name":"A","roles":"producer"}]""")) {
            assertFailsWith<IllegalArgumentException>(member) { ThingOwner.parse("""{"prefix":"p",$member}""") }
        }
        val missing = ThingOwner.parse("""{"prefix":"p"}""")
        val nulls = ThingOwner.parse("""{"prefix":"p","providers":null,"columns":null,"scales":null,"contacts":null}""")
        assertEquals(ThingOwner(null, null, emptyList(), CollectionStorage.s3("p")), missing)
        assertEquals(missing, nulls)
    }

    @Test
    fun anOwnerPrimaryIsNotEmpty() {
        assertFailsWith<IllegalArgumentException> { ThingOwner.parse("""{"prefix":"p","primary":""}""") }
        assertEquals("pm2_5", ThingOwner.parse("""{"prefix":"p","primary":"pm2_5"}""").primary)
    }

    @Test
    fun anOwnerScaleFollowsTheProfile() {
        val step = """{"upper":15,"label":"Good","color_hint":"00E400"}"""
        val good = """{"source":"https://www.who.int/","period":"PT24H","steps":[$step,{"upper":null,"label":{"ar":"سيئ","en":"Bad"}}]}"""
        ThingOwner.parse("""{"prefix":"p","scales":{"who.pm2_5-24h":$good}}""")
        ThingOwner.parse("""{"prefix":"p","scales":{"heat":{"source":"urn:x:heat","unit":"Cel","period":"P1D","guideline":25,"steps":[$step]}}}""")
        ThingOwner.parse("""{"prefix":"p","scales":{"heat":{"source":"https://example.org/caf%C3%A9?a=1#b","period":"P1D","steps":[$step]}}}""")
        for (scale in listOf(
            """"Heat":$good""",
            """"heat":[]""",
            """"heat":{"period":"PT24H","steps":[$step]}""",
            """"heat":{"source":"","period":"PT24H","steps":[$step]}""",
            """"heat":{"source":"who","period":"PT24H","steps":[$step]}""",
            """"heat":{"source":"https://example.org/%ZZ","period":"PT24H","steps":[$step]}""",
            """"heat":{"source":"https://example.org/%4","period":"PT24H","steps":[$step]}""",
            """"heat":{"source":"urn:x:<heat>","period":"PT24H","steps":[$step]}""",
            """"heat":{"source":"1urn:x","period":"PT24H","steps":[$step]}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[$step],"guideline":NaN}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[$step],"guideline":Infinity}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[$step],"guideline":1d}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[$step],"guideline":0x10}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[$step],"guideline":025}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[{"upper":NaN,"label":"Good"}]}""",
            """"heat":{"source":"urn:x","period":"24h","steps":[$step]}""",
            """"heat":{"source":"urn:x","period":"P","steps":[$step]}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[]}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[$step],"extra":1}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[$step],"unit":1}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[$step],"guideline":"25"}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[{"upper":"15","label":"Good"}]}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[{"label":"Good"}]}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[{"upper":1,"label":""}]}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[{"upper":1,"label":{"english":"Good"}}]}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[{"upper":1,"label":"Good","color_hint":"00e400"}]}""",
            """"heat":{"source":"urn:x","period":"PT24H","steps":[{"upper":1,"label":"Good","more":1}]}"""
        )) {
            assertFailsWith<IllegalArgumentException>(scale) { ThingOwner.parse("""{"prefix":"p","scales":{$scale}}""") }
        }
    }

    @Test
    fun aCollectionThatDiffersIsFound() {
        val expected = json("collection-fixed.json")
        val moved = JsonObject(expected + ("opensensor:mobility" to JsonPrimitive("moving")))
        assertEquals("$.opensensor:mobility", CanonicalJson.difference(expected, moved))
    }

    private fun assertSameCollection(collectionName: String, ownerName: String, footerName: String, itemName: String) {
        val expected = json(collectionName)
        val footerJson = json(footerName)
        val footer = assertNotNull(OpenSensorFooter.parse(footerJson.toString()))
        val built = ThingCollections.build(
            template = json(stacTemplatePath(footerJson)),
            footer = assertNotNull(CollectionFooter.of(footer)),
            owner = ThingOwner.parse(text(ownerName)),
            ledger = assertNotNull(CollectionLedger.of(listOf(json(itemName)))),
        )
        val at = CanonicalJson.difference(expected, built)
        assertNull(at, "rebuilt Collection differs at $at\n$built\nfrom the example\n$expected")
    }

    @Test
    fun theUploadTargetGivesTheGlobSchemesAndStorageExtension() {
        FirmwareStorageCases.cases.forEach { case ->
            val storage = assertNotNull(CollectionStorage.of(case.target), case.name)
            val collection = build(ThingOwner.of(ThingSite(provider = "Osu school"), storage, HOST))
            assertEquals("${case.glob}/thing=$THING/year=*/month=*/day=*/*.parquet", collection["partition:glob"]!!.jsonPrimitive.content, case.name)
            assertEquals(FirmwareStorageCases.parse(case.schemes), collection["storage:schemes"], case.name)
            val extensions = collection["stac_extensions"]!!.jsonArray.map { it.jsonPrimitive.content }
            // The board lists the Storage extension right after the Partition extension, and only with a scheme.
            val expected = ThingCollections.EXTENSIONS.filter { it != ThingCollections.CONTACTS_EXTENSION }.flatMap {
                if (it == ThingCollections.PARTITION_EXTENSION && case.schemes != null) listOf(it, CollectionStorage.EXTENSION) else listOf(it)
            }
            assertEquals(expected, extensions, case.name)
        }
    }

    @Test
    fun theV010PrefixFormNamesNoStorage() {
        val collection = build(ThingOwner.of(ThingSite(provider = "Osu school"), CollectionStorage.s3(PREFIX), HOST))
        assertNull(collection["storage:schemes"])
        assertFalse(collection["stac_extensions"]!!.jsonArray.any { it.jsonPrimitive.content == CollectionStorage.EXTENSION })
    }

    /** A Collection of the fixed example Thing for [owner], from its template with the members [template] adds. */
    private fun build(owner: ThingOwner, template: JsonObjectBuilder.() -> Unit = {}): JsonObject {
        val footerJson = json("footers/m5stack-cores3.json")
        val footer = assertNotNull(OpenSensorFooter.parse(footerJson.toString()))
        val ledger = assertNotNull(CollectionLedger.of(listOf(json(FIXED_EXAMPLE))))
        val collectionFooter = assertNotNull(CollectionFooter.of(footer))
        val board = JsonObject(json(stacTemplatePath(footerJson)) + buildJsonObject(template))
        return ThingCollections.build(board, collectionFooter, owner, ledger).also {
            val storage = owner.storage
            assertTrue(it["partition:glob"]!!.jsonPrimitive.content.startsWith("${storage.globScheme}://${storage.location}/thing=$THING/"))
        }
    }

    private fun text(path: String): String = stacFile(path).decodeToString()

    private fun json(path: String): JsonObject = Json.parseToJsonElement(text(path)).jsonObject

    private companion object {
        const val PREFIX = "walkthru-earth/opensensor-space"
        val HOST = StacProvider("Walkthru.Earth", listOf("host"), "https://walkthru.earth")
    }
}
