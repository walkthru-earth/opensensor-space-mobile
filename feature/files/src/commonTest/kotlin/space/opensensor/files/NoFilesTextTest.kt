package space.opensensor.files

import space.opensensor.files.resources.Res
import space.opensensor.files.resources.files_none_detailed
import space.opensensor.files.resources.files_none_simple
import space.opensensor.files.resources.files_none_simple_recording
import kotlin.test.Test
import kotlin.test.assertEquals

class NoFilesTextTest {
    @Test
    fun anEmptyListPromisesAFileOnlyWhileTheSensorSavesItsRows() {
        assertEquals(Res.string.files_none_simple_recording, noFilesText(detailed = false, savesRows = true))
        assertEquals(Res.string.files_none_simple, noFilesText(detailed = false, savesRows = false))
        assertEquals(Res.string.files_none_detailed, noFilesText(detailed = true, savesRows = false))
    }
}
