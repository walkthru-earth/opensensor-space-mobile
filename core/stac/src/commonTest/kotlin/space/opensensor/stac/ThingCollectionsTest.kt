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
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.SourceCoopTarget
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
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
 * the example Collection of stac-opensensor as JSON
 * values, as `scripts/check-profile.mjs` rebuilds it. The fixtures are under `fixtures/stac-opensensor/spec`,
 * at their paths in that repository. `FirmwareCollectionCasesTest` runs the firmware's own cases on the JVM.
 */
class ThingCollectionsTest {
    @Test
    fun theFixedExampleCollectionIsRebuilt() = assertSameCollection(Example.CORES3)

    @Test
    fun theMovingExampleCollectionIsRebuilt() = assertSameCollection(Example.WAVESHARE)

    @Test
    fun theCrowPanelExampleCollectionWithAnEmailHostIsRebuilt() = assertSameCollection(Example.CROWPANEL)

    @Test
    fun theOwnerSiteAndAMirrorTargetGiveTheExampleOwner() {
        val example = Example.CORES3
        val fixture = example.owner()
        val site = ThingSite(title = fixture.title, provider = "Osu air sensor owner", url = "", description = fixture.description, deploymentId = "osu-roof-1")
        val target = assertNotNull(OwnerTargets.uploadTarget(example.ownerJson()["target"]!!.jsonObject))
            .copy(hostName = "Source Cooperative", hostUrl = "https://source.coop/walkthru-earth/opensensor-space", sourceUrl = "https://opensensor.space")
        val owner = assertNotNull(ThingOwner.of(site, target))
        assertEquals(fixture, owner.copy(columns = fixture.columns, scales = fixture.scales))
    }

    @Test
    fun anOwnerWhoHostsIsProducerLicensorAndHost() {
        val example = Example.WAVESHARE
        val fixture = example.owner()
        val site = ThingSite(title = fixture.title, provider = "Cairo bike sensor owner", url = "https://example.com/cairo-bike-sensor", description = fixture.description)
        val target = assertNotNull(OwnerTargets.uploadTarget(example.ownerJson()["target"]!!.jsonObject)).copy(hostName = "", hostUrl = "", sourceUrl = "")
        val owner = assertNotNull(ThingOwner.of(site, target))
        assertEquals(fixture, owner.copy(columns = fixture.columns, scales = fixture.scales))
        assertNull(ThingCollections.refusal(owner))
    }

