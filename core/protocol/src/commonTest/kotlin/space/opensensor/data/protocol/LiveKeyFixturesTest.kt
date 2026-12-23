package space.opensensor.data.protocol

import space.opensensor.model.BundledCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The digests and LIVE keys frozen in opensensor-space-firmware `tools/fixtures/live_keys/cores3.json`,
 * `waveshare.json`, `crowpanel.json` and `epaper397.json`, copied as test data in board key order. The app bundles one template per board,
 * for its current digest, and its `live_keys` list the keys in the same order (opensensor-space-firmware#86). When
 * firmware ships a new digest, copy opensensor-space-firmware `docs/shared/templates` again, move the old digest to
 * [retired] and copy the new build here. The weekly `live-key-drift` workflow fails while opensensor-space-firmware
 * main has a digest missing from this file.
 */
class LiveKeyFixturesTest {
    private data class FixtureBuild(val board: String, val digest: String, val keys: List<String>)

    private val current = listOf(
        FixtureBuild("cores3", "66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6", listOf("utc", "seq", "st", "pm1", "pm25", "pm10", "c1", "c25", "c10", "n03", "n05", "n1", "n25", "n5", "n10", "imu_t", "als", "lst", "vbus", "bat", "pct", "chg")),
        FixtureBuild("waveshare", "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c", listOf("utc", "seq", "st", "pm1", "pm25", "pm10", "t", "rh", "c1", "c25", "c10", "n03", "n05", "n1", "n25", "bat", "pct", "bstate", "sen", "m1", "m25", "m10", "m4", "co2", "sps", "s25")),
        FixtureBuild("crowpanel", "4d346d345f8035bdf6e51f88e28e182223ef916e125bb33f7febc8e03907ed12", listOf("utc", "seq", "st", "pm1", "pm25", "pm10", "pm4", "t", "rh", "co2")),
        FixtureBuild("epaper397", "158c62c61074d1d1cd48622792f693b94f24255b8c3ae8d52e5ac0f9ad923c63", listOf("utc", "seq", "st", "pm1", "pm25", "pm10", "pm4", "t", "rh", "co2")),
    )

    /** Released digests the app no longer bundles. Boards on them get no LIVE view until reflashed. */
    private val retired = listOf(
        "20f850852413abb1165f3f7ca95b4831a0e90a34ae7c7fcb41c44b108d3513c3", // cores3-telemetry-v2 and v3
        "f35d73981ca65d9de587a4ec7988ccea19e71dce988c69eb4bb99713f2352bb3", // CoreS3 v6.11, cores3-telemetry-v4
        "22291d3aab63365404394f30c1549fb18bde0699df9b2de863de70bb3f4edf65", // CoreS3 v6.12, LIVE keys outside the digest
        "e5060fb7fedbcabf665b1c8a159a77f5fe9283ac34bd2d89f1bc98b0f027d38b", // CoreS3 v6.13, cores3-telemetry-v5
        "4f80c26cde8d7ea78c2160225d98386009a8651d9a049b4bf68a75da96015e94", // CoreS3 cores3-telemetry-v6, dictionary v6
        "3b4d8500a19f42c6743b0f7d725276c96ca14a0c249f613048603afbc3cfaff9", // CoreS3 dictionary cores3-telemetry-v7, no lst
        "e840c946c10378d28831b38f71daf66981d2ea99cf47ccba80fcd2e64f920ffd", // waveshare-sim7670g-telemetry-v1
        "715685cf83ac8d6975fde845ce58fd15fa6eaaf3df32644ec15dfc89875d2e9e", // waveshare-sim7670g-telemetry-v2
        "7cd1c69da4ecd728dde2736e4c55063d9707ef53cdba1745b8896efcfd60f5da", // waveshare-sim7670g-telemetry-v3
        "0a024b85c632f621c0e1223f1ecafe3a9c4524a1ec3c0d03d910d191aaee2f82", // Waveshare v2.6, waveshare-sim7670g-telemetry-v4
        "d0d0129440e04108d8ca1f9b9555f1b45316ee0ccf3af0fcf7c3a88c8c0796b8", // first Waveshare v2.7, LIVE keys outside the digest
        "67688d0fd2e86053c1c66b961a1446ad3c225ee71823e0fadb771b645c7183ff", // Waveshare v2.7, waveshare-sim7670g-telemetry-v5
        "6f567b38fecc165f544626168931b3dc3d674482da87ed78cb0bec5bf3dc6ceb", // Waveshare waveshare-sim7670g-telemetry-v6, dictionary v6
        "f4f81218dc80d1a8e6db043197a2f7180c4f075f9e8348df30eaceef44d68370", // CoreS3 dictionary cores3-telemetry-v8, before the salted dev
        "a8605aafb6f76b794e9e7fb32927be6d203afeeb14527206c0e49c1eb0436809", // Waveshare dictionary waveshare-sim7670g-telemetry-v8, before the salted dev
        "e7279c4edbe87071e4a51889124a43d7ffcd1977c79c8575887ae35bdee10903", // CrowPanel dictionary crowpanel-epaper-telemetry-v1, before the salted dev
        "c99e8c9551568c4e98dd47663b98cec4f3b25c856aa94b5d8dd878bd6a655d40", // Waveshare dictionary waveshare-sim7670g-telemetry-v9, without SEN63C and SPS30
        "336d7e6c887e32ec5f6c8daf707883a3da584868dae01a9ce310f8745fe50309", // CoreS3 dictionary cores3-telemetry-v9, before the lean columns
        "b872d333e2f680b18069dcb0c308d5595f62bf7146a4c7739317551f6ed0e5d8", // Waveshare dictionary waveshare-sim7670g-telemetry-v10, before the lean columns
        "c0d0e077186369e6bb68ec598748a538f3d781012cb101ff1d73423ebdd19243", // CrowPanel, before the lean columns
        "ebe7a1c200fb2e94d94df6dd6bb1bde8a6633fa6efe34b48e2d833de8bb727db", // Waveshare e-Paper 3.97, before the lean columns
    )

    @Test
    fun `every current digest has a bundled template with the fixture LIVE keys in board order`() {
        current.forEach { build ->
            val template = assertNotNull(BundledCatalog.template(build.digest), build.board)
            assertEquals(build.keys, template.liveKeys.values.toList(), build.board)
        }
        assertEquals(current.map { it.digest }.toSet(), BundledCatalog.templates.map { it.dict }.toSet())
    }

    @Test
    fun `every current digest shows the fixture LIVE keys of its board`() {
        current.forEach { build ->
            val thing = assertNotNull(BundledCatalog.thing("thing", build.digest), "${build.board} has no LIVE thing")
            assertEquals(build.keys.toSet(), thing.live.keys, build.board)
        }
    }

    @Test
    fun `a retired digest has no template and no LIVE thing`() {
        retired.forEach { digest ->
            assertNull(BundledCatalog.template(digest), digest)
            assertNull(BundledCatalog.thing("thing", digest), digest)
        }
    }
}
