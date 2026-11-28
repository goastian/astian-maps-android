package org.astian.suite.maps.core.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceDispatchTest {
    private class Harness {
        var time = 0L
        var granted = true
        var requests = 0
        var abandons = 0
        var onRequest: () -> Unit = {}
        val spoken = mutableListOf<VoiceDispatch.Prompt>()
        val tasks = mutableListOf<Pair<Long, Runnable>>()
        val voice = VoiceDispatch(
            now = { time },
            post = { task, delay -> tasks.add(time + delay to task) },
            remove = { task -> tasks.removeAll { it.second === task } },
            requestFocus = { requests++; onRequest(); granted },
            abandonFocus = { abandons++ },
        )
        fun say(text: String = "Turn right") = voice.prompt(text, false, false).also {
            voice.submit(it) { prompt -> spoken.add(prompt) }
        }
        fun advance(ms: Long) {
            val target = time + ms
            while (true) {
                val next = tasks.minByOrNull { it.first }?.takeIf { it.first <= target } ?: break
                tasks.remove(next)
                time = next.first
                next.second.run()
            }
            time = target
        }
    }

    @Test fun stopAfter100msCancelsTheFocusLead() {
        val h = Harness()
        h.say()
        h.advance(100)
        h.voice.cancel()
        h.advance(1000)
        assertTrue(h.spoken.isEmpty())
        assertEquals(1, h.abandons)
        assertTrue(h.tasks.isEmpty())
    }

    @Test fun aCallbackAlreadyDequeuedCannotSpeakAfterCancellation() {
        val h = Harness()
        h.say()
        val dequeued = h.tasks.single().second
        h.voice.cancel()
        dequeued.run()
        assertTrue(h.spoken.isEmpty())
    }

    @Test fun deniedFocusNeverCallsTheSynthesizerOrQueuesAReplay() {
        val h = Harness()
        h.granted = false
        h.say()
        h.advance(1000)
        h.granted = true
        h.say("New prompt")
        h.advance(350)
        assertEquals(listOf("New prompt"), h.spoken.map { it.text })
        assertEquals(2, h.requests)
    }

    @Test fun newGenerationNeverPlaysOldRoutePrompts() {
        val h = Harness()
        h.say("Old route")
        h.advance(100)
        h.voice.cancel()
        h.say("New route")
        h.advance(350)
        assertEquals(listOf("New route"), h.spoken.map { it.text })
    }

    @Test fun slowSynthKeepsOnlyTheLatestWaitingPrompt() {
        val h = Harness()
        val first = h.say("First")
        h.advance(350)
        repeat(1000) { h.say("Waiting $it") }
        h.voice.complete(first.id)
        h.advance(0)
        assertEquals(listOf("First", "Waiting 999"), h.spoken.map { it.text })
        assertEquals(1, h.requests)
    }

    @Test fun expiredWaitingInstructionIsDropped() {
        val h = Harness()
        val first = h.say()
        h.advance(350)
        h.say("Stale")
        h.advance(VoiceDispatch.MAX_AGE_MS)
        h.voice.complete(first.id)
        h.advance(1500)
        assertEquals(1, h.spoken.size)
        assertEquals(1, h.abandons)
    }

    @Test fun initializationPromptHasGenerationAndExpiry() {
        val h = Harness()
        val pending = h.voice.prompt("Loading", false, true)
        assertTrue(pending.ignoreMute)
        h.advance(VoiceDispatch.MAX_AGE_MS)
        assertFalse(h.voice.valid(pending))
        h.voice.submit(pending) { fail("Expired prompt") }
        val next = h.voice.prompt("Next", false, false)
        h.voice.cancel()
        assertFalse(h.voice.valid(next))
        assertEquals(0, h.requests)
    }

    @Test fun oldAndDuplicateCompletionCannotReleaseANewerUtterance() {
        val h = Harness()
        val old = h.say("Same text")
        h.advance(350)
        h.voice.cancel()
        val current = h.say("Same text")
        h.advance(350)
        assertNotEquals(old.id, current.id)
        h.voice.complete(old.id)
        h.advance(2000)
        assertEquals(1, h.abandons)
        h.voice.complete(current.id)
        h.voice.complete(current.id)
        h.advance(1500)
        assertEquals(2, h.abandons)
    }

    @Test fun burstKeepsMusicDuckedAndRestoresItAfterTheTail() {
        val h = Harness()
        val first = h.say()
        h.advance(350)
        h.voice.complete(first.id)
        h.advance(1000)
        val second = h.say("Next")
        h.advance(0)
        assertEquals(2, h.spoken.size)
        h.advance(500)
        assertEquals(0, h.abandons)
        assertEquals(1, h.requests)
        h.voice.complete(second.id)
        h.advance(1499)
        assertEquals(0, h.abandons)
        h.advance(1)
        assertEquals(1, h.abandons)
    }

    @Test fun interruptKeepsTheOriginalFocusLeadAndDropsThePreviousPrompt() {
        val h = Harness()
        h.say("Old")
        h.advance(100)
        h.voice.cancel(keepFocus = true)
        h.say("Urgent")
        h.advance(249)
        assertTrue(h.spoken.isEmpty())
        h.advance(1)
        assertEquals(listOf("Urgent"), h.spoken.map { it.text })
        assertEquals(1, h.requests)
        assertEquals(0, h.abandons)
    }

    @Test fun cancellationAlsoDiscardsWaitingInstructionsAndRestoresMusicImmediately() {
        val h = Harness()
        val first = h.say()
        h.advance(350)
        h.say("Waiting")
        h.voice.cancel()
        h.voice.complete(first.id)
        h.advance(5000)
        assertEquals(1, h.spoken.size)
        assertEquals(1, h.abandons)
    }

    @Test fun failedSynthesisCanCompleteAndReleaseFocus() {
        val h = Harness()
        val prompt = h.voice.prompt("Failure", false, false)
        h.voice.submit(prompt) { throw IllegalStateException("Synthesizer failure") }
        assertThrows(IllegalStateException::class.java) { h.advance(350) }
        h.advance(1500)
        assertEquals(1, h.abandons)
    }

    @Test fun aSecondPromptCannotOvertakeTheFirstDuringTheFocusLead() {
        val h = Harness()
        val first = h.say("First")
        h.advance(100)
        h.say("Second")
        h.advance(249)
        assertTrue(h.spoken.isEmpty())
        h.advance(1)
        assertEquals(listOf("First"), h.spoken.map { it.text })
        h.voice.complete(first.id)
        h.advance(0)
        assertEquals(listOf("First", "Second"), h.spoken.map { it.text })
    }

    @Test fun cancellationDuringFocusRequestCannotReviveThePrompt() {
        val h = Harness()
        h.onRequest = { h.voice.cancel() }
        h.say()
        h.advance(1000)
        assertTrue(h.spoken.isEmpty())
        assertEquals(1, h.abandons)
        assertTrue(h.tasks.isEmpty())
    }
}
