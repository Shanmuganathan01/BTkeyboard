package com.shan.btkeyboard;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * BtHelper - Standard Bluetooth RFCOMM Serial Connection Client.
 *
 * Connects over standard Bluetooth Serial (SPP UUID: 00001101-0000-1000-8000-00805F9B34FB)
 * to the PC running KeyboardServer.java. Works on 100% of Android phones and devices.
 * Sends the exact same text instructions as Wi-Fi mode.
 */
@SuppressLint("MissingPermission")
public class BtHelper {

    // Standard Serial Port Profile (SPP) UUID
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    public interface Listener {
        void onStatus(String text, boolean connected);
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private BluetoothAdapter adapter;
    private BluetoothSocket socket;
    private PrintWriter writer;
    private volatile boolean isConnected = false;

    public BtHelper(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.adapter = BluetoothAdapter.getDefaultAdapter();
    }

    public boolean isBluetoothAvailable() {
        return adapter != null;
    }

    public boolean isBluetoothEnabled() {
        return adapter != null && adapter.isEnabled();
    }

    public List<BluetoothDevice> getPairedDevices() {
        List<BluetoothDevice> list = new ArrayList<>();
        if (adapter != null && adapter.getBondedDevices() != null) {
            list.addAll(adapter.getBondedDevices());
        }
        return list;
    }

    public static String nameOf(BluetoothDevice device) {
        if (device == null) return "Unknown";
        String name = device.getName();
        return (name == null || name.isEmpty()) ? device.getAddress() : name;
    }

    public boolean isConnected() {
        return isConnected && socket != null && socket.isConnected();
    }

    public void connect(BluetoothDevice device) {
        if (device == null) return;
        disconnect();

        status("Connecting to " + nameOf(device) + " via Bluetooth...", false);

        executor.execute(() -> {
            try {
                try {
                    if (adapter != null && adapter.isDiscovering()) {
                        adapter.cancelDiscovery();
                    }
                } catch (SecurityException ignored) {
                }

                BluetoothSocket tmpSocket = null;
                try {
                    tmpSocket = device.createRfcommSocketToServiceRecord(SPP_UUID);
                    tmpSocket.connect();
                } catch (IOException e) {
                    // Fallback to hidden createRfcommSocket method if standard SDP fails
                    try {
                        tmpSocket = (BluetoothSocket) device.getClass()
                                .getMethod("createRfcommSocket", int.class)
                                .invoke(device, 1);
                        if (tmpSocket != null) tmpSocket.connect();
                    } catch (Exception ex) {
                        throw e; // re-throw original exception if fallback fails
                    }
                }

                if (tmpSocket != null && tmpSocket.isConnected()) {
                    socket = tmpSocket;
                    writer = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                    isConnected = true;
                    status("Bluetooth connected to " + nameOf(device), true);
                } else {
                    throw new IOException("Could not establish RFCOMM socket connection");
                }

            } catch (Exception e) {
                disconnect();
                status("Bluetooth connection failed: " + e.getMessage(), false);
            }
        });
    }

    public void sendInstruction(String cmd) {
        if (!isConnected() || writer == null) return;
        executor.execute(() -> {
            try {
                if (writer != null) {
                    writer.println(cmd);
                }
            } catch (Exception e) {
                disconnect();
                status("Bluetooth connection lost", false);
            }
        });
    }

    public void disconnect() {
        isConnected = false;
        executor.execute(() -> {
            try {
                if (writer != null) writer.close();
                if (socket != null) socket.close();
            } catch (Exception ignored) {
            } finally {
                writer = null;
                socket = null;
            }
        });
    }

    public void stop() {
        disconnect();
        executor.shutdown();
    }

    private void status(String text, boolean connected) {
        main.post(() -> listener.onStatus(text, connected));
    }
}
