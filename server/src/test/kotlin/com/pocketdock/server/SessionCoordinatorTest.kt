package com.pocketdock.server

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SessionCoordinatorTest {
    @Test
    fun repeatedSessionCreationAndClosingDoesNotRetainExpiryTasks() = runBlocking {
        SessionCoordinator(SessionStore(), JsonArray(emptyList())).use { coordinator ->
            repeat(1000) {
                val ticket = coordinator.createManaged()
                coordinator.manage(ticket.sessionId(), ticket.controlToken(), "end")
            }
            assertTrue(coordinator.backgroundTaskCount() <= 1,
                "Only periodic rate-limit cleanup may remain; ended rooms must not keep 2-minute timers")
        }
    }

    @Test
    fun coordinatorShutdownReleasesTasksAndRejectsNewSessions() = runBlocking {
        val coordinator = SessionCoordinator(SessionStore(), JsonArray(emptyList()))
        repeat(50) { coordinator.createManaged() }
        coordinator.close()
        assertEquals(0, coordinator.backgroundTaskCount())
        assertThrows(IllegalStateException::class.java) { runBlocking { coordinator.createManaged() } }
        Unit
    }

    @Test
    fun unattachedRmiSessionIsRemovedAfterQrExpires() = runBlocking {
        SessionCoordinator(SessionStore(ttlMillis = 30), JsonArray(emptyList())).use { coordinator ->
            val ticket = coordinator.createManaged()
            withTimeout(2_000) {
                while (true) {
                    try {
                        coordinator.manage(ticket.sessionId(), ticket.controlToken(), "status")
                    } catch (_: SecurityException) {
                        break
                    }
                    delay(10)
                }
            }
        }
    }

    @Test
    fun managementTokenCannotControlAnotherSession() = runBlocking {
        SessionCoordinator(SessionStore(), JsonArray(emptyList())).use { coordinator ->
            val first = coordinator.createManaged()
            val second = coordinator.createManaged()
            assertNotEquals(first.controlToken(), second.controlToken())
            assertFalse(first.toString().contains(first.controlToken()))
            assertThrows(SecurityException::class.java) {
                runBlocking { coordinator.manage(first.sessionId(), second.controlToken(), "end") }
            }
            assertEquals("WAITING", coordinator.manage(first.sessionId(), first.controlToken(), "status"))
        }
    }
}
