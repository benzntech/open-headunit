package com.andrerinas.openheadunit.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.Settings

/**
 * CarPlay twin of [AutoStartReceiver] (BS-180 P4, native successor to BS-93): when a paired
 * iPhone's Bluetooth connects, ask [AapService] to start native Wireless CarPlay instead of
 * arming Android Auto.
 *
 * Both gating preferences live in device-protected storage, so they are readable at locked boot
 * the way the BT MAC list is; the decision itself is [CarPlayAutoStartPolicy] — all five legs,
 * unit-tested independently of Android.
 */
class CarPlayAutoStartReceiver : BroadcastReceiver() {

    internal class Dependencies(
        val getAutoStartBtMacs: (Context) -> Set<String> = Settings::getAutoStartBtMacs,
        val isUserUnlocked: (Context) -> Boolean = { ctx ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                (ctx.getSystemService(Context.USER_SERVICE) as? UserManager)?.isUserUnlocked == true
            } else {
                true
            }
        },
        val isCarPlayAutoReconnectEnabled: (Context) -> Boolean = Settings::isCarPlayAutoReconnectEnabled,
        val isAndroidAutoConnected: (Context) -> Boolean = { ctx ->
            try {
                val comm = App.provide(ctx).commManager
                comm.isConnected || comm.connectionState.value is CommManager.ConnectionState.Connecting
            } catch (_: Exception) {
                AppLog.d("CarPlayAutoStartReceiver: cannot read AA state, assuming not connected")
                false
            }
        },
        val isCarPlayRunning: () -> Boolean = {
            val svc = AapService.instance
            svc?.carPlayNativeManagerIfMade?.isLive == true ||
                svc?.carPlayWirelessManagerIfMade?.isLive == true
        },
        val launchCarPlay: (Context, String) -> Unit = { ctx, mac ->
            val serviceIntent = Intent(ctx, AapService::class.java)
                .setAction(AapService.ACTION_CARPLAY_BT_AUTO_START)
                .putExtra(AapService.EXTRA_CARPLAY_DEVICE_MAC, mac)
            try {
                ContextCompat.startForegroundService(ctx, serviceIntent)
            } catch (e: Exception) {
                AppLog.e("CarPlayAutoStartReceiver: failed to start AapService: ${e.message}")
            }
        },
    )

    override fun onReceive(context: Context, intent: Intent) {
        handle(context, intent, Dependencies())
    }

    @SuppressLint("MissingPermission")
    internal fun handle(context: Context, intent: Intent, deps: Dependencies) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return

        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        } ?: return

        val address = device.address?.takeIf { it.isNotBlank() } ?: return

        // Device-protected storage: readable at locked boot without touching credential storage.
        val macInList = deps.getAutoStartBtMacs(context).any { it.equals(address, ignoreCase = true) }
        if (!macInList) {
            AppLog.d("CarPlayAutoStartReceiver: $address not in the auto-start list, ignoring")
            return
        }

        val userUnlocked = deps.isUserUnlocked(context)
        if (!userUnlocked) {
            AppLog.w("CarPlayAutoStartReceiver: $address matched, device is locked, ignoring.")
            return
        }

        val autoReconnectEnabled = deps.isCarPlayAutoReconnectEnabled(context)
        val aaConnected = deps.isAndroidAutoConnected(context)
        val carPlayRunning = deps.isCarPlayRunning()

        val decision = CarPlayAutoStartPolicy.shouldLaunch(
            CarPlayAutoStartPolicy.State(
                autoReconnectEnabled = autoReconnectEnabled,
                macInAutoStartList = macInList,
                userUnlocked = userUnlocked,
                androidAutoConnected = aaConnected,
                carPlayRunning = carPlayRunning,
            )
        )
        if (!decision) {
            AppLog.d(
                "CarPlayAutoStartReceiver: $address matched, gate closed " +
                    "(reconnect=$autoReconnectEnabled, unlocked=$userUnlocked, aaConnected=$aaConnected, cpRunning=$carPlayRunning)"
            )
            return
        }

        val label = try {
            device.name ?: address
        } catch (_: SecurityException) {
            address
        }
        AppLog.i("CarPlayAutoStartReceiver: $label ($address) matched — auto-starting native CarPlay")
        deps.launchCarPlay(context, address)
    }
}
