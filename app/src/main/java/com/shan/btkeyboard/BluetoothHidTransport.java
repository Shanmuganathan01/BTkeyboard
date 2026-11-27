package com.shan.btkeyboard;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppQosSettings;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Makes the phone act as a real Bluetooth keyboard + mouse (Android HID Device profile).
 * The PC needs NO software: pair it once like any Bluetooth keyboard.
 *
 * It understands the same text commands as the Wi-Fi server and converts them to
 * HID keyboard / mouse reports. Typing supports normal US keyboard characters.
 */
@SuppressLint("MissingPermission")
public class BluetoothHidTransport implements Transport {

    public interface Listener {
        void onStatus(String text);
        void onConnectionChanged(boolean connected);
    }

    // HID report descriptor: Report ID 1 = keyboard, Report ID 2 = mouse (3 buttons, X, Y, wheel)
    private static final int[] DESC = {
            // ---- Keyboard ----
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, 0x01,
            0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01,
            0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
            0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65,
            0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
            0xC0,
            // ---- Mouse ----
            0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, 0x02, 0x09, 0x01, 0xA1, 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01,
            0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x05, 0x81, 0x01,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38,
            0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06,
            0xC0, 0xC0
    };

    private static final int MOD_CTRL = 0x01;
    private static final int MOD_SHIFT = 0x02;
    private static final int MOD_GUI = 0x08;

    private static final String PLAIN_CHARS = "-=[]\\;',./`";
    private static final int[] PLAIN_KEYS = {0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x36, 0x37, 0x38, 0x35};
    private static final String SHIFT_CHARS = "!@#$%^&*()_+{}|:\"<>?~";
    private static final int[] SHIFT_KEYS = {0x1E, 0x1F, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27,
            0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x36, 0x37, 0x38, 0x35};

    private final Context context;
    private final BluetoothAdapter adapter;
    private final Listener listener;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private BluetoothHidDevice hid;
    private volatile BluetoothDevice host;
    private volatile boolean connected = false;
    private boolean registered = false;

    private int buttons = 0;
    private float wheelUnits = 0f;

    public BluetoothHidTransport(Context context, BluetoothAdapter adapter, Listener listener) {
        this.context = context;
        this.adapter = adapter;
        this.listener = listener;
    }

    // ------------------------------------------------------------------ setup

