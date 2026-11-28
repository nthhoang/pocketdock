package com.pocketdock.server

import com.pocketdock.rmi.LoopbackSockets
import com.pocketdock.rmi.SessionControl
import com.pocketdock.rmi.SessionTicket
import kotlinx.coroutines.runBlocking
import java.rmi.registry.LocateRegistry
import java.rmi.registry.Registry
import java.rmi.server.UnicastRemoteObject

/** Fixed ports simplify local packaging; neither endpoint accepts LAN connections. */
data class RmiPorts(val registry: Int = 1099, val service: Int = 1100) {
    init {
        require(registry in 1..65535 && service in 1..65535 && registry != service) { "Invalid RMI ports" }
    }
    companion object {
        fun fromEnv(): RmiPorts = RmiPorts(
            System.getenv("POCKETDOCK_RMI_REGISTRY_PORT")?.toInt() ?: 1099,
            System.getenv("POCKETDOCK_RMI_SERVICE_PORT")?.toInt() ?: 1100,
        )
    }
}

class RmiServer(coordinator: SessionCoordinator, ports: RmiPorts) : AutoCloseable {
    private val service = object : SessionControl {
        override fun createSession(): SessionTicket = runBlocking { coordinator.createManaged() }
        override fun approve(sessionId: String, controlToken: String): Boolean =
            runBlocking { coordinator.manage(sessionId, controlToken, "approve") == "CONNECTED" }
        override fun reject(sessionId: String, controlToken: String) {
            runBlocking { coordinator.manage(sessionId, controlToken, "reject") }
        }
        override fun endSession(sessionId: String, controlToken: String) {
            runBlocking { coordinator.manage(sessionId, controlToken, "end") }
        }
        override fun status(sessionId: String, controlToken: String): String =
            runBlocking { coordinator.manage(sessionId, controlToken, "status") }
    }
    private val registry: Registry

    init {
        val sockets = LoopbackSockets()
        val stub = UnicastRemoteObject.exportObject(service, ports.service, sockets, sockets)
        try {
            registry = LocateRegistry.createRegistry(ports.registry, sockets, sockets)
        } catch (e: Exception) {
            UnicastRemoteObject.unexportObject(service, true)
            throw e
        }
        try {
            registry.rebind(SessionControl.BINDING, stub)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    override fun close() {
        UnicastRemoteObject.unexportObject(registry, true)
        UnicastRemoteObject.unexportObject(service, true)
    }
}
