package com.andrerinas.openheadunit.main

import com.andrerinas.openheadunit.connection.ConnectionStage
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.Connection
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.Input
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.Status
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.TileState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomePrimaryPolicyTest {

    private fun input(
        chosen: Set<Connection> = emptySet(),
        lastConnection: Connection? = null,
        usbPhoneDetected: Boolean = false,
        sessionActive: Boolean = false,
        reconnectTarget: Connection? = null,
        wifiScanning: Boolean = false,
        sessionConnection: Connection? = null,
        stage: ConnectionStage? = null,
        attemptConnection: Connection? = null,
        carPlayConnecting: Boolean = false,
        carPlayListening: Boolean = false,
    ) = Input(
        chosen = chosen,
        lastConnection = lastConnection,
        usbPhoneDetected = usbPhoneDetected,
        sessionActive = sessionActive,
        reconnectTarget = reconnectTarget,
        wifiScanning = wifiScanning,
        sessionConnection = sessionConnection,
        stage = stage,
        attemptConnection = attemptConnection,
        carPlayConnecting = carPlayConnecting,
        carPlayListening = carPlayListening,
    )

    @Test
    fun `nothing chosen and no history starts with Android Auto, keeps all platforms on dock, and shows dual actions`() {
        val decision = HomePrimaryPolicy.decide(input())
        assertEquals(Connection.ANDROID_AUTO, decision.primary)
        assertEquals(Status.READY, decision.status)
        assertTrue(decision.showDualPlatformActions)
        assertEquals(listOf(Connection.ANDROID_AUTO, Connection.CARPLAY, Connection.SELF), decision.barConnections)
    }

    @Test
    fun `the last connection is primary when idle`() {
        val decision = HomePrimaryPolicy.decide(input(lastConnection = Connection.CARPLAY))
        assertEquals(Connection.CARPLAY, decision.primary)
        assertTrue(decision.showDualPlatformActions)
        assertEquals(listOf(Connection.ANDROID_AUTO, Connection.CARPLAY, Connection.SELF), decision.barConnections)
    }

    @Test
    fun `a phone on USB favors Android Auto over CarPlay history`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.CARPLAY, usbPhoneDetected = true)
        )
        assertEquals(Connection.ANDROID_AUTO, decision.primary)
        assertEquals(Status.PHONE_DETECTED, decision.status)
        assertTrue(decision.showDualPlatformActions)
    }

    @Test
    fun `a phone on the cable is ignored when Android Auto is not enabled`() {
        val decision = HomePrimaryPolicy.decide(
            input(chosen = setOf(Connection.CARPLAY), usbPhoneDetected = true)
        )
        assertEquals(Connection.CARPLAY, decision.primary)
        assertEquals(Status.READY, decision.status)
        assertFalse(decision.showDualPlatformActions)
    }

    @Test
    fun `connections the user did not choose never reach the bar`() {
        val decision = HomePrimaryPolicy.decide(input(chosen = setOf(Connection.ANDROID_AUTO)))
        assertEquals(Connection.ANDROID_AUTO, decision.primary)
        assertEquals(listOf(Connection.ANDROID_AUTO), decision.barConnections)
        assertFalse(decision.showDualPlatformActions)
    }

    @Test
    fun `a last connection that is no longer chosen falls back to the first chosen one`() {
        val decision = HomePrimaryPolicy.decide(
            input(chosen = setOf(Connection.CARPLAY, Connection.SELF), lastConnection = Connection.ANDROID_AUTO)
        )
        assertEquals(Connection.CARPLAY, decision.primary)
        assertEquals(listOf(Connection.CARPLAY, Connection.SELF), decision.barConnections)
        assertFalse(decision.showDualPlatformActions)
    }

    @Test
    fun `Self Mode alone is the main button`() {
        val decision = HomePrimaryPolicy.decide(input(chosen = setOf(Connection.SELF)))
        assertEquals(Connection.SELF, decision.primary)
        assertEquals(Status.READY, decision.status)
        assertFalse(decision.showDualPlatformActions)
    }

    @Test
    fun `an active session focuses on the active platform and hides dual idle actions`() {
        for (primary in Connection.values()) {
            val decision = HomePrimaryPolicy.decide(
                input(
                    chosen = setOf(Connection.ANDROID_AUTO, Connection.CARPLAY, Connection.SELF),
                    sessionActive = true,
                    sessionConnection = primary,
                    usbPhoneDetected = true,
                    wifiScanning = true,
                )
            )
            assertEquals(primary, decision.primary)
            assertEquals(Status.ACTIVE_SESSION, decision.status)
            assertFalse(decision.showDualPlatformActions)
        }
    }

    @Test
    fun `the countdown names the connection it is about to try`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.ANDROID_AUTO, usbPhoneDetected = true, reconnectTarget = Connection.CARPLAY)
        )
        assertEquals(Connection.CARPLAY, decision.primary)
        assertEquals(Status.RECONNECTING, decision.status)
        assertFalse(decision.showDualPlatformActions)
    }

    @Test
    fun `searching only shows on Android Auto`() {
        assertEquals(
            Status.SEARCHING,
            HomePrimaryPolicy.decide(input(lastConnection = Connection.ANDROID_AUTO, wifiScanning = true)).status
        )
        assertEquals(
            Status.READY,
            HomePrimaryPolicy.decide(input(lastConnection = Connection.CARPLAY, wifiScanning = true)).status
        )
    }

    @Test
    fun `an Android Auto bring-up takes the card, hides dual idle actions, and marks its dock tile`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.CARPLAY, stage = ConnectionStage.SECURING)
        )
        assertEquals(Connection.ANDROID_AUTO, decision.primary)
        assertEquals(Status.CONNECTING, decision.status)
        assertEquals(ConnectionStage.SECURING, decision.stage)
        assertFalse(decision.showDualPlatformActions)
        assertEquals(TileState.CONNECTING, decision.tiles[Connection.ANDROID_AUTO])
        assertEquals(TileState.IDLE, decision.tiles[Connection.CARPLAY])
    }

    @Test
    fun `switching a phone over USB cable is an Android Auto bring-up`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.CARPLAY, stage = ConnectionStage.USB_SWITCHING)
        )
        assertEquals(Connection.ANDROID_AUTO, decision.primary)
        assertEquals(Status.CONNECTING, decision.status)
        assertEquals(TileState.CONNECTING, decision.tiles[Connection.ANDROID_AUTO])
    }

    @Test
    fun `CarPlay connecting focuses hero card on CarPlay even while AA is passively listening`() {
        val decision = HomePrimaryPolicy.decide(
            input(
                lastConnection = Connection.ANDROID_AUTO,
                stage = ConnectionStage.ARMED,
                carPlayConnecting = true,
            )
        )
        assertEquals(Connection.CARPLAY, decision.primary)
        assertEquals(Status.CONNECTING, decision.status)
        assertNull(decision.stage)
        assertFalse(decision.showDualPlatformActions)
        assertEquals(TileState.CONNECTING, decision.tiles[Connection.CARPLAY])
        assertEquals(TileState.IDLE, decision.tiles[Connection.ANDROID_AUTO])
        assertTrue(HomePrimaryPolicy.homeTellsBringUp(decision, cardOnScreen = true))
        assertFalse(HomePrimaryPolicy.homeTellsBringUp(decision, cardOnScreen = false))
    }

    @Test
    fun `a bring-up outranks the countdown it came from`() {
        val decision = HomePrimaryPolicy.decide(
            input(reconnectTarget = Connection.ANDROID_AUTO, stage = ConnectionStage.PHONE_JOINING)
        )
        assertEquals(Status.CONNECTING, decision.status)
    }

    @Test
    fun `listening for the phone keeps idle state and names the AA step`() {
        for (stage in listOf(ConnectionStage.ARMED, ConnectionStage.WAITING_FOR_PHONE, ConnectionStage.SEARCHING)) {
            val decision = HomePrimaryPolicy.decide(input(lastConnection = Connection.ANDROID_AUTO, stage = stage))
            assertEquals(Status.WAITING, decision.status)
            assertEquals(stage, decision.stage)
            assertEquals(TileState.IDLE, decision.tiles[Connection.ANDROID_AUTO])
            assertTrue(decision.showDualPlatformActions)
        }
    }

    @Test
    fun `listening on AA says nothing when CarPlay is primary`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.CARPLAY, stage = ConnectionStage.ARMED)
        )
        assertEquals(Connection.CARPLAY, decision.primary)
        assertEquals(Status.READY, decision.status)
        assertNull(decision.stage)
    }

    @Test
    fun `any USB device being attached is no bring-up`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.ANDROID_AUTO, stage = ConnectionStage.USB_ATTACHED)
        )
        assertEquals(Status.WAITING, decision.status)
        assertEquals(TileState.IDLE, decision.tiles[Connection.ANDROID_AUTO])
    }

    @Test
    fun `a phone named on the cable wins over the attached step`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.ANDROID_AUTO, usbPhoneDetected = true, stage = ConnectionStage.USB_ATTACHED)
        )
        assertEquals(Status.PHONE_DETECTED, decision.status)
    }

    @Test
    fun `a running session leaves no step on the card even if the tracker kept one`() {
        val decision = HomePrimaryPolicy.decide(
            input(
                lastConnection = Connection.ANDROID_AUTO,
                sessionActive = true,
                sessionConnection = Connection.ANDROID_AUTO,
                stage = ConnectionStage.STARTING_PROJECTION
            )
        )
        assertEquals(Connection.ANDROID_AUTO, decision.primary)
        assertEquals(Status.ACTIVE_SESSION, decision.status)
        assertNull(decision.stage)
    }

    @Test
    fun `only the tile of the running session shows it is connected`() {
        for (connection in Connection.values()) {
            val decision = HomePrimaryPolicy.decide(
                input(sessionActive = true, sessionConnection = connection)
            )
            Connection.values().forEach {
                val expected = if (it == connection) TileState.ACTIVE else TileState.IDLE
                assertEquals(expected, decision.tiles[it])
            }
        }
    }

    @Test
    fun `a scan during the stack's own WiFi search keeps the step on the card`() {
        val searching = input(lastConnection = Connection.ANDROID_AUTO, stage = ConnectionStage.SEARCHING)
        val withScan = HomePrimaryPolicy.decide(searching.copy(wifiScanning = true))
        val withoutScan = HomePrimaryPolicy.decide(searching)
        assertEquals(Status.WAITING, withScan.status)
        assertEquals(ConnectionStage.SEARCHING, withScan.stage)
        assertEquals(withoutScan.status, withScan.status)
    }

    @Test
    fun `a scan with no bring-up behind it is still a search the user can repeat`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.ANDROID_AUTO, wifiScanning = true, stage = ConnectionStage.USB_ATTACHED)
        )
        assertEquals(Status.SEARCHING, decision.status)
    }

    @Test
    fun `the pill comes back on a page without the card`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.ANDROID_AUTO, stage = ConnectionStage.WAKING_PHONE)
        )
        assertEquals(true, HomePrimaryPolicy.homeTellsBringUp(decision, cardOnScreen = true))
        assertEquals(false, HomePrimaryPolicy.homeTellsBringUp(decision, cardOnScreen = false))
    }

    @Test
    fun `without a bring-up the home tells nothing`() {
        assertEquals(false, HomePrimaryPolicy.homeTellsBringUp(HomePrimaryPolicy.decide(input()), cardOnScreen = true))
        assertEquals(false, HomePrimaryPolicy.homeTellsBringUp(null, cardOnScreen = true))
    }

    @Test
    fun `bar always keeps every enabled platform entry point regardless of page count`() {
        val decision = HomePrimaryPolicy.decide(input())
        assertEquals(
            listOf(Connection.ANDROID_AUTO, Connection.CARPLAY, Connection.SELF),
            HomePrimaryPolicy.barConnections(decision, emptySet(), carriesEveryConnection = false)
        )
        assertEquals(
            listOf(Connection.ANDROID_AUTO, Connection.CARPLAY, Connection.SELF),
            HomePrimaryPolicy.barConnections(decision, emptySet(), carriesEveryConnection = true)
        )
    }

    @Test
    fun `CarPlay connecting hides floating pill while hero card is on screen`() {
        val decision = HomePrimaryPolicy.decide(input(carPlayConnecting = true))
        assertEquals(Connection.CARPLAY, decision.primary)
        assertEquals(Status.CONNECTING, decision.status)
        assertEquals(true, HomePrimaryPolicy.homeTellsBringUp(decision, cardOnScreen = true))
        assertEquals(false, HomePrimaryPolicy.homeTellsBringUp(decision, cardOnScreen = false))
    }

    @Test
    fun `the countdown towards the connection that is listening hides the pill`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.ANDROID_AUTO, reconnectTarget = Connection.ANDROID_AUTO, stage = ConnectionStage.SEARCHING)
        )
        assertEquals(Status.RECONNECTING, decision.status)
        assertNull(decision.stage)
        assertEquals(true, HomePrimaryPolicy.homeTellsBringUp(decision, cardOnScreen = true))
        assertEquals(false, HomePrimaryPolicy.homeTellsBringUp(decision, cardOnScreen = false))
    }

    @Test
    fun `once the countdown is cancelled the card keeps telling the step`() {
        val decision = HomePrimaryPolicy.decide(
            input(lastConnection = Connection.ANDROID_AUTO, stage = ConnectionStage.SEARCHING)
        )
        assertEquals(Status.WAITING, decision.status)
        assertEquals(ConnectionStage.SEARCHING, decision.stage)
        assertEquals(true, HomePrimaryPolicy.homeTellsBringUp(decision, cardOnScreen = true))
    }
}