    @Test
    fun theOwnerConfigRefusesWhatPage11Reports() {
        val target = UploadTarget(
            kind = UploadKind.SOURCE_COOP,
            sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "opensensor-space"),
            prefix = "",
            hostName = "",
            hostUrl = "",
            sourceUrl = "",
        )
        fun refusal(site: ThingSite, t: UploadTarget = target) = ThingCollections.refusal(assertNotNull(ThingOwner.of(site, t)))
        assertEquals(CollectionState.NO_PROVIDER, refusal(ThingSite(url = "https://example.org/osu")))
        assertEquals(CollectionState.NO_HOST_URL, refusal(ThingSite(provider = "Osu school")))
        assertNull(refusal(ThingSite(provider = "Osu school", url = "https://example.org/osu")))
        val hosted = target.copy(hostName = "Walkthru.Earth", hostUrl = "https://walkthru.earth")
        assertEquals(CollectionState.NO_SOURCE_URL, refusal(ThingSite(provider = "Osu school"), hosted))
        assertNull(refusal(ThingSite(provider = "Osu school"), hosted.copy(sourceUrl = "https://opensensor.space")))
        // A host of the owner's own name, trimmed as JavaScript trims and ASCII case folded, needs no source.
        assertNull(refusal(ThingSite(provider = " walkthru.EARTH\u3000"), hosted))
        assertNull(ThingOwner.of(ThingSite(provider = "Osu school"), target.copy(prefix = null)))
    }

    @Test
    fun oneMirrorNameRuleGivesThePage11ReasonAndTheViaLink() {
        // Firmware os_js_text.h js::same_provider_name, the one rule of page 11, up.commit and the
        // Collection writer (#287). The names are tools/test_upload.cpp kMirrorNames, with the owner
        // "Walkthru Earth" as the producer and each name as the host.
        val names = listOf(
            " walkthru EARTH " to true,
            "\tWalkthru Earth\t" to true,
            "walkthru earth\u3000" to true,
            "\u00a0Walkthru Earth" to true,
            "Walkthru Earth\ufeff" to true,
            "\u2028WALKTHRU earth\u2029" to true,
            "\u2000\u200aWalkthru Earth\u202f\u205f\u1680" to true,
            "\n\u000b\u000c\rWalkthru Earth" to true,
            // Not ECMAScript spaces, or a space inside the name.
            "Walkthru Earth\u200b" to false,
            "Walkthru Earth\u0085" to false,
            "Walkthru Earth\u180e" to false,
            "Walkthru\u3000Earth" to false,
            "Walkthru Earth Network" to false,
        )
        // A hand copy of firmware tools/test_upload.cpp kMirrorNames at 60502ebc (the rule is
        // os_js_text.h js::same_provider_name), 13 names. A dropped case fails here.
        assertEquals(13, names.size)
        val target = UploadTarget(
            kind = UploadKind.SOURCE_COOP,
            sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "opensensor-space"),
            prefix = "",
            hostUrl = "https://walkthru.earth",
            sourceUrl = "",
        )
        val site = ThingSite(provider = "Walkthru Earth")
        for ((host, owners) in names) {
            val owner = assertNotNull(ThingOwner.of(site, target.copy(hostName = host)), host)
            assertEquals(!owners, ThingCollections.isMirror(owner.providers), host)
            // With no source a mirror is refused and the owner's own host is not.
            assertEquals(if (owners) null else CollectionState.NO_SOURCE_URL, ThingCollections.refusal(owner), host)
            assertEquals(owners, buildOrNull(owner) != null, host)
            // With a source both are built, and only the mirror links it.
            val sourced = assertNotNull(ThingOwner.of(site, target.copy(hostName = host, sourceUrl = SOURCE)), host)
            assertNull(ThingCollections.refusal(sourced), host)
            assertEquals(!owners, build(sourced).links().any { it["rel"]!!.jsonPrimitive.content == "via" }, host)
        }
    }

    @Test
    fun aBlankTitleOrDescriptionGivesTheTemplates() {
        val template = Example.CORES3.template()
        val templateTitle = template["title"]!!.jsonPrimitive.content
        // JavaScript trim() drops every one of these, so each is blank.
        val blank = owner().copy(title = " \u00a0\u3000\ufeff\u2028\u2029\u000b\u000c\u1680\u2000\u200a\u202f\u205f", description = "\t\r\n")
        val built = build(blank)
        assertEquals(templateTitle, built["title"]!!.jsonPrimitive.content)
        assertEquals("A fixed Thing, $templateTitle. Each Item is one Parquet file of 10 second samples.", built["description"]!!.jsonPrimitive.content)
        assertEquals(built, build(blank.copy(title = null, description = null)))
        // U+180E is no space since Unicode 6.3, so trim() keeps it. A title that is not blank is written
        // as it is, spaces included.
        val kept = " \u180e Bike "
        assertEquals(kept, build(blank.copy(title = kept))["title"]!!.jsonPrimitive.content)
        // U+001C is no ECMAScript space either, so the title is not blank, and the board refuses its
        // control character.
        assertNull(buildOrNull(blank.copy(title = "\u001c")))
    }

    @Test
    fun theDescriptionNamesTheMobilityAndASampleIntervalJavaScriptPrintsAsWritten() {
        val moving = assertNotNull(OpenSensorFooter.parse(Example.CORES3.footerJson().toString())).copy(mobility = OpenSensorFooter.Mobility.MOVING)
        val built = assertNotNull(ThingCollections.build(Example.CORES3.template(), assertNotNull(CollectionFooter.of(moving)), owner(), Example.CORES3.ledger()))
        assertTrue(built["description"]!!.jsonPrimitive.content.startsWith("A moving Thing, "))
        assertEquals("moving", built["opensensor:mobility"]!!.jsonPrimitive.content)
        val half = build(owner()) { put("opensensor:sample_interval_s", 0.5) }
        assertTrue(half["description"]!!.jsonPrimitive.content.endsWith(" 0.5 second samples."))
        for (interval in listOf("10.0", "1e1", "\"10\"")) {
            assertFailsWith<IllegalArgumentException>(interval) {
                build(owner()) { put("opensensor:sample_interval_s", Json.parseToJsonElement(interval)) }
            }
        }
    }

    @Test
    fun theHostIsListedLastAndTheOthersKeepTheOwnersOrder() {
        val processor = StacProvider("Cairo cycling club", listOf("processor"), "https://example.org/club")
        val built = build(owner().copy(providers = listOf(HOST, PRODUCER, processor)))
        assertEquals(JsonArray(listOf(PRODUCER, processor, HOST).map { it.json() }), built["providers"])
    }

    @Test
    fun aMirrorLinksItsSourceAndAnOfficialCollectionDoesNot() {
        val mirror = build(owner())
        assertEquals(
            buildJsonObject {
                put("rel", "via")
                put("href", SOURCE)
                put("type", "text/html")
                put("title", "Thing source")
            },
            mirror.links().single { it["rel"]!!.jsonPrimitive.content == "via" },
        )
        // The host of the producer's name, after a JavaScript trim() and an ASCII case fold, is no mirror.
        val named = owner().copy(providers = listOf(PRODUCER, HOST.copy(name = "\u3000 OSU SCHOOL\t")))
        assertTrue(build(named).links().none { it["rel"]!!.jsonPrimitive.content == "via" })
        // Letters past ASCII are not folded, as on the board, so this pair is a mirror.
        val accented = owner().copy(providers = listOf(PRODUCER.copy(name = "École"), HOST.copy(name = "éCOLE")))
        assertTrue(ThingCollections.isMirror(accented.providers))
        assertTrue(build(accented).links().any { it["rel"]!!.jsonPrimitive.content == "via" })
        // An official Collection never publishes a source_url.
        val official = owner().copy(providers = listOf(StacProvider("Osu school", listOf("producer", "licensor", "host"), "https://example.org/osu")))
        assertTrue(build(official).links().none { it["rel"]!!.jsonPrimitive.content == "via" })
    }

    @Test
    fun anOwnerConfigThatBreaksTheProviderRulesGivesNoCollection() {
        fun refused(owner: ThingOwner): CollectionState? = ThingCollections.refusal(owner).also {
            assertEquals(it == null, buildOrNull(owner) != null, owner.toString())
        }
        assertNull(refused(owner()))
        assertEquals(CollectionState.NO_PROVIDER, refused(owner().copy(providers = listOf(HOST))))
        assertEquals(CollectionState.NO_HOST_URL, refused(owner().copy(providers = listOf(PRODUCER))))
        assertEquals(CollectionState.NO_HOST_URL, refused(owner().copy(providers = listOf(PRODUCER, HOST, HOST.copy(name = "Second host")))))
        assertEquals(CollectionState.NO_HOST_URL, refused(owner().copy(providers = listOf(PRODUCER, HOST.copy(url = null)))))
        assertEquals(CollectionState.NO_HOST_URL, refused(owner().copy(providers = listOf(PRODUCER, HOST.copy(url = "urn:x:host")))))
        assertEquals(CollectionState.NO_HOST_URL, refused(owner().copy(providers = listOf(PRODUCER, HOST.copy(url = null, email = "data at example.org")))))
        assertNull(refused(owner().copy(providers = listOf(PRODUCER, HOST.copy(url = null, email = "data@example.org")))))
        assertNull(refused(owner().copy(providers = listOf(PRODUCER, HOST.copy(url = "http://walkthru.earth")))))
        for (source in listOf(null, "", "http://opensensor.space", "https:///opensensor", "https://?x", "https://#x", "HTTPS://opensensor.space")) {
            assertEquals(CollectionState.NO_SOURCE_URL, refused(owner().copy(sourceUrl = source)), source)
        }
        assertNull(refused(owner().copy(sourceUrl = "https://ridge-air.example.org/things/b4d9?view=all#top")))
    }

    @Test
    fun oneChildLinkNamesEachYearFromTheStartThroughUpdated() {
        val ledger = CollectionLedger("2025-12-31T23:45:00.412305Z", "2027-01-01T00:00:45Z", listOf(0.0, 0.0, 1.0, 1.0))
        val built = assertNotNull(ThingCollections.build(Example.CORES3.template(), Example.CORES3.footer(), owner(), ledger))
        val children = built.links().filter { it["rel"]!!.jsonPrimitive.content == "child" }
        assertEquals((2025..2027).map { "./year=$it/catalog.json" }, children.map { it["href"]!!.jsonPrimitive.content })
        assertEquals((2025..2027).map { "Files of $it" }, children.map { it["title"]!!.jsonPrimitive.content })
        assertEquals("2027-01-01T00:00:45Z", built["updated"]!!.jsonPrimitive.content)
        assertEquals("license", built.links()[built.links().indexOf(children.first()) - 1]["rel"]!!.jsonPrimitive.content)
    }

    @Test
    fun everyCollectionNamesItsThumbnailReadmeAndAgents() {
        val built = build(owner())
        assertEquals(buildJsonObject { put("thumbnail", ThingCollections.THUMBNAIL) }, built["assets"])
        assertEquals(
            listOf("root", "parent", "describedby", "agents", "describedby", "describedby", "via", "license", "child"),
            built.links().map { it["rel"]!!.jsonPrimitive.content },
        )
        assertEquals("./README.md", built.links()[2]["href"]!!.jsonPrimitive.content)
        assertEquals("./AGENTS.md", built.links()[3]["href"]!!.jsonPrimitive.content)
    }

    @Test
    fun theLedgerIsTheEarliestStartTheLatestEndAndTheUnionOfTheBoxes() {
        fun item(start: String, end: String, vararg bbox: Double) = buildJsonObject {
            put("bbox", JsonArray(bbox.map { JsonPrimitive(it) }))
            put(
                "properties",
                buildJsonObject {
                    put("start_datetime", start)
                    put("end_datetime", end)
                },
            )
        }
        // 13:00:00Z sorts after 13:00:00.5Z as text but comes first as an instant.
        val ledger = CollectionLedger.of(
            listOf(
                item("2026-10-24T13:00:00.5Z", "2026-10-24T13:14:50.9Z", 1.0, 2.0, 3.0, 4.0),
                item("2026-10-24T13:00:00Z", "2026-10-24T13:14:50Z", 0.5, 2.5, 2.0, 5.0),
                item("2026-10-24T13:00:01Z", "2026-10-24T13:14:51Z", 0.7, 2.5, 2.0, 4.5),
            ),
        )
        assertEquals(CollectionLedger("2026-10-24T13:00:00Z", "2026-10-24T13:14:51Z", listOf(0.5, 2.0, 3.0, 5.0)), ledger)
        assertNull(CollectionLedger.of(emptyList()))
        val box = doubleArrayOf(1.0, 2.0, 3.0, 4.0)
        assertNull(CollectionLedger.of(listOf(item("2026-10-24T13:00:01Z", "2026-10-24T13:00:00Z", *box))), "an end before its start")
        for (bad in listOf("x", "2026-10-24T13:00:00", "2026-10-24T13:00:00+00:00", "2026-02-30T13:00:00Z", "2026-10-24T24:00:00Z", "2026-10-24T13:00:00.1234567Z")) {
            assertNull(CollectionLedger.of(listOf(item(bad, "2026-10-24T13:14:50Z", *box))), bad)
        }
        // A start or end that is JSON null or a number is no instant, never the text "null" or "1".
        for (value in listOf(JsonNull, JsonPrimitive(1))) {
            val item = buildJsonObject {
                put("bbox", JsonArray(box.map { JsonPrimitive(it) }))
                put(
                    "properties",
                    buildJsonObject {
                        put("start_datetime", value)
                        put("end_datetime", "2026-10-24T13:14:50Z")
                    },
                )
            }
            assertNull(CollectionLedger.of(listOf(item)), "start_datetime $value")
        }
        assertFailsWith<IllegalArgumentException> { CollectionLedger("2026-10-24T13:00:01Z", "2026-10-24T13:00:00Z", box.toList()) }
        // Each Item keeps the firmware extent_of limits (BadFile, TimeRange), even next to a good one.
        val good = item("2026-10-24T13:00:00Z", "2026-10-24T13:14:50Z", *box)
        for (bad in listOf(
            item("2026-10-24T13:00:00Z", "2026-10-24T13:14:50Z", 3.0, 2.0, 1.0, 4.0),
            item("2026-10-24T13:00:00Z", "2026-10-24T13:14:50Z", 1.0, 4.0, 3.0, 2.0),
            item("2026-10-24T13:00:00Z", "2026-10-24T13:14:50Z", -181.0, 2.0, 3.0, 4.0),
            item("2026-10-24T13:00:00Z", "2026-10-24T13:14:50Z", 1.0, 2.0, 3.0, 91.0),
            item("2100-01-01T00:00:00Z", "2100-01-01T00:00:00Z", *box),
            item("2099-12-31T23:59:59Z", "2100-01-01T00:00:00Z", *box),
            item("1969-12-31T23:59:59.999999Z", "2026-10-24T13:14:50Z", *box),
        )) {
            assertNull(CollectionLedger.of(listOf(bad)), bad.toString())
            assertNull(CollectionLedger.of(listOf(good, bad)), bad.toString())
        }
        val edge = CollectionLedger.of(listOf(item("1970-01-01T00:00:00Z", "2099-12-31T23:59:59.999999Z", -180.0, -90.0, 180.0, 90.0)))
        assertEquals(CollectionLedger("1970-01-01T00:00:00Z", "2099-12-31T23:59:59.999999Z", listOf(-180.0, -90.0, 180.0, 90.0)), edge)
        for ((start, end, bbox) in listOf(
            Triple("2026-10-24T13:00:00Z", "2026-10-24T13:14:50Z", listOf(3.0, 2.0, 1.0, 4.0)),
            Triple("2026-10-24T13:00:00Z", "2026-10-24T13:14:50Z", listOf(1.0, 2.0, Double.POSITIVE_INFINITY, 4.0)),
            Triple("2100-01-01T00:00:00Z", "2100-01-01T00:00:00Z", box.toList()),
            Triple("1969-12-31T23:59:59Z", "2026-10-24T13:14:50Z", box.toList()),
        )) {
            assertFailsWith<IllegalArgumentException>("$start $end $bbox") { CollectionLedger(start, end, bbox) }
        }
    }

    @Test
    fun theLedgerOfUploadedFilesIsTheBoardExtent() {
        fun file(name: String, start: Long, end: Long, vararg bbox: Double) = UploadedFile(name, start, start, end, bbox.toList())
        val ledger = CollectionLedger.ofFiles(
            listOf(file("a", 1_792_846_800_000_000, 1_792_847_690_000_000, 1.0, 2.0, 3.0, 4.0), file("b", 1_792_846_799_999_999, 1_792_847_690_000_001, 0.5, 2.5, 2.0, 5.0)),
        )
        assertEquals(CollectionLedger("2026-10-24T12:59:59.999999Z", "2026-10-24T13:14:50.000001Z", listOf(0.5, 2.0, 3.0, 5.0)), ledger)
        assertNull(CollectionLedger.ofFiles(emptyList()))
        val box = doubleArrayOf(1.0, 2.0, 3.0, 4.0)
        for (bad in listOf(
            file("", 0, 1, *box),
            file("a", 2, 1, *box),
            file("a", -1, 1, *box),
            file("a", 0, 4_102_444_800_000_000, *box),
            file("a", 0, 1, Double.NaN, 2.0, 3.0, 4.0),
            file("a", 0, 1, -181.0, 2.0, 3.0, 4.0),
            file("a", 0, 1, 1.0, 2.0, 181.0, 4.0),
            file("a", 0, 1, 3.0, 2.0, 1.0, 4.0),
            file("a", 0, 1, 1.0, -91.0, 3.0, 4.0),
            file("a", 0, 1, 1.0, 2.0, 3.0, 91.0),
            file("a", 0, 1, 1.0, 4.0, 3.0, 2.0),
        )) {
            assertNull(CollectionLedger.ofFiles(listOf(file("ok", 0, 1, *box), bad)), bad.toString())
        }
        assertEquals("2099-12-31T23:59:59.999999Z", CollectionLedger.ofFiles(listOf(file("a", 0, 4_102_444_799_999_999, *box)))?.end)
    }

    @Test
    fun theNewestFileIsTheLaterWindowThenTheLaterEndThenTheGreaterName() {
        fun file(name: String, window: Long, end: Long) = UploadedFile(name, window, 0, end, listOf(0.0, 0.0, 0.0, 0.0))
        assertNull(UploadedFile.latest(emptyList()))
        assertEquals(1, UploadedFile.latest(listOf(file("b", 1, 9), file("a", 2, 1))))
        assertEquals(0, UploadedFile.latest(listOf(file("a", 1, 9), file("b", 1, 8))))
        assertEquals(1, UploadedFile.latest(listOf(file("a", 1, 9), file("b", 1, 9))))
        // UTF-8 byte order. U+1F600 (F0 9F 98 80) is greater than U+FF41 (EF BD 81), though its UTF-16 lead
        // unit D83D is less than FF41.
        assertEquals(1, UploadedFile.latest(listOf(file("\uFF41", 1, 9), file("\uD83D\uDE00", 1, 9))))
        assertEquals(0, UploadedFile.latest(listOf(file("\uD83D\uDE00", 1, 9), file("\uFF41", 1, 9))))
        // Equal files keep the first.
        assertEquals(0, UploadedFile.latest(listOf(file("a", 1, 9), file("a", 1, 9))))
    }

    @Test
    fun theCollectionFollowsTheVersionAndThePlacementOfItsNewestFile() {
        val example = Example.CORES3
        val parsed = assertNotNull(OpenSensorFooter.parse(example.footerJson().toString()))
        fun collection(footer: OpenSensorFooter): JsonObject =
            assertNotNull(ThingCollections.build(example.template(), assertNotNull(CollectionFooter.of(footer)), owner(), example.ledger()))
        fun urls(collection: JsonObject) = collection["stac_extensions"]!!.jsonArray.map { it.jsonPrimitive.content }.takeLast(2)
        val base = "https://walkthru-earth.github.io/stac-opensensor"
        val old = collection(parsed.copy(version = "0.2.0", placement = null))
        assertEquals(listOf("$base/v0.2.0/schema.json", "$base/v0.2.0/profile.json"), urls(old))
        assertFalse("opensensor:placement" in old)
        val fixed = parsed.copy(version = "0.2.1", placement = OpenSensorFooter.Placement.INDOOR)
        val new = collection(fixed)
        assertEquals(listOf("$base/v0.2.1/schema.json", "$base/v0.2.1/profile.json"), urls(new))
        assertEquals("indoor", new["opensensor:placement"]!!.jsonPrimitive.content)
        val keys = new.keys.toList()
        assertEquals(keys.indexOf("opensensor:mobility") + 1, keys.indexOf("opensensor:placement"), "right after the mobility")
        assertEquals("outdoor", collection(fixed.copy(placement = OpenSensorFooter.Placement.OUTDOOR))["opensensor:placement"]!!.jsonPrimitive.content)
        assertFalse("opensensor:placement" in collection(fixed.copy(placement = null)))
        assertFalse("opensensor:placement" in collection(fixed.copy(mobility = OpenSensorFooter.Mobility.MOVING)))
        // A footer built without a version, which no parsed one is, gives no Collection.
        assertNull(CollectionFooter.of(fixed.copy(version = null)))
    }

    @Test
    fun contactsAddTheContactsExtensionBeforePortolan() {
        val contact = buildJsonObject { put("name", "Osu school") }
        val collection = build(owner().copy(contacts = JsonArray(listOf(contact))))
        val extensions = collection["stac_extensions"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(ThingCollections.extensions(Example.CORES3.footer().version), extensions)
        assertEquals(JsonArray(listOf(contact)), collection["contacts"])
        val none = build(owner())
        assertEquals(ThingCollections.extensions(Example.CORES3.footer().version) - ThingCollections.CONTACTS_EXTENSION, none["stac_extensions"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse("contacts" in none)
    }

    @Test
    fun scalesAreListedOnlyWhenAColumnNamesOne() {
        val titled = owner().copy(columns = mapOf("imu_temperature_c" to ColumnLabel(title = "Air temperature")), scales = buildJsonObject { put("x", buildJsonObject { put("title", "X") }) })
        val collection = build(titled, bare = true)
        assertFalse("opensensor:scales" in collection)
        val column = collection.column("imu_temperature_c")
        assertEquals("Air temperature", column["title"]!!.jsonPrimitive.content)
    }

    @Test
    fun onlyTheScalesAColumnNamesAreListedTheOwnersOverTheTemplates() {
        fun scale(title: String) = buildJsonObject { put("title", title) }
        val scaled = owner().copy(columns = mapOf("imu_temperature_c" to ColumnLabel(scale = "heat"), "battery_percent" to ColumnLabel(scale = "damp")))
        // A scale a column names that neither the owner nor the template gives is refused, as the board
        // refuses it (UnknownScale), since PROFILE.md lists every named scale in opensensor:scales.
        assertNull(buildOrNull(scaled, bare = true))
        val template = buildJsonObject {
            put("heat", scale("Template heat"))
            put("damp", scale("Template damp"))
            put("dust", scale("Template dust"))
        }
        val owner = scaled.copy(
            scales = buildJsonObject {
                put("heat", scale("Owner heat"))
                put("unused", scale("Unused"))
            },
        )
        val expected = buildJsonObject {
            put("heat", scale("Owner heat"))
            put("damp", scale("Template damp"))
        }
        assertEquals(expected, build(owner, bare = true) { put(ThingCollections.SCALES, template) }["opensensor:scales"])
    }

    @Test
    fun theOwnersPrimaryWinsOverTheTemplates() {
        assertFalse("opensensor:primary" in build(owner(), bare = true))
        val fromTemplate = build(owner(), bare = true) { put(ThingCollections.PRIMARY, "imu_temperature_c") }
        assertEquals("imu_temperature_c", fromTemplate["opensensor:primary"]!!.jsonPrimitive.content)
        val fromOwner = build(owner().copy(primary = "battery_percent"), bare = true) { put(ThingCollections.PRIMARY, "imu_temperature_c") }
        assertEquals("battery_percent", fromOwner["opensensor:primary"]!!.jsonPrimitive.content)
        assertEquals("battery_percent", parse("""{"primary":"battery_percent"}""").primary)
    }

    @Test
    fun theOwnersDisplayHintsReplaceTheTemplatesKeyByKey() {
        val hints = """{"title":"Air","description":"Roof air","opensensor:title_i18n":{"ar":"الهواء"},"opensensor:description_i18n":{"ar":"هواء السطح"},""" +
            """"opensensor:decimals":1,"opensensor:group":"climate","opensensor:scale":"heat"}"""
        val parsed = parse("""{"columns":{"imu_temperature_c":$hints}}""")
        val heat = buildJsonObject { put("heat", buildJsonObject { put("title", "Heat") }) }
        val column = build(owner().copy(columns = parsed.columns, scales = heat), bare = true).column("imu_temperature_c")
        Json.parseToJsonElement(hints).jsonObject.forEach { (key, value) -> assertEquals(value, column[key], key) }
        assertEquals("imu_temperature_c", column["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun providersAreCopiedAsTheOwnerGivesThem() {
        val given = Json.parseToJsonElement(
            """[{"name":"Osu school","description":"Runs the roof sensor","roles":["producer","licensor"],"url":"https://example.org/osu"},""" +
                """{"name":"Ridge network","roles":["host"],"email":"data@ridge.example.org"},{"name":"Friend"}]""",
        ).jsonArray
        val owner = parse("""{"providers":$given,"source_url":"$SOURCE"}""")
        assertEquals("Runs the roof sensor", owner.providers.first().description)
        assertEquals("data@ridge.example.org", owner.providers[1].email)
        assertEquals(SOURCE, owner.sourceUrl)
        // The host moves last, the others keep their order and members.
        assertEquals(JsonArray(listOf(given[0], given[2], given[1])), build(owner)["providers"])
        assertFailsWith<IllegalArgumentException> {
            parse("""{"providers":[{"name":"Osu school","phone":"1"}]}""")
        }
    }

    @Test
    fun anOwnerProviderFollowsStac() {
        val url = "https://例え.jp/a%20b?x=1#y\uD83D\uDE00"
        val roles = """["producer","licensor","processor","host"]"""
        assertEquals(url, parse("""{"providers":[{"name":"Osu","roles":$roles,"url":"$url"}]}""").providers.single().url)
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
            """{"name":"Osu","email":1}""",
        )) {
            assertFailsWith<IllegalArgumentException>(provider) { parse("""{"providers":[$provider]}""") }
        }
        assertFailsWith<IllegalArgumentException> { StacProvider("") }
        val target = UploadTarget(
            kind = UploadKind.SOURCE_COOP,
            sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "opensensor-space"),
            prefix = "",
            hostName = "Walkthru.Earth",
            hostUrl = "https://walkthru.earth",
        )
        assertNull(assertNotNull(ThingOwner.of(ThingSite(provider = "Osu", url = "example.org"), target)).providers.first().url)
    }

    @Test
    fun aTemplateHashThatIsNotSha256HexIsRefused() {
        val footer = assertNotNull(OpenSensorFooter.parse(Example.CORES3.footerJson().toString()))
        assertNull(CollectionFooter.of(footer.copy(templateSha256 = "zz".repeat(32))))
        // Firmware check_all takes only lowercase hex (BadTemplateLink).
        assertNull(CollectionFooter.of(footer.copy(templateSha256 = footer.templateSha256!!.uppercase())))
    }

    @Test
    fun aFooterTheBoardWouldRefuseHasNoCollection() {
        val footer = assertNotNull(OpenSensorFooter.parse(Example.CORES3.footerJson().toString()))
        assertNotNull(CollectionFooter.of(footer))
        // Firmware uuid, a lowercase 8-4-4-4-12 UUID (BadThing).
        for (thing in listOf("", "3F2B9C1E-6A7D-4E58-9B1C-2D4F6A8E0C13", "3f2b9c1e6a7d4e589b1c2d4f6a8e0c13", "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c1", "osu-roof-1")) {
            assertNull(CollectionFooter.of(footer.copy(thingId = thing)), thing)
        }
        // Firmware absolute_href, a scheme, a colon, more, all printable ASCII (BadTemplateLink).
        for (href in listOf("templates/x.json", "./x.json", "/x.json", ":x", "https:", "1https://x", "https://example.org/a b", "https://例え.jp/x")) {
            assertNull(CollectionFooter.of(footer.copy(templateHref = href)), href)
        }
        for (href in listOf("https://example.org/x.json", "urn:x:template", "git+https://example.org/x")) {
            assertNotNull(CollectionFooter.of(footer.copy(templateHref = href)), href)
        }
    }

    @Test
    fun aProviderWithNoRolesHasNoRolesMember() {
        val built = build(owner().copy(providers = listOf(PRODUCER, HOST, StacProvider("Friend", emptyList()))))
        val friend = built["providers"]!!.jsonArray.map { it.jsonObject }.single { it["name"]!!.jsonPrimitive.content == "Friend" }
        assertEquals(buildJsonObject { put("name", "Friend") }, friend)
        assertEquals(buildJsonObject { put("name", "Friend") }, parse("""{"providers":[{"name":"Friend","roles":[]}]}""").providers.single().json())
    }

    @Test
    fun theTemplateLinkIsTheFooterTemplateHref() {
        val footerJson = Example.CORES3.footerJson()
        val footer = assertNotNull(OpenSensorFooter.parse(footerJson.toString()))
        val href = footerJson["template"]!!.jsonObject["href"]!!.jsonPrimitive.content
        assertEquals(href, assertNotNull(CollectionFooter.of(footer)).templateHref)
        val moved = "https://example.org/moved/template.json"
        val built = assertNotNull(
            ThingCollections.build(
                template = Example.CORES3.template(),
                footer = assertNotNull(CollectionFooter.of(footer.copy(templateHref = moved))),
                owner = Example.CORES3.owner(),
                ledger = Example.CORES3.ledger(),
            ),
        )
        val template = built.links().single {
            it["rel"]!!.jsonPrimitive.content == "describedby" && it["type"]!!.jsonPrimitive.content == "application/json"
        }
        assertEquals(moved, template["href"]!!.jsonPrimitive.content)
    }

    @Test
    fun aFooterWithoutATemplateHrefHasNoCollection() {
        val footer = assertNotNull(OpenSensorFooter.parse(Example.CORES3.footerJson().toString()))
        assertNull(CollectionFooter.of(footer.copy(templateHref = null)))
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
            """{"description":[]}""",
        )) {
            assertFailsWith<IllegalArgumentException>(column) { parse("""{"columns":{"a":$column}}""") }
        }
        // JSON Schema takes any integral number as an integer, however it is spelled.
        for (decimals in listOf("1", "1.0", "1e0", "9", "0.5e1", "90e-1")) {
            parse("""{"columns":{"a":{"opensensor:decimals":$decimals}}}""")
        }
        parse(
            """{"columns":{"a":{"opensensor:group":"climate","opensensor:scale":"who.pm2_5-24h",""" +
                """"opensensor:title_i18n":{"ar":"هواء","en-US":"Air"}}}}""",
        )
    }

    @Test
    fun anOwnerMemberOfAnotherTypeIsRefused() {
        for (member in listOf(
            """"providers":{}""",
            """"columns":[]""",
            """"primary":1""",
            """"scales":[]""",
            """"contacts":{}""",
            """"providers":[{"name":"A","roles":"producer"}]""",
            """"source_url":1""",
        )) {
            assertFailsWith<IllegalArgumentException>(member) { parse("""{$member}""") }
        }
        val missing = parse("""{}""")
        val nulls = parse("""{"providers":null,"columns":null,"scales":null,"contacts":null,"source_url":null}""")
        assertEquals(ThingOwner(null, null, emptyList(), S3), missing)
        assertEquals(missing, nulls)
    }

    @Test
    fun anOwnerPrimaryIsNotEmpty() {
        assertFailsWith<IllegalArgumentException> { parse("""{"primary":""}""") }
        assertEquals("pm2_5", parse("""{"primary":"pm2_5"}""").primary)
    }

    @Test
    fun anOwnerScaleFollowsTheProfile() {
        val step = """{"upper":15,"label":"Good","color_hint":"00E400"}"""
        val good = """{"source":"https://www.who.int/","period":"PT24H","steps":[$step,{"upper":null,"label":{"ar":"سيئ","en":"Bad"}}]}"""
        parse("""{"scales":{"who.pm2_5-24h":$good}}""")
        parse("""{"scales":{"heat":{"source":"urn:x:heat","unit":"Cel","period":"P1D","guideline":25,"steps":[$step]}}}""")
        parse("""{"scales":{"heat":{"source":"https://example.org/caf%C3%A9?a=1#b","period":"P1D","steps":[$step]}}}""")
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
            """"heat":{"source":"urn:x","period":"PT24H","steps":[{"upper":1,"label":"Good","more":1}]}""",
        )) {
            assertFailsWith<IllegalArgumentException>(scale) { parse("""{"scales":{$scale}}""") }
        }
    }

    @Test
    fun aCollectionThatDiffersIsFound() {
        val expected = Example.CORES3.collection()
        val moved = JsonObject(expected + ("opensensor:mobility" to JsonPrimitive("moving")))
        assertEquals("$.opensensor:mobility", CanonicalJson.difference(expected, moved))
    }

    @Test
    fun theUploadTargetGivesTheGlobSchemesAndStorageExtension() {
        FirmwareStorageCases.cases.forEach { case ->
            val storage = assertNotNull(CollectionStorage.of(case.target), case.name)
            val collection = build(owner().copy(storage = storage))
            assertEquals("${case.glob}/thing=${Example.CORES3.thing}/year=*/month=*/day=*/*.parquet", collection["partition:glob"]!!.jsonPrimitive.content, case.name)
            assertEquals(FirmwareStorageCases.parse(case.schemes), collection["storage:schemes"], case.name)
            val extensions = collection["stac_extensions"]!!.jsonArray.map { it.jsonPrimitive.content }
            // The Storage extension follows the Partition extension, and only with a scheme.
            val expected = ThingCollections.extensions(Example.CORES3.footer().version).filter {
                it != ThingCollections.CONTACTS_EXTENSION && (it != CollectionStorage.EXTENSION || case.schemes != null)
            }
            assertEquals(expected, extensions, case.name)
        }
    }

    @Test
    fun inputsTheBoardRefusesGiveNoCollection() {
        val owner = owner()
        assertNotNull(buildOrNull(owner))
        // A title or description that is not blank yet holds a control character (BadOwner).
        for (text in listOf("Roof\tsensor", "\u001c", "Roof\u007f")) {
            assertNull(buildOrNull(owner.copy(title = text)), text)
            assertNull(buildOrNull(owner.copy(description = text)), text)
        }
        assertNotNull(buildOrNull(owner.copy(title = "\t\n", description = " \r ")))
        // A storage the board cannot describe (BadPrefix, BadStorage).
        val upload = checkNotNull(S3.upload)
        for (storage in listOf(
            S3.copy(upload = null),
            S3.copy(location = ""),
            S3.copy(location = "walkthru-earth/"),
            S3.copy(location = "/walkthru-earth"),
            S3.copy(location = "walkthru earth/opensensor-space"),
            S3.copy(location = "walkthru-earth/" + "p".repeat(370)),
            S3.copy(location = "other-bucket/opensensor-space"),
            S3.copy(globScheme = "gs"),
            S3.copy(globScheme = "http"),
            S3.copy(upload = JsonObject(upload + ("type" to JsonPrimitive("aws-s3")) - "region")),
            S3.copy(upload = JsonObject(upload + ("platform" to JsonPrimitive("https://data.source.coop/x")))),
            S3.copy(upload = JsonObject(upload + ("type" to JsonPrimitive("ms-azure")))),
        )) {
            assertNull(buildOrNull(owner.copy(storage = storage)), storage.toString())
        }
        assertNotNull(buildOrNull(owner.copy(storage = S3.copy(location = "walkthru-earth/" + "p".repeat(369)))))
        assertNotNull(buildOrNull(owner.copy(storage = CollectionStorage("gs", "walkthru-earth/opensensor-space"))))
        // A hint for a column the template lacks (BadHint) or a primary that is no column (BadPrimary).
        assertNull(buildOrNull(owner.copy(columns = mapOf("no_such_column" to ColumnLabel(title = "None")))))
        assertNull(buildOrNull(owner.copy(primary = "no_such_column")))
        assertNull(buildOrNull(owner, bare = true) { put(ThingCollections.PRIMARY, "no_such_column") })
    }

    private fun assertSameCollection(example: Example) {
        val expected = example.collection()
        val built = assertNotNull(ThingCollections.build(example.template(), example.footer(), example.owner(), example.ledger()))
        val at = CanonicalJson.difference(expected, built)
        assertNull(at, "rebuilt Collection differs at $at\n$built\nfrom the example\n$expected")
    }

    /**
     * A Collection of the CoreS3 example Thing for [owner], from its template with the members [template]
     * adds. A [bare] template has no primary, no scales and no column that names a scale.
     */
    private fun build(owner: ThingOwner, bare: Boolean = false, template: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        assertNotNull(buildOrNull(owner, bare, template), "refused ${ThingCollections.refusal(owner)}").also {
            val storage = owner.storage
            assertTrue(it["partition:glob"]!!.jsonPrimitive.content.startsWith("${storage.globScheme}://${storage.location}/thing=${Example.CORES3.thing}/"))
        }

    private fun buildOrNull(owner: ThingOwner, bare: Boolean = false, template: JsonObjectBuilder.() -> Unit = {}): JsonObject? {
        val example = Example.CORES3
        val board = JsonObject((if (bare) bare(example.template()) else example.template()) + buildJsonObject(template))
        return ThingCollections.build(board, example.footer(), owner, example.ledger())
    }

    private fun bare(template: JsonObject): JsonObject {
        val data = template["item_assets"]!!.jsonObject["data"]!!.jsonObject
        val columns = JsonArray(data["table:columns"]!!.jsonArray.map { JsonObject(it.jsonObject - ThingCollections.SCALE) })
        val assets = buildJsonObject { put("data", JsonObject(data + ("table:columns" to columns))) }
        return JsonObject(template - ThingCollections.PRIMARY - ThingCollections.SCALES + ("item_assets" to assets))
    }

    private fun JsonObject.links(): List<JsonObject> = this["links"]!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.column(name: String): JsonObject = this["item_assets"]!!.jsonObject["data"]!!.jsonObject["table:columns"]!!.jsonArray
        .map { it.jsonObject }.single { it["name"]!!.jsonPrimitive.content == name }

    /** One example Thing of stac-opensensor, its board footer and its one example Item. */
    private enum class Example(val thing: String, val board: String, val item: String) {
        CORES3(
            "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13",
            "m5stack-cores3",
            "year=2026/month=10/day=24/data_1300.json",
        ),
        WAVESHARE(
            "7c1e4b9a-3d52-4f86-a0b7-e9d2c5f81a46",
            "waveshare-esp32-s3-sim7670g",
            "year=2026/month=10/day=24/data_0815.json",
        ),
        CROWPANEL(
            "b4d9e2a7-5c31-4f08-9e6a-1a7c3f2d8e54",
            "elecrow-crowpanel-epaper-42",
            "year=2026/month=11/day=14/data_0900.json",
        ),
        ;

        fun collection() = json("$SPEC/examples/thing=$thing/collection.json")

        fun ownerJson() = json("$SPEC/fixtures/thing=$thing/owner.json")

        fun owner() = ThingOwner.parse(text("$SPEC/fixtures/thing=$thing/owner.json"), assertNotNull(OwnerTargets.storage(ownerJson()), "$this target"))

        fun footerJson() = json("$SPEC/footers/$board.json")

        fun footer() = assertNotNull(CollectionFooter.of(assertNotNull(OpenSensorFooter.parse(footerJson().toString()))))

        fun template() = json("$SPEC/${stacTemplatePath(footerJson())}")

        fun ledger() = assertNotNull(CollectionLedger.of(listOf(json("$SPEC/examples/thing=$thing/$item"))))
    }

    private companion object {
        const val SPEC = "spec"
        const val SOURCE = "https://opensensor.space"

        /** The Source Cooperative product the examples publish to, as a board reports it. */
        val S3 = checkNotNull(
            CollectionStorage.of(
                UploadTarget(
                    kind = UploadKind.SOURCE_COOP,
                    sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "opensensor-space"),
                    prefix = "",
                ),
            ),
        )
        val PRODUCER = StacProvider("Osu school", listOf("producer", "licensor"))
        val HOST = StacProvider("Walkthru.Earth", listOf("host"), "https://walkthru.earth")

        /** A mirror owner config with no title, description or display hints, published at [S3]. */
        fun owner() = ThingOwner(title = null, description = null, providers = listOf(PRODUCER, HOST), storage = S3, sourceUrl = SOURCE)

        fun parse(json: String) = ThingOwner.parse(json, S3)

        fun text(path: String): String = stacFile(path).decodeToString()

        fun json(path: String): JsonObject = Json.parseToJsonElement(text(path)).jsonObject
    }
}
