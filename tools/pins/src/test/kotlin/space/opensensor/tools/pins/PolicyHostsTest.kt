package space.opensensor.tools.pins

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Ties the hosts in `docs/privacy-policy.md` and `docs/privacy-policy-web.md` to the code. The policy must name exactly [REQUESTED], and
 * every host written in shipped code must be one of them or stand in a list below that says why the app
 * does not request it. A new host fails until someone puts it in one place or the other.
 */
class PolicyHostsTest {
    private val host = Regex("""https?://([A-Za-z0-9_{}.$-]+)""")

    private fun hosts(text: String): Set<String> = host.findAll(text.replace("\\\\.", ".")).map { it.groupValues[1].trimEnd('.') }.filter { '.' in it }.toSet()

    private val basemaps = Repo.files("ui/map/src/commonMain/composeResources/files/basemap") { it.extension == "json" }.map { it.readText() }

    @Test
    fun thePolicyNamesEveryRequestedHostAndNoOther() {
        assertEquals(REQUESTED, named(Repo.text("docs/privacy-policy.md").substringAfter("\n## Internet requests\n").substringBefore("\nYour sensor makes its own requests")))
    }

    private fun named(section: String): Set<String> = Regex("""\b[a-z0-9-]+(?:\.[a-z0-9-]+)+\b""").findAll(section).map { it.value }.toSet()

