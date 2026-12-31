package com.andrerinas.openheadunit.main

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.connection.ConnectionStage
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.Connection
import com.andrerinas.openheadunit.utils.HomeUiHelper
import com.andrerinas.openheadunit.utils.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34])
class HomePlatformEntryLayoutTest {

    private fun layOut(
        activity: AppCompatActivity,
        decision: HomePrimaryPolicy.Decision,
        deviceName: String? = null,
    ): View {
        val dm = activity.resources.displayMetrics
        val settings = Settings(activity)
        val root = FrameLayout(activity)
        activity.layoutInflater.inflate(R.layout.fragment_home, root, true)
        val palette = HomeUiHelper.palette(activity, HomeThemePolicy.Mode.DAY)
        HomeUiHelper.applyTheme(activity, root, palette)
        HomeUiHelper.applyBar(activity, root, settings, decision.barConnections, palette, decision.tiles)
        HomeUiHelper.applyPrimaryCard(
            context = activity,
            rootView = root,
            settings = settings,
            decision = decision,
            phoneName = null,
            secondsLeft = 0,
            palette = palette,
            deviceName = deviceName,
        )
        for (pass in 0 until 6) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
            if (!HomeUiHelper.fitCardWidth(activity, root)) break
        }
        return root
    }

    private fun ellipsized(v: TextView) =
        v.layout != null && (0 until v.layout.lineCount).any { v.layout.getEllipsisCount(it) > 0 }

    private fun verifyAllStates() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        val activity = controller.create().get()
        try {
            // 1. Dual-platform idle
            val idleDecision = HomePrimaryPolicy.decide(
                HomePrimaryPolicy.Input(
                    chosen = setOf(Connection.ANDROID_AUTO, Connection.CARPLAY, Connection.SELF),
                    lastConnection = null,
                    usbPhoneDetected = false,
                    sessionActive = false,
                    reconnectTarget = null,
                    wifiScanning = false,
                )
            )
            val idleRoot = layOut(activity, idleDecision)
            assertEquals(View.VISIBLE, idleRoot.findViewById<View>(R.id.android_auto_button).visibility)
            assertEquals(View.VISIBLE, idleRoot.findViewById<View>(R.id.carplay_button).visibility)
            assertEquals(View.VISIBLE, idleRoot.findViewById<View>(R.id.self_mode_button).visibility)
            val primaryBtn = idleRoot.findViewById<TextView>(R.id.home_primary_action)
            val secondaryBtn = idleRoot.findViewById<TextView>(R.id.home_primary_secondary_action)
            assertEquals(View.VISIBLE, primaryBtn.visibility)
            assertEquals(View.VISIBLE, secondaryBtn.visibility)
            assertEquals("Connect Android Auto", primaryBtn.contentDescription)
            assertEquals("Connect Apple CarPlay", secondaryBtn.contentDescription)
            assertTrue("primary button should not ellipsize", !ellipsized(primaryBtn))
            assertTrue("secondary button should not ellipsize", !ellipsized(secondaryBtn))

            // 2. Connecting to OnePlus 12R — Android Auto
            val aaConnecting = HomePrimaryPolicy.decide(
                HomePrimaryPolicy.Input(
                    chosen = setOf(Connection.ANDROID_AUTO, Connection.CARPLAY, Connection.SELF),
                    lastConnection = null,
                    usbPhoneDetected = false,
                    sessionActive = false,
                    reconnectTarget = null,
                    wifiScanning = false,
                    stage = ConnectionStage.WAKING_PHONE,
                )
            )
            val aaConnRoot = layOut(activity, aaConnecting, deviceName = "OnePlus 12R")
            assertEquals(
                "Connecting to OnePlus 12R — Android Auto",
                aaConnRoot.findViewById<TextView>(R.id.home_primary_title).text.toString(),
            )
            assertEquals(View.GONE, aaConnRoot.findViewById<View>(R.id.home_primary_action).visibility)
            assertEquals(View.GONE, aaConnRoot.findViewById<View>(R.id.home_primary_secondary_action).visibility)
            assertEquals(View.VISIBLE, aaConnRoot.findViewById<View>(R.id.home_primary_cancel).visibility)

            // 3. Active CarPlay session — iPhone — Apple CarPlay with Return & Disconnect
            val cpActive = HomePrimaryPolicy.decide(
                HomePrimaryPolicy.Input(
                    chosen = setOf(Connection.ANDROID_AUTO, Connection.CARPLAY, Connection.SELF),
                    lastConnection = null,
                    usbPhoneDetected = false,
                    sessionActive = true,
                    reconnectTarget = null,
                    wifiScanning = false,
                    sessionConnection = Connection.CARPLAY,
                )
            )
            val cpActiveRoot = layOut(activity, cpActive, deviceName = "iPhone")
            assertEquals(
                "iPhone — Apple CarPlay",
                cpActiveRoot.findViewById<TextView>(R.id.home_primary_title).text.toString(),
            )
            val returnBtn = cpActiveRoot.findViewById<TextView>(R.id.home_primary_action)
            val disconnectBtn = cpActiveRoot.findViewById<TextView>(R.id.home_primary_secondary_action)
            assertEquals(View.VISIBLE, returnBtn.visibility)
            assertEquals(View.VISIBLE, disconnectBtn.visibility)
            assertEquals("Return", returnBtn.contentDescription)
            assertEquals("Disconnect", disconnectBtn.contentDescription)
            assertTrue("Return button should not ellipsize", !ellipsized(returnBtn))
            assertTrue("Disconnect button should not ellipsize", !ellipsized(disconnectBtn))
        } finally {
            controller.destroy()
        }
    }

    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") fun `tablet landscape 1024x600`() = verifyAllStates()
    @Test @Config(qualifiers = "w600dp-h1024dp-port-mdpi") fun `tablet portrait 600x1024`() = verifyAllStates()
    @Test @Config(qualifiers = "w411dp-h891dp-port-xxhdpi") fun `phone portrait 411x891`() = verifyAllStates()
}
