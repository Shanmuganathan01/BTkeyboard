package com.shan.btkeyboard;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Sends commands to the PC server over a TCP socket (works on Wi-Fi and hotspot). */
public class WifiTransport implements Transport {

    private final String ip;
    private final int port;
    private final Runnable onLost;

    private Socket socket;
    private volatile PrintWriter writer;
    private volatile boolean connected = false;
    private volatile boolean closing = false;
    private final ExecutorService sender = Executors.newSingleThreadExecutor();

    public WifiTransport(String ip, int port, Runnable onLost) {
        this.ip = ip;
        this.port = port;
        this.onLost = onLost;
    }

    /** Blocking - call from a background thread. */
    public void connect() throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(ip, port), 3000);
        s.setTcpNoDelay(true);
        s.setKeepAlive(true);
        socket = s;
        writer = new PrintWriter(s.getOutputStream(), true);
        connected = true;

        // The server never sends anything; read() only returns when the PC
        // closes the connection (PC off / sleeping / server exited).
        Thread reader = new Thread(() -> {
            try {
                InputStream in = s.getInputStream();
                while (in.read() != -1) { /* ignore */ }
            } catch (IOException ignored) {
            }
            markLost();
        });
        reader.setDaemon(true);
        reader.start();
    }

    @Override
    public void send(String instruction) {
        try {
            sender.execute(() -> {
                PrintWriter w = writer;
                if (w == null || !connected) return;
                w.println(instruction);
                if (w.checkError()) markLost();
            });
        } catch (Exception ignored) {
            // executor already shut down
        }
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    private void markLost() {
        if (closing || !connected) return;
        connected = false;
        closeQuietly();
        if (onLost != null) onLost.run();
    }

    private void closeQuietly() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        closing = true;
        connected = false;
        sender.shutdownNow();
        new Thread(this::closeQuietly).start();
    }
}