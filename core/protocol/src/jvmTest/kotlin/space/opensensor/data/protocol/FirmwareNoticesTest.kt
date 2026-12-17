package space.opensensor.data.protocol

import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [StatusNotice] bits and [StatusNotices.PRIORITY] equal the firmware `notice::Notice` values and
 * `notice::kAll` order in `firmware/common/src/os_notices.h`, so the phone shows the notice the board
 * screen shows. The firmware checkout is found as `FirmwareTemplatesTest` finds
 * it, `OPENSENSOR_FIRMWARE_DIR`, else an `opensensor-space-firmware` folder beside this repository or
 * one of its parents. A checkout older than the header skips, as the CI pin may predate it, and the
 * weekly run on firmware `main` checks it.
 */
class FirmwareNoticesTest {
    private fun header(): File? {
        val roots = System.getenv(DIR_ENV)?.let { sequenceOf(File(it)) }
            ?: generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, FIRMWARE) }
        return roots.map { File(it, HEADER) }.firstOrNull { it.isFile }
    }

    /** `SetupNeeded` as `SETUP_NEEDED`. */
    private fun constant(camel: String) = camel.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").uppercase()

    @Test
    fun theNoticeBitsAndPriorityAreTheFirmwares() {
        val file = header()
        assumeTrue("no $HEADER in $DIR_ENV or beside this repository", file != null)
        val text = checkNotNull(file).readText()
        val enumBody = text.substringAfter("enum class Notice").substringAfter('{').substringBefore('}')
        val bits = Regex("""(\w+)\s*=\s*(\d+)""").findAll(enumBody).associate { constant(it.groupValues[1]) to it.groupValues[2].toInt() }
        val order = Regex("""Notice::(\w+)""").findAll(text.substringAfter("kAll =").substringBefore("};")).map { constant(it.groupValues[1]) }.toList()

        assertEquals(bits, StatusNotice.entries.associate { it.name to it.bit }, "the bits of $file")
        assertEquals(order, StatusNotices.PRIORITY.map { it.name }, "the kAll order of $file")
    }

    private companion object {
        const val DIR_ENV = "OPENSENSOR_FIRMWARE_DIR"
        const val FIRMWARE = "opensensor-space-firmware"
        const val HEADER = "firmware/common/src/os_notices.h"
    }
}
