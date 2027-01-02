package space.opensensor.ui.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetupStartTest {
    private val byHand = SetupStart(resume = null, pick = null, pickName = null, offer = false)
    private val byItself = SetupStart(resume = null, pick = "A", pickName = "OS-1", offer = true)

    @Test
    fun `a wizard that had paired a sensor goes on with it`() {
        val resumed = SetupStart(resume = "B", pick = null, pickName = null, offer = false)
        assertEquals(resumed, byHand.restored(paired = "B"))
        assertEquals("the offer is over, so closing dismisses nothing", resumed, byItself.restored(paired = "B"))
    }

    @Test
    fun `a page that opened by itself and was never used stays closed`() {
        assertNull(byItself.restored(paired = null))
        assertEquals(byHand, byHand.restored(paired = null))
    }
}
