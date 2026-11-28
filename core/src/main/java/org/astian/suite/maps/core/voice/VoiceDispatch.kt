package org.astian.suite.maps.core.voice

internal class VoiceDispatch(
    private val now: () -> Long,
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val requestFocus: () -> Boolean,
    private val abandonFocus: () -> Unit,
) {
    data class Prompt(
        val generation: Long,
        val id: String,
        val text: String,
        val interrupt: Boolean,
        val ignoreMute: Boolean,
        val expiresAt: Long,
    )

    var generation = 0L
        private set
    private var sequence = 0L
    private var held = false
    private var focusReadyAt = 0L
    private var active: Prompt? = null
    private var waiting: Pair<Prompt, (Prompt) -> Unit>? = null
    private var deferred: Runnable? = null
    private val release = Runnable {
        synchronized(this) {
            if (active == null && waiting == null) releaseFocus()
        }
    }

    @Synchronized fun prompt(text: String, interrupt: Boolean, ignoreMute: Boolean) = Prompt(
        generation, "astian-${++sequence}", text, interrupt, ignoreMute, now() + MAX_AGE_MS,
    )

    @Synchronized fun valid(prompt: Prompt): Boolean =
        prompt.generation == generation && now() < prompt.expiresAt

    @Synchronized fun isActive(id: String?): Boolean = id != null && active?.id == id

    @Synchronized fun submit(prompt: Prompt, speak: (Prompt) -> Unit) {
        if (!valid(prompt)) return
        if (active != null) {
            waiting = prompt to speak
            return
        }
        remove(release)
        if (!held) {
            if (!requestFocus()) {
                abandonFocus()
                return
            }
            if (!valid(prompt)) {
                abandonFocus()
                return
            }
            held = true
            focusReadyAt = now() + FOCUS_LEAD_MS
        }
        active = prompt
        val task = Runnable {
            synchronized(this) {
                if (active?.id != prompt.id) return@synchronized
                deferred = null
                if (valid(prompt) && held) {
                    try {
                        speak(prompt)
                    } catch (error: Exception) {
                        complete(prompt.id)
                        throw error
                    }
                } else complete(prompt.id)
            }
        }
        deferred = task
        val delay = (focusReadyAt - now()).coerceAtLeast(0)
        post(task, delay)
    }

    @Synchronized fun complete(id: String?) {
        if (id == null || active?.id != id) return
        active = null
        val next = waiting
        waiting = null
        if (next != null && valid(next.first)) submit(next.first, next.second)
        if (active == null) {
            remove(release)
            post(release, FOCUS_HOLD_MS)
        }
    }

    @Synchronized fun cancel(keepFocus: Boolean = false) {
        generation++
        deferred?.let(remove)
        deferred = null
        active = null
        waiting = null
        remove(release)
        if (keepFocus && held) post(release, FOCUS_HOLD_MS) else releaseFocus()
    }

    private fun releaseFocus() {
        if (held) abandonFocus()
        held = false
    }

    companion object {
        const val MAX_AGE_MS = 10_000L
        const val FOCUS_LEAD_MS = 350L
        const val FOCUS_HOLD_MS = 1_500L
    }
}
