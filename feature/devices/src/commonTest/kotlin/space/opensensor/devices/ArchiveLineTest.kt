package space.opensensor.devices

import kotlin.test.Test
import kotlin.test.assertEquals

/** The archive line of a sensor uses the list comma of the language, and leaves out a part that is not there. */
class ArchiveLineTest {
    @Test
    fun arabicJoinsWithItsOwnComma() =
        assertEquals("مقبول، 20 % من اليوم، 7 ملفات", archiveLine("،", "مقبول", "20 % من اليوم", "7 ملفات"))

    @Test
    fun aMissingPartLeavesNoComma() = assertEquals("Fair, 7 files", archiveLine(",", "Fair", null, "7 files"))
}
