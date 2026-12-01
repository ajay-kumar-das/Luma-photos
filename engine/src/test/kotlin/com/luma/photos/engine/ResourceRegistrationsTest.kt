package com.luma.photos.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ResourceRegistrationsTest {
    @Test
    fun closesInReverseOrderOnlyOnceEvenWhenCleanupFails() {
        val registrations = ResourceRegistrations()
        val steps = mutableListOf<String>()
        val failure = IllegalStateException("thermal unregister")
        registrations.register({ steps += "memory+" }, { steps += "memory-" })
        registrations.register({ steps += "thermal+" }, { throw failure })
        registrations.register({ steps += "power+" }, { steps += "power-" })
        assertSame(failure, assertThrows(IllegalStateException::class.java, registrations::close))
        registrations.close()
        assertEquals(listOf("memory+", "thermal+", "power+", "power-", "memory-"), steps)
    }

    @Test
    fun partialStartupRollsBackAndKeepsOriginalFailure() {
        val registrations = ResourceRegistrations()
        val startup = IllegalStateException("receiver registration")
        val cleanup = IllegalStateException("unregister")
        val failure =
            assertThrows(IllegalStateException::class.java) {
                val result =
                    runCatching {
                        registrations.register({}, { throw cleanup })
                        registrations.register({ throw startup }, { error("Unacquired callback was released") })
                    }
                result.exceptionOrNull()?.let(registrations::rollback)
            }
        assertSame(startup, failure)
        assertEquals(listOf(cleanup), failure.suppressed.toList())
        registrations.close()
    }
}
