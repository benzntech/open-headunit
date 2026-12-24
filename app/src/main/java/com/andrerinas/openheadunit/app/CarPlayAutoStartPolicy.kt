package com.andrerinas.openheadunit.app

/**
 * The gate for a Bluetooth ACL connect starting native Wireless CarPlay (BS-180 P4, the native
 * successor to the reverted BS-93 DiPlay delivery). Pure and table-tested:
 * [CarPlayAutoStartReceiver] turns Android state into a [State] and asks; the decision lives here,
 * next to the AA twin in [BtAutoStartRearmPolicy].
 *
 * All five legs must hold. Android Auto and CarPlay are deliberately mutually exclusive at the
 * door: starting a CarPlay session while Android Auto is mid-projection would drop both, and
 * re-dialing a phone that is already live wastes the iAP2 bring-up.
 */
object CarPlayAutoStartPolicy {

    data class State(
        val autoReconnectEnabled: Boolean,
        val macInAutoStartList: Boolean,
        val userUnlocked: Boolean,
        val androidAutoConnected: Boolean,
        val carPlayRunning: Boolean,
    )

    fun shouldLaunch(state: State): Boolean =
        state.autoReconnectEnabled &&
                state.macInAutoStartList &&
                state.userUnlocked &&
                !state.androidAutoConnected &&
                !state.carPlayRunning
}
