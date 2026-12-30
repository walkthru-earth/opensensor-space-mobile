package space.opensensor.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DismissedSetupStoreTest {
    @Test
    fun aDismissedSensorIsKeptAcrossARestartUntilItIsAdded() = runTest {
        val file = MemoryStore()
        val store = DismissedSetupStore(file)
        assertEquals(emptySet(), store.ids.first())
        store.set("AA:BB", true)
        store.set("CC:DD", true)
        store.set("aa:bb", true)
        val restarted = DismissedSetupStore(MemoryStore(file.state.value))
        assertEquals(setOf("aa:bb", "cc:dd"), restarted.ids.first(), "one entry per sensor, any case")

        store.set("AA:BB", false)
        assertEquals(setOf("cc:dd"), store.ids.first())
        store.set("CC:DD", false)
        assertTrue(file.state.value.asMap().isEmpty(), "an empty list leaves no key")
    }

    @Test
    fun theListKeepsOnlyTheNewest() = runTest {
        val store = DismissedSetupStore(MemoryStore())
        val max = DismissedSetupStore.MAX
        repeat(max) { store.set("s$it", true) }
        // Closed again, so it is the newest now and the next oldest one goes instead.
        store.set("s0", true)
        store.set("new", true)
        val kept = store.ids.first()
        assertEquals(max, kept.size)
        assertTrue("new" in kept && "s0" in kept)
        assertFalse("s1" in kept)
    }

    @Test
    fun aListThatCannotBeReadIsEmpty() = runTest {
        val broken = object : DataStore<Preferences> {
            override val data = flow<Preferences> { error("cannot read") }
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = error("cannot write")
        }
        assertEquals(emptySet(), DismissedSetupStore(broken).ids.first())
    }
}
