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

    /** opensensor-space-firmware dc55ab8 `docs/shared/templates`, unchanged since 8d418c7. The template pins equal their index desc. */
    private val pinned = mapOf(
        "templates/index.json" to "f53dc900f2395187096101854a2ef005d9f32a8a5ed2a283ee47083ac556cde6",
        "templates/elecrow-crowpanel-epaper-42/c0d0e077186369e6bb68ec598748a538f3d781012cb101ff1d73423ebdd19243.json" to
            "838a4e0627abc976a774a7d06a390b42e3d08ab008a2804f09a7959c2c71ecca",
        "templates/m5stack-cores3/336d7e6c887e32ec5f6c8daf707883a3da584868dae01a9ce310f8745fe50309.json" to
            "621353313c10c6aaa7242bb9b67cc10b578a7635956a012a4f8fcdb46cf8d319",
        "templates/waveshare-esp32-s3-epaper-397/ebe7a1c200fb2e94d94df6dd6bb1bde8a6633fa6efe34b48e2d833de8bb727db.json" to
            "8957ac81d169e66bed8e7e4b82b09374aa1d9ca447165d87d9cdacadaaf0f0dd",
        "templates/waveshare-esp32-s3-sim7670g/c99e8c9551568c4e98dd47663b98cec4f3b25c856aa94b5d8dd878bd6a655d40.json" to
            "4a5c4c3c0d337a3ab2797cb4d86cc2f54244b9c83a3a676df5fc1dcbe9363a3b",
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
            assertSame(template, BundledCatalog.templateByDesc(desc))
            assertSame(template, BundledCatalog.template(template.dict, desc))
        }
    }
}
