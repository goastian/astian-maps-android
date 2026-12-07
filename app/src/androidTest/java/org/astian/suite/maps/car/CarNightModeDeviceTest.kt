package org.astian.suite.maps.car

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.location.Location
import android.media.ImageReader
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.IAppHost
import androidx.car.app.ICarApp
import androidx.car.app.ICarHost
import androidx.car.app.IOnDoneCallback
import androidx.car.app.ISurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.navigation.INavigationHost
import androidx.car.app.serialization.Bundleable
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.astian.suite.maps.core.data.tiles.MapStyle
import org.astian.suite.maps.offline.LocalBasemapTiles
import org.astian.suite.maps.ui.MapLook
import org.astian.suite.maps.ui.theme.AppTheme
import org.astian.suite.maps.ui.theme.ThemeMode
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestImpl
import org.maplibre.android.module.http.HttpRequestUtil
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@SuppressLint("RestrictedApi")
class CarNightModeDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun parkedMapFollowsDayNightDayOnTheSameSurface() {
        val attached = CompletableFuture<ICarApp>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                attached.complete(ICarApp.Stub.asInterface(service))
            }

            override fun onServiceDisconnected(name: ComponentName) {}
        }
        val intent = Intent(CarAppService.SERVICE_INTERFACE).setClass(context, AstianCarAppService::class.java)
        val previousLook = MapLook.style.value
        val previousTheme = AppTheme.mode.value
        val clientField = HttpRequestImpl::class.java.getDeclaredField("client").apply { isAccessible = true }
        var previousClient: Call.Factory? = null
        instrumentation.runOnMainSync {
            MapLook.style.value = MapStyle.ASTIAN
            AppTheme.mode.value = ThemeMode.LIGHT
            MapLibre.getInstance(context)
            LocalBasemapTiles.installIntoMapLibre()
            previousClient = clientField.get(null) as Call.Factory
            HttpRequestUtil.setOkHttpClient(emptyBasemapClient())
        }
        val reader = ImageReader.newInstance(480, 320, PixelFormat.RGBA_8888, 4)
        var bound = false
        try {
            val host = TestHost()
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            assertTrue(bound)
            val app = attached.get(20, TimeUnit.SECONDS)
            call { app.onHandshakeCompleted(Bundleable.create(HandshakeInfo(context.packageName, 4)), it) }
            call { app.onAppCreate(host, Intent(), configuration(dark = false), it) }
            call { app.onAppStart(it) }
            val callback = host.surfaceCallback.get(20, TimeUnit.SECONDS)
            val surface = Bundleable.create(SurfaceContainer(reader.surface, 480, 320, 160))
            call { callback.onSurfaceAvailable(surface, it) }
            try {
                assertFrame(reader, dark = false)
                call { app.onConfigurationChanged(configuration(dark = true), it) }
                assertFrame(reader, dark = true)
                call { app.onConfigurationChanged(configuration(dark = false), it) }
                assertFrame(reader, dark = false)
            } finally {
                call { callback.onSurfaceDestroyed(surface, it) }
            }
        } finally {
            if (bound) context.unbindService(connection)
            reader.close()
            instrumentation.runOnMainSync {
                HttpRequestUtil.setOkHttpClient(checkNotNull(previousClient))
                MapLook.style.value = previousLook
                AppTheme.mode.value = previousTheme
            }
        }
    }

    private fun configuration(dark: Boolean) = Configuration(context.resources.configuration).apply {
        uiMode = Configuration.UI_MODE_TYPE_CAR or
            (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        screenWidthDp = 480
        screenHeightDp = 320
        densityDpi = 160
    }

    private fun call(block: (IOnDoneCallback) -> Unit) {
        val done = CompletableFuture<Unit>()
        block(object : IOnDoneCallback.Stub() {
            override fun onSuccess(result: Bundleable?) { done.complete(Unit) }
            override fun onFailure(failure: Bundleable?) {
                done.completeExceptionally(AssertionError(failure?.get()?.toString()))
            }
        })
        done.get(20, TimeUnit.SECONDS)
    }

    private fun assertFrame(reader: ImageReader, dark: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        val backgrounds = mutableSetOf<Int>()
        while (SystemClock.elapsedRealtime() < deadline) {
            reader.acquireLatestImage()?.use { frame ->
                val plane = frame.planes[0]
                fun red(x: Int, y: Int) = plane.buffer.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xff
                val background = red(10, 10)
                backgrounds += background
                val expectedBackground = if (dark) background < 40 else background > 225
                // The attribution only appears once MapLibre has drawn a frame.
                val contrastingText = (302..314).any { y ->
                    (8..280).any { x -> if (dark) red(x, y) > 160 else red(x, y) < 90 }
                }
                if (expectedBackground && contrastingText) {
                    Log.i("CarNightModeTest", "Rendered map and contrasting text: dark=$dark, background red=$background")
                    return
                }
            }
            SystemClock.sleep(50)
        }
        throw AssertionError("No rendered map with the expected contrast (dark=$dark, background reds=$backgrounds)")
    }

    private fun emptyBasemapClient(): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val tileJson = request.url.encodedPath == "/planet"
        val body = """{"tilejson":"2.2.0","tiles":["https://tiles.openfreemap.org/test/{z}/{x}/{y}.pbf"]}"""
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (tileJson) 200 else 204).message("Test response")
            .body(if (tileJson) body.toResponseBody("application/json".toMediaType()) else "".toResponseBody())
            .build()
    }.build()

    private class TestHost : ICarHost.Stub() {
        val surfaceCallback = CompletableFuture<ISurfaceCallback>()
        private val appHost = object : IAppHost.Stub() {
            override fun invalidate() {}
            override fun showToast(text: CharSequence?, duration: Int) {}
            override fun setSurfaceCallback(callback: ISurfaceCallback?) {
                if (callback != null) surfaceCallback.complete(callback)
            }
            override fun sendLocation(location: Location?) {}
            override fun showAlert(alert: Bundleable?) {}
            override fun dismissAlert(alertId: Int) {}
            override fun openMicrophone(request: Bundleable?): Bundleable? = null
        }

        private val navHost = object : INavigationHost.Stub() {
            override fun navigationStarted() {}
            override fun navigationEnded() {}
            override fun updateTrip(trip: Bundleable?) {}
        }

        override fun startCarApp(intent: Intent?) {}
        override fun finish() {}
        override fun getHost(type: String?): IBinder? = when (type) {
            CarContext.APP_SERVICE -> appHost
            CarContext.NAVIGATION_SERVICE -> navHost
            else -> null
        }
    }
}
