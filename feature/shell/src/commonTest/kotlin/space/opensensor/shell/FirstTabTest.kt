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

    @Test
    fun anAppThatComesBackToTheMapOpensTheSensorAddedSince() = runTest {
        assertEquals(TopTab.MY_DEVICES, homeAfterReturn(TopTab.DISCOVER, { true }) { true })
        assertEquals(TopTab.DISCOVER, homeAfterReturn(TopTab.DISCOVER, { true }) { false })
        assertEquals(TopTab.DISCOVER, homeAfterReturn(TopTab.DISCOVER, { true }) { error("the database is not open") })
    }

    @Test
    fun aPageSomebodyOpenedStays() = runTest {
        assertEquals(TopTab.DISCOVER, homeAfterReturn(TopTab.DISCOVER, { false }) { true })
        var onFirstPage = true
        val tapped = homeAfterReturn(TopTab.DISCOVER, { onFirstPage }) {
            onFirstPage = false
            true
        }
        assertEquals(TopTab.DISCOVER, tapped, "a tap while the sensors were read")
    }

    @Test
    fun aPhoneThatLostItsLastSensorStaysWhereANewOneIsAdded() = runTest {
        assertEquals(TopTab.MY_DEVICES, homeAfterReturn(TopTab.MY_DEVICES, { true }) { false })
    }
}
