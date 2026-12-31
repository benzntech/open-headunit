package com.andrerinas.openheadunit.main

import com.andrerinas.openheadunit.connection.ConnectionStage

/**
 * Which platform/mode the home screen's hero card focuses on, what it says about it, and which
 * entry tiles appear on the dock.
 *
 * Layman-first model: Android Auto (both USB and Wireless) and Apple CarPlay (both USB and Wireless)
 * are presented as platform entry points rather than raw transport names, with Self Mode as a
 * secondary tile. Pure, so every combination is a unit test rather than a head unit.
 */
object HomePrimaryPolicy {

    /** In the order the dock bar lists them. */
    enum class Connection { ANDROID_AUTO, CARPLAY, SELF }

    enum class Status {
        /** A projection is running: the card focuses on the active platform + device with Return / Disconnect. */
        ACTIVE_SESSION,
        /** A connection is on its way: the card names the platform + device and offers to cancel it. */
        CONNECTING,
        /** The auto-connect delay is counting down towards [Decision.primary]. */
        RECONNECTING,
        SEARCHING,
        /** The stack is listening for the phone; nothing is on its way yet. */
        WAITING,
        PHONE_DETECTED,
        READY,
    }

    /** What a connection's tile on the bar says about it. */
    enum class TileState { IDLE, CONNECTING, ACTIVE }

    data class Input(
        /** The user's enabled entry points; empty means all of them. */
        val chosen: Set<Connection>,
        val lastConnection: Connection?,
        val usbPhoneDetected: Boolean,
        val sessionActive: Boolean,
        /** Set while the auto-connect delay runs, to the connection it is about to try. */
        val reconnectTarget: Connection?,
        val wifiScanning: Boolean,
        /** What the running session belongs to; null when there is none or it is not known. */
        val sessionConnection: Connection? = null,
        /** The Android Auto bring-up step; null when the AA stack is down. */
        val stage: ConnectionStage? = null,
        /** What a connection still coming up belongs to, once known. */
        val attemptConnection: Connection? = null,
        /** True while CarPlay (wired or wireless) is actively connecting before [sessionActive]. */
        val carPlayConnecting: Boolean = false,
        /** True while CarPlayWireless is armed and listening for an iPhone. */
        val carPlayListening: Boolean = false,
    )

    data class Decision(
        val primary: Connection,
        val status: Status,
        val barConnections: List<Connection>,
        /** The step the card names, only while it is [Status.CONNECTING] or [Status.WAITING] for AA. */
        val stage: ConnectionStage? = null,
        val tiles: Map<Connection, TileState> = emptyMap(),
        /**
         * The countdown is about to try the connection whose listening step is running, so the card
         * already stands for that bring-up even though it shows the countdown instead of the step.
         */
        val countdownOverStage: Boolean = false,
        /**
         * True when idle and both Android Auto and Apple CarPlay are enabled, so the hero card
         * shows explicit "Connect Android Auto" and "Connect Apple CarPlay" entry buttons.
         */
        val showDualPlatformActions: Boolean = false,
    )

    /**
     * Steps where the stack is only listening. They can last all day on a unit that keeps its
     * wireless side up, so they must not turn the card into a progress screen.
     */
    private val listeningStages = setOf(
        ConnectionStage.ARMED,
        ConnectionStage.WAITING_FOR_PHONE,
        ConnectionStage.SEARCHING,
        // Any USB device reports it, a flash drive included, so it is no promise of a phone.
        ConnectionStage.USB_ATTACHED,
    )

    private val idleStatuses = setOf(
        Status.READY,
        Status.WAITING,
        Status.SEARCHING,
        Status.PHONE_DETECTED,
    )

    /** The connection a bring-up step belongs to. Self Mode reports no steps of its own. */
    fun connectionOf(stage: ConnectionStage): Connection = Connection.ANDROID_AUTO

