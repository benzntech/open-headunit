package com.andrerinas.openheadunit.app

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import com.andrerinas.openheadunit.utils.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [24, 35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CarPlayAutoStartReceiverTest {

    private val mac = "AA:BB:CC:DD:EE:FF"

    private fun aclConnectedIntent(address: String = mac): Intent {
        val device: BluetoothDevice = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address)
        return Intent(BluetoothDevice.ACTION_ACL_CONNECTED)
            .putExtra(BluetoothDevice.EXTRA_DEVICE, device)
    }

    private fun deps(
        macs: Set<String> = setOf(mac),
        userUnlocked: Boolean = true,
        autoReconnectEnabled: Boolean = true,
        androidAutoConnected: Boolean = false,
        carPlayRunning: Boolean = false,
        onLaunch: (String) -> Unit,
    ) = CarPlayAutoStartReceiver.Dependencies(
        getAutoStartBtMacs = { macs },
        isUserUnlocked = { userUnlocked },
        isCarPlayAutoReconnectEnabled = { autoReconnectEnabled },
        isAndroidAutoConnected = { androidAutoConnected },
        isCarPlayRunning = { carPlayRunning },
        launchCarPlay = { _, addr -> onLaunch(addr) },
    )

    @Test
    fun `launches when all guards allow and matches MAC case-insensitively`() {
        val ctx = RuntimeEnvironment.getApplication()
        val launched = mutableListOf<String>()
        CarPlayAutoStartReceiver().handle(
            ctx,
            aclConnectedIntent(mac),
            deps(macs = setOf(mac.lowercase()), onLaunch = launched::add),
        )
        assertEquals(listOf(mac), launched)
    }

    @Test
    fun `ignores non-ACL_CONNECTED actions`() {
        val ctx = RuntimeEnvironment.getApplication()
        val launched = mutableListOf<String>()
        val intent = Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            .putExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac))
        CarPlayAutoStartReceiver().handle(ctx, intent, deps(onLaunch = launched::add))
        assertTrue(launched.isEmpty())
    }

    @Test
    fun `ignores unlisted MAC without checking unlock or AA state`() {
        val ctx = RuntimeEnvironment.getApplication()
        val launched = mutableListOf<String>()
        var unlockChecked = false
        var aaChecked = false
        CarPlayAutoStartReceiver().handle(
            ctx,
            aclConnectedIntent(mac),
            CarPlayAutoStartReceiver.Dependencies(
                getAutoStartBtMacs = { setOf("11:22:33:44:55:66") },
                isUserUnlocked = { unlockChecked = true; true },
                isCarPlayAutoReconnectEnabled = { true },
                isAndroidAutoConnected = { aaChecked = true; false },
                isCarPlayRunning = { false },
                launchCarPlay = { _, addr -> launched.add(addr) },
            ),
        )
        assertTrue(launched.isEmpty())
        assertFalse(unlockChecked)
        assertFalse(aaChecked)
    }

    @Test
    fun `ignores locked device without probing AA state`() {
        val ctx = RuntimeEnvironment.getApplication()
        val launched = mutableListOf<String>()
        var aaChecked = false
        CarPlayAutoStartReceiver().handle(
            ctx,
            aclConnectedIntent(mac),
            CarPlayAutoStartReceiver.Dependencies(
                getAutoStartBtMacs = { setOf(mac) },
                isUserUnlocked = { false },
                isCarPlayAutoReconnectEnabled = { true },
                isAndroidAutoConnected = { aaChecked = true; false },
                isCarPlayRunning = { false },
                launchCarPlay = { _, addr -> launched.add(addr) },
            ),
        )
        assertTrue(launched.isEmpty())
        assertFalse(aaChecked)
    }

    @Test
    fun `skips launch when autoReconnect is off`() {
        val ctx = RuntimeEnvironment.getApplication()
        val launched = mutableListOf<String>()
        CarPlayAutoStartReceiver().handle(
            ctx,
            aclConnectedIntent(mac),
            deps(autoReconnectEnabled = false, onLaunch = launched::add),
        )
        assertTrue(launched.isEmpty())
    }

    @Test
    fun `skips launch when Android Auto is active`() {
        val ctx = RuntimeEnvironment.getApplication()
        val launched = mutableListOf<String>()
        CarPlayAutoStartReceiver().handle(
            ctx,
            aclConnectedIntent(mac),
            deps(androidAutoConnected = true, onLaunch = launched::add),
        )
        assertTrue(launched.isEmpty())
    }

    @Test
    fun `skips launch when CarPlay is already live`() {
        val ctx = RuntimeEnvironment.getApplication()
        val launched = mutableListOf<String>()
        CarPlayAutoStartReceiver().handle(
            ctx,
            aclConnectedIntent(mac),
            deps(carPlayRunning = true, onLaunch = launched::add),
        )
        assertTrue(launched.isEmpty())
    }

    @Test
    fun `device-protected mirror stores and clears carPlayAutoReconnect`() {
        val ctx = RuntimeEnvironment.getApplication()
        assertFalse(Settings.isCarPlayAutoReconnectEnabled(ctx))
        Settings.syncCarPlayAutoReconnectToDeviceStorage(ctx, true)
        assertTrue(Settings.isCarPlayAutoReconnectEnabled(ctx))
        Settings.syncCarPlayAutoReconnectToDeviceStorage(ctx, false)
        assertFalse(Settings.isCarPlayAutoReconnectEnabled(ctx))
    }
}