    /** The two desks that give a sensor its place are in the code, and the app asks them only after the policy says so. */
    @Test
    fun theAppAsksTheDeskOnlyOnceThePolicySaysSo() {
        val code = Repo.text("feature/device/src/commonMain/kotlin/space/opensensor/device/HostedPlaces.kt")
        val offers = Regex("""const val OFFERS_HOSTED_PLACE: Boolean = (true|false)\n""").findAll(code).single().groupValues[1].toBoolean()
        // The request about trips goes to a desk that the policy names already, so the host alone does not show it.
        val trips = Regex("""const val OFFERS_TRIPS: Boolean = (true|false)\n""").findAll(code).single().groupValues[1].toBoolean()
        val policy = Repo.text("docs/privacy-policy.md").replace(Regex("\\s+"), " ")
        assertEquals(trips, "- **Public trips.**" in Repo.text("docs/privacy-policy.md"), "the same pull request adds a part with this title to the policy")
        assertEquals(trips, "- **التنقلات العامة.**" in Repo.text("docs/privacy-policy-ar.md"), "and the same part to the Arabic one")
        assertEquals(!trips, "It does so only for a sensor that is set to Fixed" in policy, "that sentence changes with the switch")
        // What the phone keeps of the visits to the two pages, and the request of a card that stays open, in the words that the owner agreed to.
        val arabic = Repo.text("docs/privacy-policy-ar.md").replace(Regex("\\s+"), " ")
        for (sentence in VISITS) assertEquals(trips, sentence in policy, sentence)
        for (sentence in VISITS_ARABIC) assertEquals(trips, sentence in arabic, sentence)
        // The list of the moments in which the app asks names both parts that have one.
        assertEquals(trips, "and at the moments named under Getting a place in the app and Public trips." in policy)
        assertEquals(trips, "وفي الأوقات المذكورة في «الحصول على مكان من التطبيق» و«التنقلات العامة»." in arabic)
        for (desk in DESKS) assertEquals(offers, desk in REQUESTED, "one pull request turns the button on, moves $desk to the requested hosts and adds it to the policy")
        fun named(part: String) = Regex("""\b$part = "([^"]+)"""").findAll(code).map { it.groupValues[1] }.toSet()
        assertEquals(DESKS, named("deskHost"))
        assertEquals(GATEWAYS, named("gateway"))
        // The app leaves out a paragraph with a mark in square brackets, so a sentence that still has one is not in force.
        for (policy in listOf("docs/privacy-policy.md", "docs/privacy-policy-ar.md")) {
            for (desk in DESKS) {
                val paragraphs = Repo.text(policy).split(Regex("\n\\s*\n|\n(?=- )")).filter { desk in it }
                assertTrue(paragraphs.isNotEmpty(), "$desk in $policy")
                assertEquals(offers, paragraphs.none { '[' in it }, "a mark of a draft in $policy")
            }
        }
    }

    /** The browser refuses any other host, so the page's rule, the policy and the code name the same ones. */
    @Test
    fun theWebPageMayContactOnlyTheHostsOfItsPolicy() {
        val page = Repo.text("web/src/wasmJsMain/resources/index.html")
        val rule = page.substringAfter("http-equiv=\"Content-Security-Policy\" content=\"").substringBefore('"').split(';').map(String::trim)
        assertEquals("connect-src 'self' https://data.source.coop https://protomaps.github.io", rule.single { it.startsWith("connect-src") })
        assertTrue("default-src 'none'" in rule)
        assertEquals(hosts(rule.joinToString(" ")), hosts(rule.single { it.startsWith("connect-src") }))
        assertEquals(WEB_REQUESTED, hosts(page))
        val policy = Repo.text("docs/privacy-policy-web.md").substringAfter("\n## Internet requests\n").substringBefore("\n## ")
        // The policy also says that the two hosts see the address of the app itself.
        assertEquals(WEB_REQUESTED + "app.opensensor.space", named(policy))
        // A template address is read from a synced file, and the web app syncs none. It has no sensor to get a place for either.
        assertEquals(REQUESTED - "raw.githubusercontent.com" - DESKS, WEB_REQUESTED)
    }

    /** The places that hold the addresses the app downloads from. */
    @Test
    fun theDownloadAddressesUseOnlyRequestedHosts() {
        assertEquals(2, basemaps.size)
        val feed = Repo.text("core/publicfeed/src/commonMain/kotlin/space/opensensor/publicfeed/OpenAqAggregatesFeed.kt").lines().single { "DEFAULT_ROOT: String" in it }
        val template = Repo.text("core/history/src/commonMain/kotlin/space/opensensor/data/history/TemplateLink.kt").substringAfter("FIRMWARE_TEMPLATE = Regex(")
        val found = listOf(basemaps.flatMap(::hosts).toSet(), hosts(feed), hosts(template))
        assertTrue(found.none { it.isEmpty() }, "an address moved, point this test at it. $found")
        assertEquals(REQUESTED - DESKS, found.flatten().toSet())
    }

    @Test
    fun everyHostInShippedCodeIsAccountedFor() {
        val sources = SOURCE_ROOTS.flatMap { root -> Repo.files(root) { it.extension in setOf("kt", "swift") && SHIPPED.containsMatchIn(it.path) } }
        assertTrue(sources.size > 300, "only ${sources.size} source files found")
        val code = sources.map { file -> file.readLines().filterNot { COMMENT.containsMatchIn(it) }.joinToString("\n") }
        val unknown = (code + basemaps).flatMap(::hosts).toSet() - REQUESTED - OPENED_IN_BROWSER - NAMES_ONLY - SENSOR_UPLOADS_TO - DESKS
        assertEquals(emptySet(), unknown)
    }

    private companion object {
        val VISITS = listOf(
            "With the number it also keeps when the last visit to each of our two pages for the sensor began, and how many visits there were. That count starts again at zero with the first file.",
            "While the card stays open, the app asks our server once more, when the page can be opened again, if it gives places. This request has no ID and no number in it.",
        )
        val VISITS_ARABIC = listOf(
            "ويحتفظ مع الرقم أيضًا بوقت بدء آخر زيارة إلى كل من صفحتينا الخاصتين بالمستشعر، وبعدد الزيارات. ويبدأ هذا العدد من الصفر من جديد مع أول ملف.",
            "وما دامت البطاقة مفتوحة، يسأل التطبيق خادمنا مرة أخرى، عندما يمكن فتح الصفحة من جديد، إن كان يمنح أماكن. ولا يحمل هذا الطلب أي معرّف ولا أي رقم.",
        )

        /** Hosts the app itself requests, all under Show public sensors. */
        val REQUESTED = setOf("data.source.coop", "protomaps.github.io", "raw.githubusercontent.com", "place.opensensor.space", "place-dev.opensensor.space")

        /** The desks of the two stores, docs/devices-and-discovery.md, in [REQUESTED] while `OFFERS_HOSTED_PLACE` is on. */
        val DESKS = setOf("place.opensensor.space", "place-dev.opensensor.space")

        /** The gateways of the two stores, which take the uploads of hosted sensors. The phone never contacts them. */
        val GATEWAYS = setOf("upload.opensensor.space", "upload-dev.opensensor.space")

        /** The hosts the web app requests besides its own. */
        val WEB_REQUESTED = setOf("data.source.coop", "protomaps.github.io")

        /** Links that open in the browser when tapped. */
        val OPENED_IN_BROWSER = setOf(
            "docs.openaq.org",
            "doi.org",
            "github.com",
            // Also the page that the sensor writes in the Collection of a hosted Thing whose owner has none.
            "registry.opensensor.space",
            "www.who.int",
        )

        /** Identifiers written into metadata, never fetched. */
        val NAMES_ONLY = setOf(
            "creativecommons.org",
            // The template link in the files of the debug demo sensor. Only the firmware template host is fetched.
            "example.invalid",
            "proj.org",
            "schemas.portolan-sdi.org",
            // The host link that the sensor writes in the Collection of a hosted Thing.
            "source.coop",
            "stac-extensions.github.io",
            "vocab.nerc.ac.uk",
            "walkthru-earth.github.io",
        )

        /**
         * The address forms offered for the sensor's own upload, exactly as written in the code. The phone
         * never contacts them. Any other host of the same providers fails.
         */
        val SENSOR_UPLOADS_TO = setOf(
            "ACCOUNT.r2.cloudflarestorage.com",
            "LOCATION.your-objectstorage.com",
            "REGION.digitaloceanspaces.com",
            // Stands for the address where people read the files.
            "data.example.org",
            "garage.example.org",
            "minio.example.org",
            "rgw.example.org",
            "rustfs.example.org",
            "s3.REGION.backblazeb2.com",
            "s3.REGION.wasabisys.com",
            "s3.example.org",
            "seaweedfs.example.org",
            // Stands for a bucket that is not known yet in the preview.
            "stand-in.invalid",
            "{account}.blob.core.windows.net",
            "{bucket}.s3.{region}.amazonaws.com",
            // Where anybody reads a file of a public bucket there. The card shows that address to copy it.
            "storage.googleapis.com",
        ) + GATEWAYS

        val SOURCE_ROOTS = listOf("app/src/main", "core", "family", "feature", "ios", "ui", "web")
        val SHIPPED = Regex("""/src/(main|[a-zA-Z]+Main)/|/ios/App/""")
        val COMMENT = Regex("""^\s*(\*|//|/\*)""")
    }
}
