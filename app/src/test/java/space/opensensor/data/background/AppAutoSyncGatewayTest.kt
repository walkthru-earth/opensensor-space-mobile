package space.opensensor.data.background

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import space.opensensor.collection.StopSource
import space.opensensor.data.CollectionAdmission
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.TransportFactory
import space.opensensor.data.demo.DemoDevices
import space.opensensor.data.di.PlaceModule
import space.opensensor.data.lan.LanDiscovery
import space.opensensor.data.lan.LanDiscoveryState
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.settings.SettingsModule
import java.lang.reflect.Proxy

/** What the app itself hands a background run, with its real settings file. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AppAutoSyncGatewayTest {
    private val unusedDao = Proxy.newProxyInstance(KnownDeviceDao::class.java.classLoader, arrayOf(KnownDeviceDao::class.java)) { _, m, _ -> error(m.name) } as KnownDeviceDao

    @Test
    fun `a worker run hears which sensor Bluetooth refused`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val io = StandardTestDispatcher(testScheduler)
        val discovery = LanDiscovery(context)
        val settings = SettingsModule.provideSensorSettings(SettingsModule.provideSettingsRepository(context), PlaceModule.providePlaceReceipts(context))
        val app = AppAutoSyncGateway(
            context,
            DeviceConnectionManager({ error("no link here") }, LanDiscoveryState(discovery, unusedDao, backgroundScope, io), CollectionAdmission(), backgroundScope, io),
            unusedDao,
            discovery,
            TransportFactory(context, io, DemoDevices.None),
            settings,
        )
        val run = app.forRun("synthetic-worker", { _, _ -> null }, { StopSource.SYSTEM }) { _, _ -> }

        settings.setBluetoothRefused(REFUSED, true)
        assertTrue(run.refusedOverBluetooth(REFUSED))
        assertFalse(run.refusedOverBluetooth(OTHER))
        settings.setBluetoothRefused(REFUSED, false)
        assertFalse("accepted again", run.refusedOverBluetooth(REFUSED))
    }

    private companion object {
        const val REFUSED = "AA:BB:CC:DD:EE:01"
        const val OTHER = "AA:BB:CC:DD:EE:02"
    }
}
