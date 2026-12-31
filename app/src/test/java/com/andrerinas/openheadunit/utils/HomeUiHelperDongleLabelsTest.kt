package com.andrerinas.openheadunit.utils

import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.HomePrimaryPolicy
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.Connection
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.Status
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeUiHelperDongleLabelsTest {

    private fun decision(primary: Connection, status: Status) = HomePrimaryPolicy.Decision(
        primary = primary,
        status = status,
        barConnections = emptyList()
    )

    @Test
    fun `android auto ready uses explicit platform label`() {
        val d = decision(Connection.ANDROID_AUTO, Status.READY)
        assertEquals(R.string.projection_platform_android_auto, HomeUiHelper.kickerRes(d))
        assertEquals(R.string.home_subtitle_usb_or_wireless_ready, HomeUiHelper.subtitleRes(d))
        assertEquals(R.string.home_action_connect_android_auto, HomeUiHelper.actionRes(d))
    }

    @Test
    fun `carplay ready uses explicit platform label`() {
        val d = decision(Connection.CARPLAY, Status.READY)
        assertEquals(R.string.category_carplay, HomeUiHelper.kickerRes(d))
        assertEquals(R.string.home_subtitle_usb_or_wireless_ready, HomeUiHelper.subtitleRes(d))
        assertEquals(R.string.home_action_connect_carplay, HomeUiHelper.actionRes(d))
    }

    @Test
    fun `active session offers Return action`() {
        val d = decision(Connection.ANDROID_AUTO, Status.ACTIVE_SESSION)
        assertEquals(R.string.connected, HomeUiHelper.kickerRes(d))
        assertEquals(R.string.home_action_return, HomeUiHelper.actionRes(d))
    }
}
