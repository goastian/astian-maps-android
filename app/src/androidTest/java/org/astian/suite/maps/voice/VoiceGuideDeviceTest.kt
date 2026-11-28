package org.astian.suite.maps.voice

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.astian.suite.maps.core.config.CalibrationStore
import org.astian.suite.maps.core.i18n.NavStringsRegistry
import org.astian.suite.maps.core.voice.AstianPiper
import org.astian.suite.maps.core.voice.NeuralSynth
import org.astian.suite.maps.core.voice.SpeechLeadIn
import org.astian.suite.maps.core.voice.VoiceGuide
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class VoiceGuideDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val systemEngine get() = InstrumentationRegistry.getArguments().getString("systemEngine")
    private lateinit var guide: VoiceGuide
    private val spoken = CopyOnWriteArrayList<String>()
    private var realNeural: PiperSynth? = null
    private var originalLocale = Locale.ENGLISH

    private class FakeSynth : NeuralSynth {
        override val ready = true
        val calls = CopyOnWriteArrayList<String>()
        val completions = CopyOnWriteArrayList<() -> Unit>()
        override fun warmUp() {}
        override fun speak(text: String, interrupt: Boolean, onDone: () -> Unit) {
            calls.add(text)
            completions.add(onDone)
        }
        override fun stop() {}
        override fun release() {}
    }

    @Before fun setup() {
        originalLocale = NavStringsRegistry.current().locale
        NavStringsRegistry.setLocale(Locale.forLanguageTag("es"))
        main {
            guide = VoiceGuide(context)
            guide.onSpoken = { spoken.add(it); Log.i("H01", "submitted: $it") }
        }
        Log.i("H01", "output lead-in=${SpeechLeadIn.ms(context)} ms")
    }

    @After fun cleanup() {
        main { guide.shutdown() }
        realNeural?.release()
        NavStringsRegistry.setLocale(originalLocale)
    }

    @Test fun muteAt100msCancelsNeuralLead() = cancelFake { guide.muted = true }
    @Test fun stopAt100msCancelsNeuralLead() = cancelFake { guide.stop() }
    @Test fun shutdownAt100msCancelsNeuralLead() = cancelFake { guide.shutdown() }
    @Test fun engineSwitchAt100msCancelsNeuralLead() = cancelFake { guide.init() }
    @Test fun synthReplacementAt100msCancelsNeuralLead() = cancelFake { guide.neural = FakeSynth() }

    @Test fun lossAt100msCancelsNeuralLead() = cancelFake {
        focusListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    }

    @Test fun duckLossAt100msAlsoCancelsNeuralLead() = cancelFake {
        focusListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
    }

    @Test fun newRouteDropsOldDeferredOpenerAndQueue() {
        val synth = fake()
        main { guide.speakOpener("Ruta anterior por רחוב"); guide.speak("Instrucción anterior") }
        SystemClock.sleep(100)
        main { guide.stop(); guide.speakOpener("Ruta nueva") }
        SystemClock.sleep(3000)
        assertEquals(listOf("Ruta nueva"), synth.calls.toList())
    }

    @Test fun lateNeuralCompletionCannotReleaseNewSpeechFocus() {
        val synth = fake()
        main { guide.speak("Primera") }
        waitUntil { synth.calls.size == 1 }
        main { guide.stop(); guide.speak("Segunda") }
        waitUntil { synth.calls.size == 2 }
        synth.completions[0].invoke()
        SystemClock.sleep(1800)
        assertNotNull(field("focusRequest"))
        synth.completions[synth.completions.size - 1].invoke()
        waitUntil { field("focusRequest") == null }
    }

    @Test fun initializationKeepsOnlyLatestAndStopClearsIt() {
        main { repeat(1000) { guide.speak("Antigua $it") } }
        assertNotNull(field("pending"))
        main { guide.stop() }
        assertNull(field("pending"))
        val synth = fake()
        SystemClock.sleep(700)
        assertTrue(synth.calls.isEmpty())
    }

    @Test fun systemInitializationReplaysOnlyTheLatestPrompt() {
        main { guide.init(systemEngine); repeat(1000) { guide.speak("Instrucción $it") } }
        waitUntil(15000) { spoken.isNotEmpty() }
        assertEquals(listOf("Instrucción 999"), spoken.toList())
    }

    @Test fun explicitVoiceTestRespectsLaterMute() {
        val synth = fake()
        main { guide.muted = true; guide.test() }
        SystemClock.sleep(100)
        main { guide.muted = true }
        SystemClock.sleep(800)
        assertTrue(synth.calls.isEmpty())
    }

    @Test fun systemTtsMuteAt100msNeverSubmitsSpeech() = cancelSystem { guide.muted = true }
    @Test fun systemTtsStopAt100msNeverSubmitsSpeech() = cancelSystem { guide.stop() }
    @Test fun systemTtsFocusLossAt100msNeverSubmitsSpeech() = cancelSystem {
        focusListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    }

    @Test fun systemTtsActuallySpeaksAndReleasesFocus() {
        system()
        main { guide.speak("Prueba de navegación. Gira a la derecha.") }
        waitUntil { spoken.isNotEmpty() }
        waitUntil(20000) { field("focusRequest") == null }
        assertEquals(true, guide.working)
    }

    @Test fun systemTtsReportsRealUtteranceStartAndCompletion() {
        system()
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val engine = field("tts") as TextToSpeech
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { if (id?.startsWith("astian-lead-") == false) started.countDown() }
            override fun onDone(id: String?) { if (id?.startsWith("astian-lead-") == false) finished.countDown() }
            @Deprecated("deprecated") override fun onError(id: String?) {}
        })
        main { guide.speak("Prueba de voz del sistema por Bluetooth.") }
        assertTrue("TTS must start real speech", started.await(15, TimeUnit.SECONDS))
        assertTrue("TTS must finish real speech", finished.await(15, TimeUnit.SECONDS))
    }

    @Test fun realNeuralMuteAt100msNeverSubmitsSpeech() {
        piper()
        main { guide.speak("Esta instrucción debe cancelarse") }
        SystemClock.sleep(100)
        main { guide.muted = true }
        SystemClock.sleep(1500)
        assertTrue(spoken.isEmpty())
    }

    @Test fun realNeuralActuallySpeaksAndReleasesFocus() {
        piper()
        main { guide.speak("Prueba de navegación. Gira a la derecha.") }
        waitUntil { spoken.isNotEmpty() }
        waitUntil(30000) { neuralTrack()?.playbackHeadPosition?.let { it > 0 } == true }
        val route = neuralTrack()?.routedDevice?.type
        Log.i("H01", "Piper real audio: playbackHead=${neuralTrack()?.playbackHeadPosition}, routeType=$route")
        if (InstrumentationRegistry.getArguments().getString("requireBluetooth") == "true") {
            assertTrue("Piper must route through Bluetooth", route == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                route == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || route == AudioDeviceInfo.TYPE_BLE_HEADSET)
            assertEquals(SpeechLeadIn.BLUETOOTH_MS, SpeechLeadIn.ms(context))
        }
        waitUntil(30000) { field("focusRequest") == null }
        assertTrue(realNeural!!.ready)
    }

    @Test fun realNeuralStopAt100msNeverSubmitsSpeech() = cancelPiper { guide.stop() }
    @Test fun realNeuralFocusLossAt100msNeverSubmitsSpeech() = cancelPiper {
        focusListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    }

    private fun cancelPiper(cancel: () -> Unit) {
        piper()
        main { guide.speak("Esta instrucción debe cancelarse") }
        SystemClock.sleep(100)
        main(cancel)
        SystemClock.sleep(1500)
        assertTrue(spoken.isEmpty())
        assertNull(field("focusRequest"))
    }

    @Test fun androidFocusInterruptionCancelsDeferredSpeech() {
        val synth = fake()
        val am = context.getSystemService(AudioManager::class.java)
        val blocker = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build())
            .setOnAudioFocusChangeListener({}, Handler(Looper.getMainLooper())).build()
        try {
            main { guide.speak("Cancelar por llamada") }
            SystemClock.sleep(100)
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, am.requestAudioFocus(blocker))
            SystemClock.sleep(1000)
            assertTrue(synth.calls.isEmpty())
            assertNull(field("focusRequest"))
        } finally { am.abandonAudioFocusRequest(blocker) }
    }

    @Test fun audioModeChangeAt100msCancelsSpeechWithoutFocusLoss() {
        val synth = fake()
        val am = context.getSystemService(AudioManager::class.java)
        val originalMode = am.mode
        instrumentation.uiAutomation.adoptShellPermissionIdentity("android.permission.MODIFY_AUDIO_SETTINGS")
        try {
            main { guide.speak("Cancelar al cambiar el modo de llamada") }
            SystemClock.sleep(100)
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            waitUntil { am.mode == AudioManager.MODE_IN_COMMUNICATION }
            waitUntil { field("focusRequest") == null }
            SystemClock.sleep(700)
            assertTrue(synth.calls.isEmpty())
            assertTrue(spoken.isEmpty())
        } finally {
            am.mode = originalMode
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    @Test fun mediaFocusReturnsOnStopWithoutChangingTheMusicVolume() {
        fake()
        val am = context.getSystemService(AudioManager::class.java)
        val changes = CopyOnWriteArrayList<Int>()
        val media = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ changes.add(it) }, Handler(Looper.getMainLooper())).build()
        val volume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, am.requestAudioFocus(media))
            main { guide.speak("Música atenuada") }
            waitUntil { changes.contains(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) }
            main { guide.stop() }
            waitUntil { changes.lastOrNull() == AudioManager.AUDIOFOCUS_GAIN }
            assertEquals(volume, am.getStreamVolume(AudioManager.STREAM_MUSIC))
        } finally { am.abandonAudioFocusRequest(media) }
    }

    @Test fun incomingCallCancelsSpeechWithoutReplay() {
        assumeTrue("Run separately with manualCall=true",
            InstrumentationRegistry.getArguments().getString("manualCall") == "true")
        piper()
        val am = context.getSystemService(AudioManager::class.java)
        main {
            guide.speak(("Prueba de navegación por Bluetooth. Continúa por la vía principal. " +
                "La llamada debe detener esta voz. ").repeat(8))
        }
        waitUntil(30000) { neuralTrack()?.playbackHeadPosition?.let { it > 0 } == true }
        main { guide.speak("Esta frase pendiente no debe sonar después de la llamada.") }
        Log.i("H01", "READY_CALL: receive and end a real incoming call now")
        waitUntil(90000) { am.mode != AudioManager.MODE_NORMAL }
        Log.i("H01", "CALL_DETECTED: audio mode=${am.mode}")
        waitUntil { field("focusRequest") == null }
        waitUntil { neuralTrack()?.playState != AudioTrack.PLAYSTATE_PLAYING }
        waitUntil(90000) { am.mode == AudioManager.MODE_NORMAL }
        SystemClock.sleep(2500)
        assertEquals("The queued instruction must never resume after the call", 1, spoken.size)
        assertNull(field("focusRequest"))
        Log.i("H01", "CALL_ENDED: speech stopped, pending instruction discarded, no replay")
    }

    private fun cancelFake(cancel: () -> Unit) {
        val synth = fake()
        main { guide.speak("Esta instrucción debe cancelarse") }
        SystemClock.sleep(100)
        main(cancel)
        SystemClock.sleep(1000)
        assertTrue(synth.calls.isEmpty())
        assertTrue(spoken.isEmpty())
        assertNull(field("focusRequest"))
    }

    private fun cancelSystem(cancel: () -> Unit) {
        system()
        main { guide.speak("Esta instrucción debe cancelarse") }
        SystemClock.sleep(100)
        main(cancel)
        SystemClock.sleep(1500)
        assertTrue(spoken.isEmpty())
        assertNull(field("focusRequest"))
    }

    private fun fake(): FakeSynth = FakeSynth().also { synth ->
        main { guide.neural = synth; guide.init(AstianPiper.ENGINE_ID) }
    }

    private fun system() {
        main { guide.init(systemEngine) }
        waitUntil(15000) { guide.working != null }
        assertEquals("System TTS must initialize", true, guide.working)
    }

    private fun piper() {
        val installed = AstianPiper.isReady(context)
        if (InstrumentationRegistry.getArguments().getString("requireNeural") == "true") {
            assertTrue("Install a Piper Spanish model in the test app before running", installed)
        } else assumeTrue("A downloaded Piper model is required", installed)
        realNeural = PiperSynth(context, CalibrationStore(context, OkHttpClient()))
        main { guide.neural = realNeural; guide.init(AstianPiper.ENGINE_ID) }
        waitUntil(30000) { realNeural!!.ready }
    }

    private fun focusListener() = field("focusListener") as AudioManager.OnAudioFocusChangeListener
    private fun neuralTrack(): AudioTrack? = PiperSynth::class.java.getDeclaredField("track").run {
        isAccessible = true
        get(realNeural) as AudioTrack?
    }
    private fun field(name: String): Any? = VoiceGuide::class.java.getDeclaredField(name).run {
        isAccessible = true
        get(guide)
    }
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun waitUntil(timeout: Long = 5000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25)
        assertTrue("Condition timed out after $timeout ms", condition())
    }
}
