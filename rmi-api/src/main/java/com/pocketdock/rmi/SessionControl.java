package com.pocketdock.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;

/** Desktop management API. The browser never receives the control token. */
public interface SessionControl extends Remote {
    String BINDING = "PocketDockSessions";
    SessionTicket createSession() throws RemoteException;
    void registerCallback(String sessionId, String controlToken, SessionCallback callback) throws RemoteException;
    boolean approve(String sessionId, String controlToken) throws RemoteException;
    void reject(String sessionId, String controlToken) throws RemoteException;
    void endSession(String sessionId, String controlToken) throws RemoteException;
    String status(String sessionId, String controlToken) throws RemoteException;
}
