package space.opensensor.shell

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Where a phone opens (owner decision 2027-01-02). */
class FirstTabTest {
    @Test
    fun aPhoneWithASensorOpensOnItsSensorsAndOneWithoutOnTheMap() = runTest {
        assertEquals(TopTab.MY_DEVICES, firstTab { true })
        assertEquals(TopTab.DISCOVER, firstTab { false })
    }

    @Test
    fun savedSensorsThatCannotBeReadOpenTheMap() = runTest {
        assertEquals(TopTab.DISCOVER, firstTab { error("the database is not open") })
    }

    @Test
    fun aSlowReadDoesNotHoldTheAppForLong() = runTest {
        assertEquals(TopTab.DISCOVER, firstTab { awaitCancellation() })
        assertEquals(2_000, currentTime)
    }
}
