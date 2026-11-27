package com.shan.btkeyboard;

/**
 * A way of delivering the app's text commands (MOVE:x:y, LEFT_CLICK, CTRL_A ...)
 * to the PC. Two implementations exist: WifiTransport and BluetoothHidTransport.
 */
public interface Transport {
    /** Queue one command. Never blocks the UI thread. */
    void send(String instruction);

    boolean isConnected();

    void close();
}