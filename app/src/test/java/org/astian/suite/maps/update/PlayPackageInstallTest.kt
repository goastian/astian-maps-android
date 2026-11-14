package org.astian.suite.maps.update

import android.content.ContextWrapper
import android.content.Intent
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.astian.suite.maps.BuildConfig
import org.astian.suite.maps.voice.VoiceInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

class PlayPackageInstallTest {
    @Test fun `Play builds cannot fetch APKs or launch the package installer`() = runBlocking {
        assumeFalse(BuildConfig.ALLOW_APK_INSTALLS)
        var networkRequests = 0
        var activityLaunches = 0
        val http = OkHttpClient.Builder().addInterceptor {
            networkRequests++
            throw IOException("APK requests must not run in Play builds")
        }.build()
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = error("APK storage must not be accessed")
            override fun getPackageName(): String = error("The package installer must not be accessed")
            override fun startActivity(intent: Intent) {
                activityLaunches++
                error("APK installation must not open an activity")
            }
        }
        val updater = SelfUpdater(context, http)
        assertNull(updater.check(3))
        assertNull(updater.download(SelfUpdater.UpdateInfo("next", 4, "https://example.invalid/update.apk", 100, "")) {
            error("APK download progress must not be emitted")
        })
        updater.install(File("unused.apk"))

        val voices = VoiceInstaller(context, http)
        assertTrue(voices.engines.isEmpty())
        voices.installFromFDroid("example.voice.engine")
        assertEquals(0, networkRequests)
        assertEquals(0, activityLaunches)
    }
}
