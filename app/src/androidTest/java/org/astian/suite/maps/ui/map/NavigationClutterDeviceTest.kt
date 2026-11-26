package org.astian.suite.maps.ui.map

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.astian.suite.maps.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationClutterDeviceTest {
    @Test fun secondaryActionsStayBehindTheMenu() = checkNavigation("portrait")
    @Test fun largeTextKeepsControlsAccessible() = checkNavigation("large-text", fontScale = 1.5f)
    @Test fun landscapeKeepsControlsAccessible() = checkNavigation("landscape", landscape = true)

    private fun checkNavigation(name: String, fontScale: Float = 1f, landscape: Boolean = false) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        device.executeShellCommand("pm grant ${context.packageName} android.permission.ACCESS_FINE_LOCATION")
        device.executeShellCommand("pm grant ${context.packageName} android.permission.ACCESS_COARSE_LOCATION")
        val intent = Intent(context, NavigationUiTestActivity::class.java)
            .putExtra("font_scale", fontScale).putExtra("landscape", landscape)
        ActivityScenario.launch<NavigationUiTestActivity>(intent).use {
            val more = context.getString(R.string.place_more_options)
            assertTrue(device.wait(Until.hasObject(By.desc(more)), 20_000))
            assertFalse(device.hasObject(By.text(context.getString(R.string.nav_routes_optimal))))
            assertFalse(device.hasObject(By.textContains("nearby alerts")))
            assertFalse(device.hasObject(By.text("Exit onto")))
            val alertBounds = device.findObject(By.text(context.getString(R.string.road_alerts_title))).visibleBounds
            if (landscape) assertTrue("Alert status stays in the left column", alertBounds.right < device.displayWidth * 0.6)
            else assertTrue("The map keeps a clear central area",
                device.findObject(By.desc(more)).visibleBounds.top - alertBounds.bottom > device.displayHeight * 0.25)
            device.executeShellCommand("screencap -p /sdcard/Download/astian-navigation-$name.png")
            device.findObject(By.desc(more)).click()
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.nav_routes_button))), 5_000))
            assertTrue(device.hasObject(By.text(context.getString(R.string.place_search_along_route))))
            assertTrue(device.hasObject(By.text(context.getString(R.string.community_report))))
            device.pressBack()
            device.findObject(By.text(context.getString(R.string.road_alerts_title))).click()
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.road_alerts_disabled))), 5_000))
        }
    }
}
