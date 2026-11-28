package org.astian.suite.maps.core.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** A selectable TTS engine, e.g. Google TTS, RHVoice, eSpeak NG. */
data class VoiceEngine(val packageName: String, val label: String)

/**
 * Spoken guidance via AOSP [TextToSpeech] — no Play Services dependency, works
 * on every ROM. Stock AOSP ships Pico (robotic); GrapheneOS users typically add
 * RHVoice/eSpeak NG from F-Droid, so we enumerate installed engines and let the
 * user pick one ([availableEngines] + [enginePackage]) rather than hard-coding
 * Google's. Navigation prompts duck other audio via transient audio focus.
 */
@Singleton
class VoiceGuide @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private var tts: TextToSpeech? = null

    /** Speech-rate multiplier (1.0 = normal, >1 = faster), settable live from Settings. Applied to the
     *  Android TextToSpeech engine; the neural voice reads its own `voice_speed` pref per utterance. */
    @Volatile private var speechRate = 0.97f
    // Guidance volume (issue #245). The system-TTS path can only ATTENUATE (Android's
    // KEY_PARAM_VOLUME caps at 1.0); the boost tiers act on the neural voice's own PCM.
    @Volatile private var volume = 1.0f
    fun setVolume(v: Float) {
        volume = v.coerceIn(0.2f, 3.0f)
    }
    fun setRate(rate: Float) {
        speechRate = rate.coerceIn(0.5f, 2.0f)
        tts?.setSpeechRate(speechRate)
    }
    private var ready = false
    private var currentEngine: String? = null
    private var pending: VoiceDispatch.Prompt? = null
    private var systemGeneration = 0L

    // System-TTS FALLBACK for language mismatch: the neural (Piper) voice is a single-language
    // model, so when the nav text is generated in a language it can't speak (the user switched the
    // app/system language to one whose voice isn't downloaded) we route to Android TextToSpeech in
    // that language instead of mangling it through the wrong voice. `tts` holds EITHER the user's
    // chosen system engine (useNeural=false) OR this lazily-created default fallback (useNeural=true).
    private var systemReady = false
    // Set when the system-TTS engine's onInit FAILED — so speakViaSystem stops queueing into `pending`
    // forever (unbounded growth + a stale backlog that a later successful init would replay). Reset on a
    // successful init.
    private var systemInitFailed = false
    private var lastSystemLang: String? = null // avoid re-running setLanguage/selectBestVoice each utterance

    /** Invoked with a language code when guidance CAN'T speak that language (no matching neural voice
     *  AND the system TTS has no voice for it) — the UI surfaces a "download a &lt;language&gt; voice"
     *  hint so nav isn't silently mute. Set by `:app`. */
    var langUnavailable: ((String) -> Unit)? = null

    /** The Google-style rerouting EARCON: a soft two-note descending chime played when a wrong turn
     *  triggers a reroute (user 2026-07-16 - "google does this"). Synthesized in-process (no asset,
     *  no engine): two short sines with fade envelopes on the navigation-guidance stream, so it
     *  mixes/ducks exactly like spoken prompts. Muted guidance stays fully silent - the chime is
     *  part of the voice channel, not a notification. Fire-and-forget; any failure is swallowed
     *  (a missing chime must never break rerouting).
     */
    fun reroutingChime() = chime(listOf(659.25 to 140, 440.0 to 190)) // falling: something went wrong

    /** Two rising notes before "a faster route is available" (user 2026-09-23): the opposite shape
     *  of the reroute chime, so an offer never sounds like an error. Muted with the voice. */
    fun fasterRouteChime() = chime(listOf(587.33 to 120, 880.0 to 200))

    /** A list's own sound as a drive passes one of its places (PassAlerts). Muted with the voice. */
    fun placeTone(notes: List<Pair<Double, Int>>) = chime(notes)

    /** The sound a speeding, speed camera or Flock alert makes in "Alerts only": two short high
     *  notes, played although the voice is muted. Off entirely gets nothing, as before; with the
     *  voice on, the alerts speak (issue 735). */
    fun alertChime() {
        if (!alertsOnly) return
        runCatching { android.util.Log.i("AstianDirections", "alert chime (alerts only)") }
        chime(listOf(1046.5 to 110, 1046.5 to 110), ignoreMute = true)
    }

    /** Plays [notes] (hertz to milliseconds, 30 ms apart) on the navigation-guidance stream. */
    private val chimeTracks = mutableSetOf<android.media.AudioTrack>()

    private fun chime(notes: List<Pair<Double, Int>>, ignoreMute: Boolean = false) = synchronized(playback) {
        if (muted && !ignoreMute) return@synchronized
        val generation = playback.generation
        Thread {
            runCatching {
                val sr = 22050
                fun tone(hz: Double, ms: Int): ShortArray {
                    val n = sr * ms / 1000
                    return ShortArray(n) { i ->
                        // ~12 ms fade in/out so the notes don't click.
                        val fade = minOf(1.0, i / (sr * 0.012), (n - 1 - i) / (sr * 0.012))
                        (kotlin.math.sin(2.0 * Math.PI * hz * i / sr) * 9500 * fade).toInt().toShort()
                    }
                }
                val gap = ShortArray(sr * 30 / 1000)
                val pcm = notes.map { (hz, ms) -> tone(hz, ms) }.reduce { a, b -> a + gap + b }
                val track = android.media.AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        android.media.AudioFormat.Builder()
                            .setSampleRate(sr)
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(pcm.size * 2)
                    .build()
                try {
                    track.write(pcm, 0, pcm.size)
                    synchronized(playback) {
                        if (generation != playback.generation || (muted && !ignoreMute)) return@runCatching
                        chimeTracks.add(track)
                        track.play()
                    }
                    Thread.sleep(500)
                } finally {
                    synchronized(playback) { chimeTracks.remove(track); track.release() }
                }
            }
        }.start()
    }

    /** Astian Maps' in-process neural voice (Piper/sherpa-onnx), wired from `:app` where the native
     *  runtime lives. When the user selects [AstianPiper.ENGINE_ID], guidance goes here instead of
     *  Android TextToSpeech. Null until wired / on a build without it. */
    var neural: NeuralSynth? = null
        set(value) = synchronized(playback) {
            if (field !== value) {
                stop()
                field = value
                if (useNeural) working = value != null
            }
        }
    private var useNeural = false

    /** The language the nav text is currently GENERATED in (`NavStringsRegistry`) — the language the
     *  chosen voice must actually be able to speak. */
    private fun targetLang(): String =
        org.astian.suite.maps.core.i18n.NavStringsRegistry.current().locale.language.ifBlank { "en" }

    /** TTS health for the UI: null = initializing, true = a usable voice is ready,
     *  false = init failed or the chosen language has no installed voice data. Lets
     *  Settings tell the user *why* it's silent instead of failing quietly. */
    @Volatile
    var working: Boolean? = null
        private set

    /** When true, all spoken guidance is suppressed (the in-nav mute button). Muting cuts the
     *  line being spoken and drops the queue. */
    @Volatile
    var muted = false
        set(value) {
            synchronized(playback) {
                field = value
                if (value) stop()
            }
        }

    /** Muted for turns, with the speeding and camera alerts as a chime: "Alerts only" (issue 735).
     *  Only read with [muted] true. */
    @Volatile var alertsOnly = false

    private val audioManager: AudioManager? = context.getSystemService()
    private var focusRequest: AudioFocusRequest? = null
    private var focusGeneration = 0L
    private var stopWatchingMode: (() -> Unit)? = null
    private var modeGeneration = 0L
    private var openerWaiting = false
    private val focusHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val playback = VoiceDispatch(
        now = SystemClock::elapsedRealtime,
        post = { task, delay -> focusHandler.postDelayed(task, delay) },
        remove = { focusHandler.removeCallbacks(it) },
        requestFocus = ::requestFocus,
        abandonFocus = ::abandonFocus,
    )
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
        ) stop()
    }

    /** Initialize, or **re-initialize** if [enginePackage] differs from the engine
     *  currently loaded — so picking a different engine in Settings actually takes
     *  effect (the old idempotent guard ignored later picks). */
    fun init(enginePackage: String? = null) = synchronized(playback) {
        if (enginePackage == currentEngine && (useNeural || tts != null)) return@synchronized
        stop()
        // One of Astian Maps' own in-process neural voices (astian.piper) — no Android TextToSpeech
        // involved. The right synth is wired into [neural] by MapViewModel first. Do NOT shut the
        // system `tts` down here — it stays as the fallback for languages the neural voice can't
        // speak (see speakViaSystem); an unused instance is cheap.
        if (enginePackage != null && enginePackage.startsWith("astian.")) {
            currentEngine = enginePackage
            useNeural = true
            ready = true // the neural synth loads internally
            working = neural != null
            neural?.warmUp()
            drainPendingLatest()
            return@synchronized
        }
        useNeural = false
        disposeSystemTts()
        currentEngine = enginePackage
        working = null
        ready = false
        systemReady = false
        lastSystemLang = null
        createSystemTts(enginePackage)
    }

    private fun createSystemTts(enginePackage: String? = null) {
        val version = ++systemGeneration
        val listener = TextToSpeech.OnInitListener { status ->
            synchronized(playback) {
                if (version == systemGeneration) onSystemInit(status)
            }
        }
        systemInitFailed = false
        tts = if (enginePackage == null) TextToSpeech(context, listener)
            else TextToSpeech(context, listener, enginePackage)
        attachTtsListener(version)
    }

    private fun attachTtsListener(version: Long) {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { finish(utteranceId) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { finish(utteranceId) }
            @Deprecated("deprecated") override fun onError(utteranceId: String?) {
                finish(utteranceId, failed = true)
            }
            private fun finish(id: String?, failed: Boolean = false) = synchronized(playback) {
                if (version != systemGeneration || isLead(id) || !playback.isActive(id)) return@synchronized
                if (failed) working = false
                playback.complete(id)
            }
        })
    }

    /** Speak a sample so the user can confirm the engine actually makes sound (the
     *  only true test on their hardware — we can't hear it for them). */
    fun test() = speak(org.astian.suite.maps.core.i18n.NavStringsRegistry.current().voiceTest(), interrupt = true, ignoreMute = true)

    private fun onSystemInit(status: Int) {
        val t = tts
        if (status != TextToSpeech.SUCCESS || t == null) {
            systemReady = false
            systemInitFailed = true
            if (!useNeural) working = false // the PRIMARY engine failed to start
            pending = null
            if (useNeural) langUnavailable?.invoke(targetLang()) // fallback engine dead → "download a <lang> voice"
            return
        }
        // A measured pace + neutral pitch reads more like a real nav voice than the engine default.
        // The LANGUAGE is set per-utterance now (speakViaSystem), keyed on the nav-text language —
        // so a mid-drive app/system-language change is honored and the engine never reads a
        // language it has no voice for.
        t.setSpeechRate(speechRate)
        t.setPitch(1.0f)
        systemReady = true
        systemInitFailed = false
        lastSystemLang = null // force setLanguage on the first utterance
        if (!useNeural) { ready = true; working = true } // this system engine is the PRIMARY voice
        drainPendingLatest()
    }

    /** Speak only the MOST RECENT queued line when a voice (re-)attaches, never the whole backlog.
     *  Prompts pile into [pending] while nothing can speak them (a drive with no voice installed,
     *  then the user installs one mid-way or afterward); replaying the entire pile dumps a burst of
     *  stale, out-of-order instructions all at once (user 2026-07-20: "it automatically started
     *  speaking... random letters"). Only the latest is still relevant, and the live nav loop
     *  re-announces the current maneuver anyway. */
    private fun drainPendingLatest() {
        val last = pending
        pending = null
        if (last != null && playback.valid(last) && (!muted || last.ignoreMute)) speakNow(last)
    }

    /** Pick the highest-quality voice for [lang] that works offline — engines
     *  often default to a low-quality or download-required voice; this lifts
     *  guidance to the best installed one so it sounds natural in the car. */
    private fun selectBestVoice(t: TextToSpeech, lang: Locale) {
        runCatching {
            val best = t.voices.orEmpty()
                .filter {
                    it.locale.language == lang.language &&
                        !it.isNetworkConnectionRequired &&
                        it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
                }
                .maxByOrNull { it.quality }
            if (best != null) t.voice = best
        }
    }

    /** Every TTS engine the user can pick: Astian Maps' neural voice first (when its model is downloaded),
     *  then every system TTS engine installed on the phone. Enumerated via [android.content.pm.PackageManager]
     *  (the TTS_SERVICE intent) so the list is complete even when no Android [TextToSpeech] instance
     *  is active — e.g. while the neural voice is the current engine and `tts` is null. */
    // Cache the SLOW part — enumerating system TTS engines is a PackageManager binder IPC plus a
    // per-engine loadLabel (resource load), which took >5 s on a slow flip phone and ANR'd the UI
    // when called in composition. System engines don't install/uninstall mid-session, so cache the
    // list for the process; the Astian Maps neural entry is recomputed each call so it appears the instant
    // its model finishes downloading. Callers should still make the FIRST call off the main thread.
    @Volatile private var installedEnginesCache: List<VoiceEngine>? = null

    fun availableEngines(): List<VoiceEngine> {
        val installed = installedEnginesCache ?: run {
            val pm = context.packageManager
            val list = runCatching {
                pm.queryIntentServices(Intent("android.intent.action.TTS_SERVICE"), 0)
                    .mapNotNull { it.serviceInfo }
                    .map { VoiceEngine(it.packageName, it.loadLabel(pm).toString()) }
                    .distinctBy { it.packageName }
            }.getOrElse { tts?.engines.orEmpty().map { VoiceEngine(it.name, it.label) } }
            installedEnginesCache = list
            list
        }
        val astian = if (AstianPiper.isReady(context)) listOf(VoiceEngine(AstianPiper.ENGINE_ID, AstianPiper.LABEL)) else emptyList()
        return astian + installed
    }

    /** Speak [text]; [interrupt] flushes the queue (use for the imminent turn). [ignoreMute] is for
     *  EXPLICIT speak-this-now actions (the Test button, the voice playground): a user who taps
     *  "speak" wants sound even while spoken directions are toggled off - the persisted mute
     *  silently eating those taps read as "sometimes it plays, sometimes not" (user 2026-07-10). */
    /** Fired with every line guidance ACTUALLY speaks (post-mute gate) - the trip recorder taps
     *  this so a shared drive shows what was said, verbatim, at what time. Set by `:app`. */
    var onSpoken: ((String) -> Unit)? = null

    /** Fired beside [onSpoken] on every line guidance actually speaks. The nav service taps this
     *  to pop a visible heads-up of the turn while the app is backgrounded - a separate slot so
     *  it can't clobber the trip recorder's hook (each is set by a different `:app` owner). */
    var onPromptAlert: (() -> Unit)? = null

    /** Real romanized road names (local name -> Latin, from the basemap's name:latin), set by `:app`
     *  as nav tiles load. Used to speak "Rehov Herzl" instead of the ICU skeleton "rhwb hrzl" for a
     *  foreign street; empty by default so nothing changes without it (issue #184). */
    @Volatile var roadNameLatin: Map<String, String> = emptyMap()

    // Bumped by stop()/a new opener so a deferred nav-start opener (see speakOpener) that is still
    // waiting for its road name to romanize gets canceled instead of speaking into a dead session.
    @Volatile private var openerToken = 0
    private val OPENER_MAX_WAIT_MS = 2500L // cap the nav-start opener's wait for its romanized road name

    fun speak(text: String, interrupt: Boolean = false, ignoreMute: Boolean = false) = synchronized(playback) {
        if (muted && !ignoreMute) return@synchronized
        if (audioManager?.mode?.let { it != AudioManager.MODE_NORMAL } == true) {
            stop()
            return@synchronized
        }
        if (interrupt) cancelSpeech(keepFocus = true)
        val prompt = playback.prompt(text, interrupt, ignoreMute)
        audioManager?.let(::watchAudioMode)
        if (!playback.valid(prompt)) return@synchronized
        if (!ready) pending = prompt else speakNow(prompt)
    }

    private fun notifySpoken(text: String) {
        runCatching { if (android.util.Log.isLoggable("AstianSpeak", android.util.Log.DEBUG)) android.util.Log.d("AstianSpeak", text) }
        runCatching { onSpoken?.invoke(text) }
        runCatching { onPromptAlert?.invoke() }
    }

    /** Get [text] ready to speak ahead of time (the drive's opener, prepared while the route preview
     *  is up), so the line needs no synthesis when it is spoken. Only the neural voice can keep
     *  audio; the same voice choice and text changes as [speakNow], so the prepared line matches. */
    fun prepare(text: String, onDone: () -> Unit = {}) {
        val t = targetLang()
        val n = neural
        // Before the first drive nothing is initialized yet (init runs at Start) and [neural] is
        // the chosen voice; once a system engine is the active one, there is nothing to prepare.
        if (muted || n == null || (currentEngine != null && !useNeural) ||
            !(n.voiceLanguage.let { it == null || it == t } || n.voiceFor(t))
        ) { onDone(); return }
        n.prepare(forSpeech(SpokenScript.forVoice(text, n.voiceLanguage ?: t, roadNameLatin)), onDone)
    }

    /** Speak the nav-START opener ("Starting navigation. Head ... on <road>"), but hold it briefly if
     *  its road name is still in a foreign script we have no real romanization for yet (issue #184). A
     *  drive begins before the nav-zoom tiles load, so speaking immediately reads the ICU skeleton
     *  ("rhwb hrzl"); waiting a beat lets [roadNameLatin] fill so the opener says the real name ("Rehov Herzl").
     *  Retries every 200 ms up to [OPENER_MAX_WAIT_MS], then speaks whatever we have (never silent).
     *  An all-Latin opener, or one whose road is already covered, speaks instantly. */
    fun speakOpener(text: String) = synchronized(playback) {
        stop()
        val generation = playback.generation
        val token = ++openerToken
        val deadline = SystemClock.elapsedRealtime() + OPENER_MAX_WAIT_MS
        openerWaiting = true
        audioManager?.let(::watchAudioMode)
        fun attempt(): Unit = synchronized(playback) {
            if (token != openerToken || generation != playback.generation) return@synchronized // a newer start / a stop superseded this opener
            val covered = roadNameLatin.keys.any { it.isNotEmpty() && text.contains(it) }
            val ready = covered || !hasForeignRun(text) || SystemClock.elapsedRealtime() >= deadline
            // Urgent: nothing is playing at a start, and it must not wait for the voice to load at
            // background priority or behind prepare-ahead work (9 s on a cold start, 4a 2026-10-03).
            if (ready) {
                openerWaiting = false
                speak(text, interrupt = true)
            } else focusHandler.postDelayed(::attempt, 200)
        }
        attempt()
    }

    /** True if [text] has a letter in a script other than Latin (so an English opener never waits). */
    private fun hasForeignRun(text: String): Boolean = text.any {
        Character.isLetter(it) && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN
    }

    private fun speakNow(prompt: VoiceDispatch.Prompt) {
        if (!playback.valid(prompt) || (muted && !prompt.ignoreMute)) return
        val t = targetLang()
        val n = neural
        if (useNeural && n != null && (n.voiceLanguage.let { it == null || it == t } || n.voiceFor(t))) {
            val spoken = forSpeech(SpokenScript.forVoice(prompt.text, n.voiceLanguage ?: t, roadNameLatin))
            playback.submit(prompt) {
                n.speak(spoken, it.interrupt) { playback.complete(it.id) }
                notifySpoken(it.text)
            }
            return
        }
        speakViaSystem(prompt, t)
    }

    /** Speak through Android TextToSpeech in language [t] — the user's chosen system engine, or a
     *  lazily-created default engine when the neural voice can't cover [t]. If the system TTS has no
     *  voice for [t] either, stay SILENT (never read [t]'s text with a non-[t] voice) and surface the
     *  download hint. */
    private fun speakViaSystem(prompt: VoiceDispatch.Prompt, t: String) {
        val engine = tts ?: run { ensureSystemTts(); null }
        if (engine == null || !systemReady) {
            if (systemInitFailed) langUnavailable?.invoke(t) // init already failed — don't queue into a void forever
            else pending = prompt
            return
        }
        if (t != lastSystemLang) {
            val avail = runCatching { engine.setLanguage(Locale(t)) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (avail < TextToSpeech.LANG_AVAILABLE) {
                working = false
                langUnavailable?.invoke(t) // "download a <language> voice" — don't mangle it through the wrong one
                return
            }
            selectBestVoice(engine, Locale(t))
            engine.setSpeechRate(speechRate)
            engine.setPitch(1.0f)
            lastSystemLang = t
            working = true
        }
        playback.submit(prompt) { speakViaSystemNow(engine, it, t) }
    }

    private fun speakViaSystemNow(engine: TextToSpeech, prompt: VoiceDispatch.Prompt, t: String) {
        val mode = if (prompt.interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        // Same foreign-name romanizing as the neural path (issue #184): the system voice for [t]
        // is Latin-script for the Latin languages, so a foreign road name would otherwise be lost.
        val params = android.os.Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceAtMost(1.0f))
        }
        // A lead-in of silence before the words (issue #802): an output waking from standby, a
        // Bluetooth head unit above all, dropped the first syllables. Longer on Bluetooth
        // ([SpeechLeadIn]); the neural voice does the same in its player.
        val lead = engine.playSilentUtterance(SpeechLeadIn.ms(context), mode, "$LEAD_ID${prompt.id}")
        val result = if (lead == TextToSpeech.ERROR) TextToSpeech.ERROR else engine.speak(
            forSpeech(SpokenScript.forVoice(prompt.text, t, roadNameLatin)), TextToSpeech.QUEUE_ADD, params, prompt.id,
        )
        if (result == TextToSpeech.ERROR) {
            // The utterance was never enqueued, so NONE of the onDone/onStop/onError callbacks that
            // release focus will ever fire for it — roll back the acquire here or music stays ducked
            // forever (audit 2026-07-06). Also surface the dead engine like the onError path does.
            playback.complete(prompt.id)
            working = false
        } else notifySpoken(prompt.text)
    }

    /** Lazily create the DEFAULT system TTS engine as the neural-mismatch fallback, without touching
     *  the neural selection (`useNeural`/`currentEngine` stay put). Its `onInit` sets [systemReady]. */
    private fun ensureSystemTts() {
        if (tts != null) return
        systemReady = false
        lastSystemLang = null
        createSystemTts()
    }

    /** Expand road abbreviations so the engine SAYS them instead of spelling them: "St" →
     *  "Street", "Pkwy" → "Parkway", "N" → "North", "I-80" → "Interstate 80". Google's markup
     *  (and so the on-screen banner) keeps the compact forms; this is for the spoken text only.
     *  Whole-word, so it never mangles a name that merely contains the letters. */
    private fun forSpeech(text: String): String =
        org.astian.suite.maps.core.i18n.NavStringsRegistry.current().expandForSpeech(text)

    fun stop() = synchronized(playback) { cancelSpeech() }

    private fun cancelSpeech(keepFocus: Boolean = false) {
        openerToken++
        openerWaiting = false
        pending = null
        unwatchAudioMode()
        playback.cancel(keepFocus)
        tts?.stop()
        neural?.stop()
        chimeTracks.forEach { runCatching { it.stop() } }
    }

    fun shutdown() = synchronized(playback) {
        stop()
        disposeSystemTts()
        ready = false
        useNeural = false
        currentEngine = null
    }

    private fun disposeSystemTts() {
        systemGeneration++
        tts?.shutdown()
        tts = null
        systemReady = false
        lastSystemLang = null
    }

    private fun requestFocus(): Boolean {
        val am = audioManager ?: return false
        if (am.mode != AudioManager.MODE_NORMAL) return false
        // ONE request object reused for the burst — building a fresh request
        // per utterance is what leaked the previous one. GAIN_TRANSIENT_MAY_DUCK, NOT plain GAIN_TRANSIENT:
        // MAY_DUCK is OS-managed — the system ducks the driver's music AND auto-restores it when we abandon,
        // bulletproof. Plain TRANSIENT PAUSES the media, and many players don't reliably auto-resume when
        // focus is handed back ("Astian Maps paused the music and didn't restart it"). The real cause of the
        // earlier "not ducking enough" was the FLAPPING (focus dropped between every prompt → music popped
        // back to full mid-turn), which the release-hold above fixes — so the duck is now continuous, which
        // is what actually reads as "ducked", without the pause-and-never-resume risk. (Duck DEPTH is set by
        // the OS/player and isn't tunable via the focus API; pause is the only thing deeper, and its resume
        // is unreliable — so continuous MAY_DUCK is the safe answer.)
        val req = focusRequest ?: run {
            val generation = ++focusGeneration
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener({ change ->
                    synchronized(playback) {
                        if (generation == focusGeneration) focusListener.onAudioFocusChange(change)
                    }
                }, focusHandler)
                .build()
                .also { focusRequest = it }
        }
        val granted = am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return granted && am.mode == AudioManager.MODE_NORMAL
    }

    private fun watchAudioMode(am: AudioManager) {
        if (stopWatchingMode != null) return
        val generation = ++modeGeneration
        // Some VoIP apps change audio mode without delivering a focus-loss callback.
        fun checkMode(mode: Int = am.mode) = synchronized(playback) {
            if (generation == modeGeneration && mode != AudioManager.MODE_NORMAL) stop()
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val listener = AudioManager.OnModeChangedListener { checkMode(it) }
            am.addOnModeChangedListener(context.mainExecutor, listener)
            stopWatchingMode = { am.removeOnModeChangedListener(listener) }
        } else {
            val check = object : Runnable {
                override fun run() {
                    synchronized(playback) {
                        if (generation != modeGeneration) return
                        if (pending?.let { !playback.valid(it) } == true) pending = null
                        if (focusRequest == null && pending == null && !openerWaiting) {
                            unwatchAudioMode()
                            return
                        }
                        checkMode()
                        if (generation == modeGeneration) focusHandler.postDelayed(this, 100)
                    }
                }
            }
            focusHandler.postDelayed(check, 100)
            stopWatchingMode = { focusHandler.removeCallbacks(check) }
        }
        checkMode()
    }

    private fun unwatchAudioMode() {
        modeGeneration++
        stopWatchingMode?.invoke()
        stopWatchingMode = null
    }

    private fun abandonFocus() {
        focusGeneration++
        if (pending == null && !openerWaiting) unwatchAudioMode()
        val am = audioManager ?: return
        focusRequest?.let { am.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private companion object {
        const val LEAD_ID = "astian-lead-"
        private fun isLead(utteranceId: String?) = utteranceId?.startsWith(LEAD_ID) == true
    }
}
// (Road-abbreviation → spoken-form expansion moved to EnNavStrings.expandForSpeech in core/i18n, so it's
//  English-scoped and opt-in — other languages leave road names untouched.)
