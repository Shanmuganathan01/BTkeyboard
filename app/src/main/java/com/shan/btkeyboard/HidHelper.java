package com.shan.btkeyboard;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Makes the phone appear to Windows as a real Bluetooth keyboard + mouse (HID device).
 * It accepts the SAME text instructions your app already sends over Wi-Fi
 * (MOVE:dx:dy, LEFT_CLICK, SCROLL_UNITS:n, CTRL_C, "a", ...) and converts them
 * to HID reports. No PC software is needed for this mode.
 *
 * Needs Android 9+ (API 28) and a phone whose software supports the HID Device profile.
 * Typing assumes a US keyboard layout on the PC. Non-ASCII characters (Tamil, emoji)
 * cannot be sent in this mode.
 */
@SuppressLint("MissingPermission")
public class HidHelper {

    public interface Listener {
        /** Always called on the main thread. */
        void onStatus(String text, boolean connected, boolean ready);
    }

    // ---- HID report descriptor: keyboard (report id 1) + mouse (report id 2) ----
    private static final int[] DESC = {
            // Keyboard
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, 0x01,
            0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01,
            0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
            0x95, 0x05, 0x75, 0x01, 0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x91, 0x02,
            0x95, 0x01, 0x75, 0x03, 0x91, 0x01,
            0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65,
            0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
            0xC0,
            // Mouse: buttons(3) + x + y + wheel (relative, signed 8-bit)
            0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, 0x02, 0x09, 0x01, 0xA1, 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01,
            0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x05, 0x81, 0x01,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38,
            0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06,
            0xC0, 0xC0
    };

    private static final int ID_KEYBOARD = 1;
    private static final int ID_MOUSE = 2;

    private static final int MOD_CTRL = 0x01;
    private static final int MOD_SHIFT = 0x02;
    private static final int MOD_GUI = 0x08;

    // Special key usages
    private static final int K_ENTER = 0x28, K_ESC = 0x29, K_BACKSPACE = 0x2A, K_TAB = 0x2B,
            K_SPACE = 0x2C, K_PRTSC = 0x46, K_DELETE = 0x4C, K_RIGHT = 0x4F, K_LEFT = 0x50,
            K_DOWN = 0x51, K_UP = 0x52;

    // Same key order as the PC server: - = [ ] \ ; ' , . / `
    private static final String PLAIN_CHARS = "-=[]\\;',./`";
    private static final int[] PLAIN_USAGE = {0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x36, 0x37, 0x38, 0x35};
    // ! @ # $ % ^ & * ( ) _ + { } | : " < > ? ~
    private static final String SHIFTED_CHARS = "!@#$%^&*()_+{}|:\"<>?~";
    private static final int[] SHIFTED_USAGE = {0x1E, 0x1F, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27,
            0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x36, 0x37, 0x38, 0x35};

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Executor callbackExecutor = Executors.newSingleThreadExecutor();

    private BluetoothHidDevice hid;
    private volatile BluetoothDevice host;
    private volatile boolean registered = false;

    private int mouseButtons = 0;
    private int scrollAccum = 0;

