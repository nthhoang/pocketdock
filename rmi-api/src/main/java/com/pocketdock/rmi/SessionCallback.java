package com.pocketdock.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;

/** A desktop exports this object so the server can call back over RMI. */
public interface SessionCallback extends Remote {
    void onJoinRequested(String sessionId, String device) throws RemoteException;
    void onStateChanged(String sessionId, String state) throws RemoteException;
}
