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

    @Test
    fun resolveClientKeyOnlyTrustsProxyHeadersFromLoopback() {
        assertEquals("203.0.113.5", resolveClientKey("127.0.0.1", "203.0.113.5", "198.51.100.1"))
        assertEquals("198.51.100.1", resolveClientKey("::1", null, "198.51.100.1, 10.0.0.1"))
        assertEquals("192.168.1.50", resolveClientKey("192.168.1.50", "203.0.113.5", "198.51.100.1"))
    }

    @Test
    fun coordinatorEnforcesMaxActiveRooms() = runBlocking {
        SessionCoordinator(SessionStore(), JsonArray(emptyList()), maxRooms = 2).use { coordinator ->
            val first = coordinator.createManaged()
            coordinator.createManaged()
            assertThrows(IllegalStateException::class.java) { runBlocking { coordinator.createManaged() } }
            coordinator.manage(first.sessionId(), first.controlToken(), "end")
            assertNotNull(coordinator.createManaged())
        }
    }
}
