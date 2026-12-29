package space.opensensor.model

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `bundled/registry` is stac-opensensor `registry/properties.json` and `registry/scales.json` copied
 * byte for byte at d5d891f9e78fcb07909211db6fd7d9035fb989ff. A reformat, a final newline or a line ending change fails here, and
 * a re-copy updates [pinned] on purpose. Re-copy with
 * `git -C ../stac-opensensor show <commit>:registry/properties.json > core/model/bundled/registry/properties.json`
 * and the same for `scales.json`. Runs on the host, where the files under `core/model/bundled` are readable.
 */
class BundledRegistryBytesTest {
    private val root = File("bundled")

    private val pinned = mapOf(
        "registry/properties.json" to "ecf4826081a954fcb62a25edc959d42922109583e03e4b82655dd85b979f6bfd",
        "registry/scales.json" to "390a62c7c0a3c4b301d74a691294faf08b5989638786812b76ad0df28631600d",
    )

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun everyRegistryFileOnDiskMatchesItsPinnedHash() {
        val onDisk = root.resolve("registry").walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(root).invariantSeparatorsPath to sha256(it.readBytes()) }
        assertEquals(pinned, onDisk)
    }

    @Test
    fun theEmbeddedRegistryTextHashesToItsPin() {
        pinned.forEach { (path, hash) ->
            assertEquals(hash, sha256(BundledFiles.files.getValue(path).encodeToByteArray()), path)
            assertEquals(hash, BundledFiles.sha256.getValue(path), path)
        }
    }
}