    fun decide(input: Input): Decision {
        val available = Connection.values().filter { input.chosen.isEmpty() || it in input.chosen }
        val primary = primaryOf(input, available)
        val status = statusOf(input, primary)
        val stage = input.stage.takeIf {
            primary == Connection.ANDROID_AUTO && (status == Status.CONNECTING || status == Status.WAITING)
        }
        val tiles = Connection.values().associateWith { tileState(input, status, primary, it) }
        val countdownOverStage = status == Status.RECONNECTING && stageOn(input, primary)
        val showDualPlatformActions =
            Connection.ANDROID_AUTO in available &&
                Connection.CARPLAY in available &&
                status in idleStatuses
        return Decision(
            primary = primary,
            status = status,
            barConnections = available,
            stage = stage,
            tiles = tiles,
            countdownOverStage = countdownOverStage,
            showDualPlatformActions = showDualPlatformActions,
        )
    }

    private fun connecting(input: Input): Boolean =
        !input.sessionActive && (
            input.carPlayConnecting ||
                (input.stage != null && input.stage !in listeningStages) ||
                input.attemptConnection != null
            )

    private fun primaryOf(input: Input, available: List<Connection>): Connection = when {
        // The session the card leads back to, even for a mode the user later unchose.
        input.sessionActive && input.sessionConnection != null -> input.sessionConnection
        !input.sessionActive && input.carPlayConnecting -> Connection.CARPLAY
        !input.sessionActive && input.stage != null && input.stage !in listeningStages ->
            input.attemptConnection ?: connectionOf(input.stage)
        !input.sessionActive && input.attemptConnection != null -> input.attemptConnection
        // The countdown names what is about to happen, even for a mode the user later unchose.
        input.reconnectTarget != null -> input.reconnectTarget
        // A phone on the cable is a stronger hint than history: it was plugged in to be used.
        input.usbPhoneDetected && Connection.ANDROID_AUTO in available -> Connection.ANDROID_AUTO
        input.lastConnection != null && input.lastConnection in available -> input.lastConnection
        else -> available.first()
    }

    private fun statusOf(input: Input, primary: Connection): Status = when {
        input.sessionActive -> Status.ACTIVE_SESSION
        connecting(input) -> Status.CONNECTING
        input.reconnectTarget != null -> Status.RECONNECTING
        primary == Connection.ANDROID_AUTO && input.wifiScanning && !wifiStageOn(input) -> Status.SEARCHING
        primary == Connection.ANDROID_AUTO && input.usbPhoneDetected -> Status.PHONE_DETECTED
        primary == Connection.CARPLAY && input.carPlayListening -> Status.WAITING
        stageOn(input, primary) -> Status.WAITING
        else -> Status.READY
    }

    private fun wifiStageOn(input: Input): Boolean =
        input.stage != null &&
            input.stage != ConnectionStage.USB_ATTACHED &&
            input.stage != ConnectionStage.USB_SWITCHING

    private fun stageOn(input: Input, connection: Connection): Boolean =
        input.stage != null && connectionOf(input.stage) == connection

    /**
     * All chosen platform entry points stay visible on the dock bar (Android Auto, Apple CarPlay,
     * Self Mode) so both cards and dock tiles always offer explicit entry points.
     */
    fun barConnections(decision: Decision, chosen: Set<Connection>, carriesEveryConnection: Boolean): List<Connection> =
        decision.barConnections

    /**
     * Whether the home tells the bring-up itself, so the floating status pill can stay down.
     * When the hero card is on screen and either tells the AA bring-up stage, counts down over it,
     * or focuses on an in-flight CarPlay connection, the pill does not float redundantly over Home.
     */
    fun homeTellsBringUp(decision: Decision?, cardOnScreen: Boolean): Boolean =
        cardOnScreen && decision != null && (
            decision.stage != null ||
                decision.countdownOverStage ||
                (decision.primary == Connection.CARPLAY && decision.status == Status.CONNECTING)
            )

    private fun tileState(input: Input, status: Status, primary: Connection, connection: Connection): TileState = when {
        input.sessionActive && input.sessionConnection == connection -> TileState.ACTIVE
        status == Status.CONNECTING && primary == connection -> TileState.CONNECTING
        else -> TileState.IDLE
    }
}