    public HidHelper(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    // ------------------------------------------------------------------
    // Setup / teardown
    // ------------------------------------------------------------------

    public void start() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            status("This phone has no Bluetooth", false, false);
            return;
        }
        if (!adapter.isEnabled()) {
            status("Turn Bluetooth on, then tap again", false, false);
            return;
        }
        if (hid != null && registered) {
            status(isConnected() ? "Bluetooth connected" : "Bluetooth ready", isConnected(), true);
            return;
        }
        if (hid != null) return; // registering, wait for callback
        boolean ok = adapter.getProfileProxy(context, serviceListener, BluetoothProfile.HID_DEVICE);
        if (!ok) {
            status("This phone does not support Bluetooth keyboard mode", false, false);
        }
    }

    public void stop() {
        try {
            if (hid != null) {
                BluetoothDevice h = host;
                if (h != null) hid.disconnect(h);
                hid.unregisterApp();
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter != null) adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid);
            }
        } catch (Exception ignored) {
        }
        hid = null;
        host = null;
        registered = false;
    }

    public boolean isConnected() {
        return hid != null && host != null;
    }

    public boolean isReady() {
        return registered;
    }

    public List<BluetoothDevice> getPairedDevices() {
        List<BluetoothDevice> list = new ArrayList<>();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null && adapter.getBondedDevices() != null) list.addAll(adapter.getBondedDevices());
        return list;
    }

    public boolean connect(BluetoothDevice device) {
        if (hid == null || !registered) {
            status("Bluetooth not ready yet", false, false);
            return false;
        }
        return hid.connect(device);
    }

    public void disconnectHost() {
        BluetoothDevice h = host;
        if (hid != null && h != null) hid.disconnect(h);
    }

    private final BluetoothProfile.ServiceListener serviceListener = new BluetoothProfile.ServiceListener() {
        @Override
        public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile != BluetoothProfile.HID_DEVICE) return;
            hid = (BluetoothHidDevice) proxy;
            byte[] descriptor = new byte[DESC.length];
            for (int i = 0; i < DESC.length; i++) descriptor[i] = (byte) DESC[i];
            BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                    "BT Keyboard", "Phone keyboard and trackpad", "Shan",
                    BluetoothHidDevice.SUBCLASS1_COMBO, descriptor);
            boolean ok = hid.registerApp(sdp, null, null, callbackExecutor, callback);
            if (!ok) status("Could not start Bluetooth keyboard mode on this phone", false, false);
        }

        @Override
        public void onServiceDisconnected(int profile) {
            if (profile != BluetoothProfile.HID_DEVICE) return;
            hid = null;
            host = null;
            registered = false;
            status("Bluetooth service stopped", false, false);
        }
    };

    private final BluetoothHidDevice.Callback callback = new BluetoothHidDevice.Callback() {
        @Override
        public void onAppStatusChanged(BluetoothDevice pluggedDevice, boolean isRegistered) {
            registered = isRegistered;
            if (isRegistered) {
                status("Bluetooth ready - choose your PC", false, true);
            } else {
                status("Bluetooth keyboard mode stopped", false, false);
            }
        }

        @Override
        public void onConnectionStateChanged(BluetoothDevice device, int state) {
            if (state == BluetoothProfile.STATE_CONNECTED) {
                host = device;
                mouseButtons = 0;
                status("Bluetooth connected to " + nameOf(device), true, true);
            } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                BluetoothDevice h = host;
                if (h != null && h.equals(device)) host = null;
                mouseButtons = 0;
                status("Bluetooth disconnected", false, registered);
            } else if (state == BluetoothProfile.STATE_CONNECTING) {
                status("Connecting to " + nameOf(device) + "...", false, registered);
            }
        }
    };

    public static String nameOf(BluetoothDevice d) {
        String n = d.getName();
        return (n == null || n.isEmpty()) ? d.getAddress() : n;
    }

    private void status(String text, boolean connected, boolean ready) {
        main.post(() -> listener.onStatus(text, connected, ready));
    }

    // ------------------------------------------------------------------
    // Instruction handling (same strings the Wi-Fi mode sends)
    // ------------------------------------------------------------------

    public synchronized void handle(String cmd) {
        if (cmd == null || cmd.isEmpty() || !isConnected()) return;
        try {
            if (cmd.startsWith("MOVE:")) {
                String[] p = cmd.split(":");
                move(Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                return;
            }
            if (cmd.startsWith("SCROLL_UNITS:")) {
                // units > 0 = scroll down; 120 units = 1 wheel notch
                scrollAccum += Integer.parseInt(cmd.substring(13));
                int clicks = scrollAccum / 120;
                if (clicks != 0) {
                    scrollAccum -= clicks * 120;
                    wheel(-clicks);
                }
                return;
            }
            if (cmd.startsWith("SCROLL_UP:")) {
                wheel(Integer.parseInt(cmd.substring(10)));
                return;
            }
            if (cmd.startsWith("SCROLL_DOWN:")) {
                wheel(-Integer.parseInt(cmd.substring(12)));
                return;
            }
            switch (cmd) {
                case "LEFT_CLICK": click(1); break;
                case "RIGHT_CLICK": click(2); break;
                case "MOUSE_DOWN": mouseButtons |= 1; mouseReport(0, 0, 0); break;
                case "MOUSE_UP": mouseButtons &= ~1; mouseReport(0, 0, 0); break;
                case "CTRL_A": key(MOD_CTRL, 0x04); break;
                case "CTRL_C": key(MOD_CTRL, 0x06); break;
                case "CTRL_V": key(MOD_CTRL, 0x19); break;
                case "CTRL_S": key(MOD_CTRL, 0x16); break;
                case "CLOSE_ALL": key(MOD_CTRL, 0x1A); break; // Ctrl+W
                case "ESCAPE": key(0, K_ESC); break;
                case "DELETE": key(0, K_DELETE); break;
                case "BACKSPACE": key(0, K_BACKSPACE); break;
                case "PRINTSCREEN": key(0, K_PRTSC); break;
                case "WINDOWS": key(MOD_GUI, 0); break;
                case "TAB": key(0, K_TAB); break;
                case "ENTER": key(0, K_ENTER); break;
                case "SPACE": key(0, K_SPACE); break;
                case "LEFT": key(0, K_LEFT); break;
                case "RIGHT": key(0, K_RIGHT); break;
                case "UP": key(0, K_UP); break;
                case "DOWN": key(0, K_DOWN); break;
                default:
                    if (cmd.length() == 1) typeChar(cmd.charAt(0));
            }
        } catch (Exception ignored) {
        }
    }

    // ---- keyboard ----

    private void key(int modifier, int usage) {
        sendReport(ID_KEYBOARD, new byte[]{(byte) modifier, 0, (byte) usage, 0, 0, 0, 0, 0});
        sendReport(ID_KEYBOARD, new byte[8]); // release all
    }

    private void typeChar(char c) {
        if (c >= 'a' && c <= 'z') {
            key(0, 0x04 + (c - 'a'));
        } else if (c >= 'A' && c <= 'Z') {
            key(MOD_SHIFT, 0x04 + (c - 'A'));
        } else if (c >= '1' && c <= '9') {
            key(0, 0x1E + (c - '1'));
        } else if (c == '0') {
            key(0, 0x27);
        } else {
            int i = PLAIN_CHARS.indexOf(c);
            if (i >= 0) {
                key(0, PLAIN_USAGE[i]);
                return;
            }
            i = SHIFTED_CHARS.indexOf(c);
            if (i >= 0) key(MOD_SHIFT, SHIFTED_USAGE[i]);
            // anything else (Tamil, emoji ...) cannot be sent over Bluetooth keyboard mode
        }
    }

    // ---- mouse ----

    private void mouseReport(int dx, int dy, int wheel) {
        sendReport(ID_MOUSE, new byte[]{(byte) mouseButtons, (byte) dx, (byte) dy, (byte) wheel});
    }

    private void move(int dx, int dy) {
        while (dx != 0 || dy != 0) {
            int sx = Math.max(-127, Math.min(127, dx));
            int sy = Math.max(-127, Math.min(127, dy));
            mouseReport(sx, sy, 0);
            dx -= sx;
            dy -= sy;
        }
    }

    private void wheel(int amount) {
        while (amount != 0) {
            int step = Math.max(-127, Math.min(127, amount));
            mouseReport(0, 0, step);
            amount -= step;
        }
    }

    private void click(int buttonMask) {
        int saved = mouseButtons;
        mouseButtons = saved | buttonMask;
        mouseReport(0, 0, 0);
        mouseButtons = saved;
        mouseReport(0, 0, 0);
    }

    // ---- low level ----

    private void sendReport(int id, byte[] data) {
        BluetoothHidDevice h = hid;
        BluetoothDevice d = host;
        if (h == null || d == null) return;
        h.sendReport(d, id, data);
    }
}