    public void start() {
        listener.onStatus("Bluetooth: starting...");
        boolean ok = adapter.getProfileProxy(context, new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (profile != BluetoothProfile.HID_DEVICE) return;
                hid = (BluetoothHidDevice) proxy;
                registerApp();
            }

            @Override
            public void onServiceDisconnected(int profile) {
                if (profile != BluetoothProfile.HID_DEVICE) return;
                hid = null;
                registered = false;
                setConnected(false);
            }
        }, BluetoothProfile.HID_DEVICE);

        if (!ok) {
            listener.onStatus("This phone doesn't support Bluetooth keyboard mode");
        }
    }

    private void registerApp() {
        BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                "BT Keyboard", "Phone keyboard and trackpad", "Phone",
                BluetoothHidDevice.SUBCLASS1_COMBO, descriptor());
        BluetoothHidDeviceAppQosSettings qos = new BluetoothHidDeviceAppQosSettings(
                BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
                800, 9, 0, 11250, BluetoothHidDeviceAppQosSettings.MAX);

        boolean ok = hid.registerApp(sdp, null, qos, context.getMainExecutor(), callback);
        if (!ok) listener.onStatus("Couldn't start Bluetooth keyboard mode");
    }

    private static byte[] descriptor() {
        byte[] b = new byte[DESC.length];
        for (int i = 0; i < DESC.length; i++) b[i] = (byte) DESC[i];
        return b;
    }

    private final BluetoothHidDevice.Callback callback = new BluetoothHidDevice.Callback() {
        @Override
        public void onAppStatusChanged(BluetoothDevice pluggedDevice, boolean isRegistered) {
            registered = isRegistered;
            if (isRegistered) {
                listener.onStatus("Bluetooth ready - connecting to your paired PC...");
                connectBonded();
            } else {
                listener.onStatus("Bluetooth keyboard mode stopped");
            }
        }

        @Override
        public void onConnectionStateChanged(BluetoothDevice device, int state) {
            if (state == BluetoothProfile.STATE_CONNECTED) {
                host = device;
                setConnected(true);
            } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                if (device != null && device.equals(host)) {
                    host = null;
                    setConnected(false);
                }
            }
        }

        @Override
        public void onGetReport(BluetoothDevice device, byte type, byte id, int bufferSize) {
            if (hid != null) hid.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ);
        }
    };

    private void setConnected(boolean c) {
        connected = c;
        listener.onConnectionChanged(c);
    }

    /** Tries to connect to computers this phone is already paired with. */
    public void connectBonded() {
        if (hid == null || !registered || connected) return;
        boolean tried = false;
        for (BluetoothDevice d : adapter.getBondedDevices()) {
            BluetoothClass bc = d.getBluetoothClass();
            if (bc != null && bc.getMajorDeviceClass() == BluetoothClass.Device.Major.COMPUTER) {
                hid.connect(d);
                tried = true;
            }
        }
        if (!tried) {
            listener.onStatus("Pair from your PC: Bluetooth settings > Add device > \""
                    + adapter.getName() + "\"");
        }
    }

    // --------------------------------------------------------------- Transport

    @Override
    public void send(String instruction) {
        try {
            worker.execute(() -> handle(instruction));
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public void close() {
        connected = false;
        worker.shutdownNow();
        try {
            if (hid != null) {
                hid.unregisterApp();
                adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid);
            }
        } catch (Exception ignored) {
        }
        hid = null;
        host = null;
    }

    // ------------------------------------------------- command -> HID reports

    private void handle(String cmd) {
        if (!connected || host == null || cmd.isEmpty()) return;

        if (cmd.startsWith("MOVE:")) {
            String[] p = cmd.split(":");
            moveMouse(Integer.parseInt(p[1]), Integer.parseInt(p[2]));
            return;
        }
        if (cmd.startsWith("SCROLL_UNITS:")) {
            // units > 0 = down, 120 units = 1 wheel click (Bluetooth wheel = whole clicks)
            wheelUnits += Integer.parseInt(cmd.substring(13));
            int clicks = (int) (wheelUnits / 120f);
            if (clicks != 0) {
                wheel(-clicks);
                wheelUnits -= clicks * 120f;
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
            case "LEFT_CLICK":  click(1); break;
            case "RIGHT_CLICK": click(2); break;
            case "MOUSE_DOWN":  buttons |= 1; mouse(0, 0, 0); break;
            case "MOUSE_UP":    buttons &= ~1; mouse(0, 0, 0); break;

            case "CTRL_A": key(MOD_CTRL, 0x04); break;
            case "CTRL_C": key(MOD_CTRL, 0x06); break;
            case "CTRL_V": key(MOD_CTRL, 0x19); break;
            case "CTRL_S": key(MOD_CTRL, 0x16); break;
            case "CLOSE_ALL": key(MOD_CTRL, 0x1A); break;   // Ctrl+W

            case "ESCAPE":      key(0, 0x29); break;
            case "DELETE":      key(0, 0x4C); break;
            case "BACKSPACE":   key(0, 0x2A); break;
            case "PRINTSCREEN": key(0, 0x46); break;
            case "WINDOWS":     key(MOD_GUI, 0); break;
            case "TAB":         key(0, 0x2B); break;
            case "ENTER":       key(0, 0x28); break;
            case "SPACE":       key(0, 0x2C); break;
            case "LEFT":        key(0, 0x50); break;
            case "RIGHT":       key(0, 0x4F); break;
            case "UP":          key(0, 0x52); break;
            case "DOWN":        key(0, 0x51); break;

            default:
                if (cmd.length() == 1) typeChar(cmd.charAt(0));
        }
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
            if (i >= 0) { key(0, PLAIN_KEYS[i]); return; }
            i = SHIFT_CHARS.indexOf(c);
            if (i >= 0) key(MOD_SHIFT, SHIFT_KEYS[i]);
            // other characters (other languages, emoji) can't be typed over Bluetooth
        }
    }

    private void key(int modifiers, int usage) {
        report(1, new byte[]{(byte) modifiers, 0, (byte) usage, 0, 0, 0, 0, 0});
        report(1, new byte[8]);   // release
    }

    private void click(int button) {
        buttons |= button;
        mouse(0, 0, 0);
        buttons &= ~button;
        mouse(0, 0, 0);
    }

    private void moveMouse(int dx, int dy) {
        while (dx != 0 || dy != 0) {
            int cx = Math.max(-127, Math.min(127, dx));
            int cy = Math.max(-127, Math.min(127, dy));
            mouse(cx, cy, 0);
            dx -= cx;
            dy -= cy;
        }
    }

    /** wheelClicks > 0 = scroll up. */
    private void wheel(int wheelClicks) {
        while (wheelClicks != 0) {
            int c = Math.max(-127, Math.min(127, wheelClicks));
            mouse(0, 0, c);
            wheelClicks -= c;
        }
    }

    private void mouse(int dx, int dy, int wheel) {
        report(2, new byte[]{(byte) buttons, (byte) dx, (byte) dy, (byte) wheel});
    }

    private void report(int id, byte[] data) {
        BluetoothHidDevice h = hid;
        BluetoothDevice d = host;
        if (h != null && d != null) h.sendReport(d, id, data);
    }
}