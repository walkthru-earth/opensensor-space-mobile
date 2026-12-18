package space.opensensor.stac

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.fail

/**
 * The glob and `storage:schemes` of each [FirmwareStorageCases] case equal the `target` of the entry of
 * the same name in firmware `tools/fixtures/stac/collection_cases.json`, the cases the board's
 * Collection builder is tested with. The checkout is found as `FirmwareTemplatesTest` finds it,
 * `OPENSENSOR_FIRMWARE_DIR`, else an `opensensor-space-firmware` folder beside this repository or one
 * of its parents. With `OPENSENSOR_FIRMWARE_DIR` set, as CI sets it to the pinned commit, a missing
 * file fails. Without it and with no checkout nearby the test skips.
 */
class FirmwareCollectionStorageTest {
    private fun cases(): File? {
        System.getenv(DIR_ENV)?.let { dir ->
            return File(dir, CASES).takeIf { it.isFile } ?: fail("no $CASES in $DIR_ENV=$dir")
        }
        return generateSequence(File("").absoluteFile) { it.parentFile }.map { File(File(it, FIRMWARE), CASES) }.firstOrNull { it.isFile }
    }

    @Test
    fun eachTargetKindMatchesTheFirmwareCollectionCases() {
        val file = cases()
        assumeTrue("no $CASES in $DIR_ENV or beside this repository", file != null)
        val byName = Json.parseToJsonElement(checkNotNull(file).readText()).jsonObject["collections"]!!.jsonArray
            .associateBy { it.jsonObject["name"]!!.jsonPrimitive.content }
        FirmwareStorageCases.cases.forEach { case ->
            val target = assertNotNull(byName[case.name], "no firmware case ${case.name} in $file").jsonObject["target"]!!.jsonObject
            assertEquals(target["glob"]!!.jsonPrimitive.content.substringBefore("/thing="), case.glob, case.name)
            val schemes = target["schemes"]?.takeIf { it != JsonNull } as JsonObject?
            assertEquals(schemes, FirmwareStorageCases.parse(case.schemes), case.name)
        }
    }

    private companion object {
        const val DIR_ENV = "OPENSENSOR_FIRMWARE_DIR"
        const val FIRMWARE = "opensensor-space-firmware"
        const val CASES = "tools/fixtures/stac/collection_cases.json"
    }
}
