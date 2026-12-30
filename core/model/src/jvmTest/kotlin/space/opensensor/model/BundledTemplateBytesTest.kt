package space.opensensor.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The bundled templates are opensensor-space-firmware `docs/shared/templates` copied byte for byte. A template's desc
 * is the SHA-256 of its exact bytes and `index.json` names it, so a reformat, a final newline or a line
 * ending change fails here. The expected hashes come from the copied `index.json`, so a re-copy of the
 * folder needs no edit there. [pinned] holds the full SHA-256 of each copied file, `index.json`
 * included, so a re-copy also updates [pinned] on purpose. Runs on the host, where the files under `core/model/bundled` are readable.
 */
class BundledTemplateBytesTest {
    private val root = File("bundled")

    /** `templates/<href>` to desc, from the `templates` map of the bundled `index.json`. */
    private val expected: Map<String, String> =
        Json.parseToJsonElement(root.resolve("templates/index.json").readText()).jsonObject.getValue("templates").jsonObject.values.associate { entry ->
            val e = entry.jsonObject
            "templates/" + e.getValue("href").jsonPrimitive.content to e.getValue("desc").jsonPrimitive.content
        }

    /** The lean column templates of firmware decision 0008, `docs/shared/templates`. The template pins equal their index desc. */
    private val pinned = mapOf(
        "templates/index.json" to "d74bad27c3ad1d036a2597cbf755b80645add09ca675c40768072db71c1fbb2e",
        "templates/elecrow-crowpanel-epaper-42/4d346d345f8035bdf6e51f88e28e182223ef916e125bb33f7febc8e03907ed12.json" to
            "70026c8c0f79b2fbce6d01e95e02851408d4c3119df7a9876287f76b2088b75e",
        "templates/m5stack-cores3/66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6.json" to
            "e5df3fbdd5296f2249354b94f70983085bff161a5d0881a1748a91183748c425",
        "templates/waveshare-esp32-s3-epaper-397/158c62c61074d1d1cd48622792f693b94f24255b8c3ae8d52e5ac0f9ad923c63.json" to
            "e419f1ddbe5f356d06ffb74eea094989d0a639d4647058606a1d292edeef23ae",
        "templates/waveshare-esp32-s3-sim7670g/af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c.json" to
            "19eaf306ba90f8e204f666c1180ca25585d4a8872b965dbc2b894de5cf8af40f",
    )

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun everyBundledTemplateFileHashesToItsIndexDesc() {
        assertTrue(expected.isNotEmpty())
        expected.values.forEach { assertTrue(Regex("^[0-9a-f]{64}$").matches(it), it) }
        val onDisk = root.resolve("templates").walkTopDown()
            .filter { it.isFile && it.extension == "json" && it.name != "index.json" }
            .associate { it.relativeTo(root).invariantSeparatorsPath to sha256(it.readBytes()) }
        assertEquals(expected, onDisk)
    }

    @Test
    fun everyCopiedJsonFileMatchesItsPinnedHash() {
        val onDisk = root.resolve("templates").walkTopDown()
            .filter { it.isFile && it.extension == "json" }
            .associate { it.relativeTo(root).invariantSeparatorsPath to sha256(it.readBytes()) }
        assertEquals(pinned, onDisk)
        pinned.forEach { (path, hash) -> assertEquals(hash, sha256(BundledFiles.files.getValue(path).encodeToByteArray()), path) }
        assertEquals(expected, pinned - "templates/index.json")
    }

    @Test
    fun theEmbeddedTemplateTextHashesToItsIndexDesc() {
        expected.forEach { (path, desc) -> assertEquals(desc, sha256(BundledFiles.files.getValue(path).encodeToByteArray()), path) }
    }

    @Test
    fun everyBundledTemplateCarriesTheDescOfItsBytes() {
        assertEquals(expected.values.toSet(), BundledCatalog.templates.map { it.key.desc }.toSet())
    }

    @Test
    fun theBuildDigestOfEveryFileIsTheHashOfItsBytesOnDisk() {
        val onDisk = root.walkTopDown().filter { it.isFile && it.extension == "json" }
            .associate { it.relativeTo(root).invariantSeparatorsPath to sha256(it.readBytes()) }
        assertEquals(onDisk, BundledFiles.sha256)
    }

    @Test
    fun eachTemplateResolvesByItsDescAloneAndWithItsDict() {
        for (desc in expected.values) {
            val template = BundledCatalog.templates.single { it.key.desc == desc }
            assertSame(template, BundledCatalog.resolve(null, desc))
            assertSame(template, BundledCatalog.template(template.dict, desc))
        }
    }
}
