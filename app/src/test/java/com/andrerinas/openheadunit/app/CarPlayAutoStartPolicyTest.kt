package com.andrerinas.openheadunit.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayAutoStartPolicyTest {

    private fun state(
        autoReconnectEnabled: Boolean = true,
        macInAutoStartList: Boolean = true,
        userUnlocked: Boolean = true,
        androidAutoConnected: Boolean = false,
        carPlayRunning: Boolean = false,
    ) = CarPlayAutoStartPolicy.State(
        autoReconnectEnabled = autoReconnectEnabled,
        macInAutoStartList = macInAutoStartList,
        userUnlocked = userUnlocked,
        androidAutoConnected = androidAutoConnected,
        carPlayRunning = carPlayRunning,
    )

    @Test
    fun `all five legs open launches`() {
        assertTrue(CarPlayAutoStartPolicy.shouldLaunch(state()))
    }

    @Test
    fun `disabled auto reconnect never launches`() {
        assertFalse(CarPlayAutoStartPolicy.shouldLaunch(state(autoReconnectEnabled = false)))
    }

    @Test
    fun `an unknown phone never launches`() {
        assertFalse(CarPlayAutoStartPolicy.shouldLaunch(state(macInAutoStartList = false)))
    }

    @Test
    fun `a locked device never launches`() {
        assertFalse(CarPlayAutoStartPolicy.shouldLaunch(state(userUnlocked = false)))
    }

    @Test
    fun `a live Android Auto session vetoes CarPlay`() {
        assertFalse(CarPlayAutoStartPolicy.shouldLaunch(state(androidAutoConnected = true)))
    }

    @Test
    fun `an already running CarPlay session does not double launch`() {
        assertFalse(CarPlayAutoStartPolicy.shouldLaunch(state(carPlayRunning = true)))
    }

    @Test
    fun `two closed legs stay closed`() {
        assertFalse(
            CarPlayAutoStartPolicy.shouldLaunch(
                state(autoReconnectEnabled = false, androidAutoConnected = true)
            )
        )
    }
}
