package com.ermao.library.features.reader.presentation

import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Test

class ReaderNavigatorAttachmentStateTest {
    @Test
    fun containerCallbackBeforePreparationDefersThenBindsExactlyOnce() {
        val state = ReaderNavigatorAttachmentState<Any, Any>()
        val session = Any()
        val navigator = Any()

        assertNull(state.claim(session, fragmentStateSaved = false, containerReady = true))

        assertTrue(state.publish(session, session, navigator))
        val prepared = state.claim(session, fragmentStateSaved = false, containerReady = true)
        assertSame(session, prepared?.session)
        assertSame(navigator, prepared?.navigator)
        assertNull(state.claim(session, fragmentStateSaved = false, containerReady = true))

        state.markBound(requireNotNull(prepared))
        assertNull(state.claim(session, fragmentStateSaved = false, containerReady = true))
    }

    @Test
    fun preparationCompletingForReplacedSessionCannotBindCurrentSession() {
        val state = ReaderNavigatorAttachmentState<Any, Any>()
        val preparingSession = Any()
        val currentSession = Any()

        assertFalse(state.publish(currentSession, preparingSession, Any()))
        assertNull(state.claim(currentSession, fragmentStateSaved = false, containerReady = true))
    }

    @Test
    fun savedFragmentStateAndUnavailableContainerDeferThePreparedPair() {
        val state = ReaderNavigatorAttachmentState<Any, Any>()
        val session = Any()
        val navigator = Any()

        assertTrue(state.publish(session, session, navigator))
        assertNull(state.claim(session, fragmentStateSaved = false, containerReady = false))
        assertNull(state.claim(session, fragmentStateSaved = true, containerReady = true))
        assertSame(navigator, state.claim(session, fragmentStateSaved = false, containerReady = true)?.navigator)
    }

    @Test
    fun fastPasswordRetryWaitsForTheReplacementContainer() {
        val state = ReaderNavigatorAttachmentState<Any, Any>()
        val locked = Any()
        assertNull(state.claim(locked, fragmentStateSaved = false, containerReady = true))
        state.discard(locked)

        val retry = Any()
        val navigator = Any()
        assertTrue(state.publish(retry, retry, navigator))
        assertNull(state.claim(retry, fragmentStateSaved = false, containerReady = false))
        val prepared = state.claim(retry, fragmentStateSaved = false, containerReady = true)
        assertSame(navigator, prepared?.navigator)
        state.markBound(requireNotNull(prepared))
        assertNull(state.claim(retry, fragmentStateSaved = false, containerReady = true))
    }
}
