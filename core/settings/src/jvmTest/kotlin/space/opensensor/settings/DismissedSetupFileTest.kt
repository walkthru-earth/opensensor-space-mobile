package space.opensensor.settings

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** The file of the dismissed sensors when it is damaged. */
class DismissedSetupFileTest {
    @Test
    fun aDamagedFileIsAnEmptyListThatCanBeWrittenAgain() = runBlocking {
        val dir = Files.createTempDirectory("dismissed-corrupt").toFile()
        try {
            val file = File(dir, DismissedSetupStore.RELATIVE_PATH)
            file.parentFile.mkdirs()
            file.writeText("not a settings file")
            val store = createDismissedSetupStore { file.absolutePath }
            assertEquals(emptySet(), store.ids.first())
            store.set("AA", true)
            assertEquals(setOf("aa"), store.ids.first())
        } finally {
            dir.deleteRecursively()
        }
    }
}
