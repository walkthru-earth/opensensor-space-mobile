package space.opensensor.data.sync

import space.opensensor.data.protocol.Advertisement
import space.opensensor.data.protocol.DeviceConfig
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThingSetupPolicyTest {
    private val cell = "8828308281fffff"
    private val noFlags = 0

    private fun page(mobility: String?, cell: String?, location: Boolean = true, setup: Int? = null, setupV: Int? = null, ack: Int? = null): DeviceConfig {
        val loc = if (location) """"location":{"cell":${cell?.let { "\"$it\"" } ?: "null"},"resolution":8,"country":""}""" else null
        val fields = listOfNotNull(
            mobility?.let { """"mobility":"$it"""" },
            setup?.let { """"setup":$it""" },
            setupV?.let { """"setup_v":$it""" },
            ack?.let { """"setup_ack":$it""" },
        )
        val thing = if (fields.isEmpty()) null else """"thing":{${fields.joinToString(",")}}"""
        return DeviceConfig.parse("{" + listOfNotNull(loc, thing).joinToString(",") + "}")
    }

    @Test
    fun `bit 6 alone needs setup`() {
        assertTrue(ThingSetupPolicy.needsSetup(Advertisement.FLAG_SETUP, null))
        assertTrue(ThingSetupPolicy.needsSetup(Advertisement.FLAG_SETUP or Advertisement.FLAG_NEW_FILES, page("fixed", cell)))
        assertTrue(ThingSetupPolicy.needsSetup(Advertisement.FLAG_SETUP, page("moving", "")))
    }

    @Test
    fun `page 1 setup 1 needs setup`() {
        assertTrue(ThingSetupPolicy.needsSetup(noFlags, page("fixed", cell, setup = 1)))
        assertTrue(ThingSetupPolicy.needsSetup(null, page("moving", "", setup = 1)))
    }

    @Test
    fun `page 1 setup 0 never lowers the location floor`() {
        assertTrue(ThingSetupPolicy.needsSetup(noFlags, page("fixed", "", setup = 0)))
        assertFalse(ThingSetupPolicy.needsSetup(noFlags, page("fixed", cell, setup = 0)))
        // Bit 6 from the advert still wins.
        assertTrue(ThingSetupPolicy.needsSetup(Advertisement.FLAG_SETUP, page("fixed", cell, setup = 0)))
    }

    @Test
    fun `a fixed Thing with a cell needs nothing`() {
        assertFalse(ThingSetupPolicy.needsSetup(noFlags, page("fixed", cell)))
        // A coarser cell kept from before the res 8 rule is still a cell.
        assertFalse(ThingSetupPolicy.needsSetup(noFlags, page("fixed", "85283083fffffff")))
    }

    @Test
    fun `a fixed Thing with a null or malformed cell needs setup`() {
        assertTrue(ThingSetupPolicy.needsSetup(noFlags, page("fixed", null)))
        assertTrue(ThingSetupPolicy.needsSetup(noFlags, page("fixed", "not a cell")))
        assertTrue(ThingSetupPolicy.needsSetup(noFlags, page("fixed", null, location = false)))
    }

    @Test
    fun `absent mobility on a page that reports location counts as fixed`() {
        assertTrue(ThingSetupPolicy.needsSetup(noFlags, page(null, "")))
        assertFalse(ThingSetupPolicy.needsSetup(noFlags, page(null, cell)))
        assertFalse(ThingSetupPolicy.needsSetup(noFlags, DeviceConfig.parse("{}")))
    }

    @Test
    fun `a moving Thing never needs a cell and an unknown mobility claims nothing`() {
        assertFalse(ThingSetupPolicy.needsSetup(noFlags, page("moving", "")))
        assertFalse(ThingSetupPolicy.needsSetup(null, page("moving", null, location = false)))
        assertFalse(ThingSetupPolicy.needsSetup(noFlags, page("drifting", "")))
    }

    @Test
    fun `a board that says it is set up is not asked again for the steps of a newer template`() {
        // Set up with another phone or an older app, so its setup record is empty or names another list.
        assertFalse(ThingSetupPolicy.needsSetup(noFlags, page("fixed", cell, setup = 0, setupV = 0, ack = 0)))
        assertFalse(ThingSetupPolicy.needsSetup(null, page("fixed", cell, setup = 0, setupV = 7, ack = 1)))
    }

    @Test
    fun `page 1 unavailable claims nothing without bit 6`() {
        assertFalse(ThingSetupPolicy.needsSetup(noFlags, null))
        assertFalse(ThingSetupPolicy.needsSetup(null, null))
        // The other flag bits say nothing about setup.
        assertFalse(ThingSetupPolicy.needsSetup(0x3f or 0x80, null))
    }
}
