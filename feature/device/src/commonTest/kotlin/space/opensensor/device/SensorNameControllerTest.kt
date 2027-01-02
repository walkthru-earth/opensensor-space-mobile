package space.opensensor.device

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import space.opensensor.settings.NICKNAME_MAX
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SensorNameControllerTest {
    private val saved = MutableStateFlow<String?>("Balcony")
    private val stored = mutableListOf<String?>()
    private var broken = false

    private fun TestScope.naming() = SensorNameController(backgroundScope, saved) {
        if (broken) error("no space")
        stored += it
        saved.value = it
    }

    @Test
    fun theFieldStartsWithTheNameThatWasGivenAndSavesAnotherOne() = runTest(UnconfinedTestDispatcher()) {
        val naming = naming()
        assertEquals("Balcony", naming.state.value.draft)
        assertFalse(naming.state.value.canSave, "nothing changed yet")
        naming.edit(" Bedroom ")
        assertEquals("Balcony", naming.state.value.saved, "typing changes no page")
        assertTrue(naming.state.value.canSave)
        naming.save()
        assertEquals(listOf<String?>("Bedroom"), stored)
        assertEquals(SensorNameState("Bedroom", "Bedroom"), naming.state.value)
    }

    @Test
    fun anEmptyFieldGivesTheSensorItsOwnNameBack() = runTest(UnconfinedTestDispatcher()) {
        val naming = naming()
        naming.edit("  ")
        naming.save()
        assertEquals(listOf<String?>(null), stored)
        assertEquals(SensorNameState(), naming.state.value)
    }

    @Test
    fun aNameThatIsTooLongIsNotSaved() = runTest(UnconfinedTestDispatcher()) {
        val naming = naming()
        naming.edit("x".repeat(NICKNAME_MAX + 5))
        assertFalse(naming.state.value.valid)
        naming.save()
        assertEquals(emptyList(), stored)
        naming.edit("x".repeat(NICKNAME_MAX))
        assertTrue(naming.state.value.canSave)
    }

    @Test
    fun aNameThatCouldNotBeSavedStaysInTheField() = runTest(UnconfinedTestDispatcher()) {
        val naming = naming()
        broken = true
        naming.edit("Bedroom")
        naming.save()
        assertEquals(SensorNameState("Balcony", "Bedroom", failed = true), naming.state.value)
        broken = false
        naming.save()
        assertEquals(SensorNameState("Bedroom", "Bedroom"), naming.state.value)
    }
}
