import java.awt.AWTException;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.*;
import java.util.*;

/**
 * PC receiver for the Wi-Fi & Bluetooth Keyboard & Trackpad Android app.
 * Run:   javac KeyboardServer.java   then   java KeyboardServer
 * Listens on Wi-Fi TCP port 5000 AND Windows Bluetooth Serial COM Ports!
 */
public class KeyboardServer {

    private static final int PORT = 5000;
    private static Robot robot;

    // ---- fine-grained wheel helper (Windows) ----
    private static PrintWriter wheelWriter;
    private static float wheelAccum = 0f;

    private static final Map<Character, Integer> PLAIN = new HashMap<>();
    private static final Map<Character, Integer> SHIFTED = new HashMap<>();

    static {
        char[] p = {'-', '=', '[', ']', '\\', ';', '\'', ',', '.', '/', '`'};
        int[] pk = {KeyEvent.VK_MINUS, KeyEvent.VK_EQUALS, KeyEvent.VK_OPEN_BRACKET,
                KeyEvent.VK_CLOSE_BRACKET, KeyEvent.VK_BACK_SLASH, KeyEvent.VK_SEMICOLON,
                KeyEvent.VK_QUOTE, KeyEvent.VK_COMMA, KeyEvent.VK_PERIOD, KeyEvent.VK_SLASH,
                KeyEvent.VK_BACK_QUOTE};
        for (int i = 0; i < p.length; i++) PLAIN.put(p[i], pk[i]);

        char[] s = {'!', '@', '#', '$', '%', '^', '&', '*', '(', ')', '_', '+', '{', '}', '|', ':', '"', '<', '>', '?', '~'};
        int[] sk = {KeyEvent.VK_1, KeyEvent.VK_2, KeyEvent.VK_3, KeyEvent.VK_4, KeyEvent.VK_5,
                KeyEvent.VK_6, KeyEvent.VK_7, KeyEvent.VK_8, KeyEvent.VK_9, KeyEvent.VK_0,
                KeyEvent.VK_MINUS, KeyEvent.VK_EQUALS, KeyEvent.VK_OPEN_BRACKET,
                KeyEvent.VK_CLOSE_BRACKET, KeyEvent.VK_BACK_SLASH, KeyEvent.VK_SEMICOLON,
                KeyEvent.VK_QUOTE, KeyEvent.VK_COMMA, KeyEvent.VK_PERIOD, KeyEvent.VK_SLASH,
                KeyEvent.VK_BACK_QUOTE};
        for (int i = 0; i < s.length; i++) SHIFTED.put(s[i], sk[i]);
    }

    public static void main(String[] args) throws Exception {
        robot = new Robot();
        robot.setAutoDelay(0);

        startWheelHelper();
        startBluetoothSerialHelper();
        printIpAddresses();

        try (ServerSocket server = new ServerSocket(PORT)) {
            System.out.println("Listening on port " + PORT + " for Wi-Fi / Hotspot connections...");
            while (true) {
                Socket client = server.accept();
                client.setTcpNoDelay(true);
                System.out.println("Phone connected via Wi-Fi: " + client.getInetAddress().getHostAddress());
                new Thread(() -> handleClient(client)).start();
            }
        }
    }

    /**
     * Listens for incoming Bluetooth Serial (COM Port) connections on Windows.
     */
    private static void startBluetoothSerialHelper() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("win")) return;

        Thread btThread = new Thread(() -> {
            try {
                String psScript =
                        "$ErrorActionPreference='SilentlyContinue';"
                        + "[System.Reflection.Assembly]::LoadWithPartialName('System.IO.Ports') | Out-Null;"
                        + "while($true){"
                        + "  $ports = [System.IO.Ports.SerialPort]::GetPortNames();"
                        + "  foreach($p in $ports){"
                        + "    try{"
                        + "      $sp = New-Object System.IO.Ports.SerialPort $p,9600,None,8,One;"
                        + "      $sp.ReadTimeout = 1000;"
                        + "      $sp.Open();"
                        + "      [Console]::WriteLine('BT_CONNECTED:' + $p);"
                        + "      while($sp.IsOpen){"
                        + "        try{ $l = $sp.ReadLine(); if($l){ [Console]::WriteLine($l) } }catch{}"
                        + "      }"
                        + "    }catch{}"
                        + "  }"
                        + "  Start-Sleep -Seconds 2;"
                        + "}";
                String encoded = Base64.getEncoder().encodeToString(psScript.getBytes("UTF-16LE"));

                ProcessBuilder pb = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive",
                        "-EncodedCommand", encoded);
                pb.redirectErrorStream(true);
                Process proc = pb.start();

                BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), "UTF-8"));
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("BT_CONNECTED:")) {
                        System.out.println("Phone connected via Bluetooth (" + line.substring(13) + ")");
                    } else if (!line.startsWith("Unknown:") && !line.startsWith("#<")) {
                        try { handle(line); } catch (Exception ignored) {}
                    }
                }
            } catch (Exception e) {
                System.out.println("Bluetooth Serial helper notice: " + e.getMessage());
            }
        });
        btThread.setDaemon(true);
        btThread.start();
        System.out.println("Bluetooth Serial COM port listener started (Windows).");
    }

    private static void startWheelHelper() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("win")) return;
        try {
            String script =
                    "Add-Type -Namespace W -Name M -MemberDefinition '[DllImport(\"user32.dll\")] "
                    + "public static extern void mouse_event(uint f,int x,int y,int d,int e);';"
                    + "while(($l=[Console]::In.ReadLine()) -ne $null){"
                    + "[W.M]::mouse_event(2048,0,0,[int]$l,0)}";
            String encoded = Base64.getEncoder().encodeToString(script.getBytes("UTF-16LE"));

            ProcessBuilder pb = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive",
                    "-WindowStyle", "Hidden", "-EncodedCommand", encoded);
            pb.redirectErrorStream(true);
            final Process proc = pb.start();
            wheelWriter = new PrintWriter(new OutputStreamWriter(proc.getOutputStream()), true);

            Thread drain = new Thread(() -> {
                try { while (proc.getInputStream().read() != -1) {} } catch (Exception ignored) {}
            });
            drain.setDaemon(true);
            drain.start();

            Runtime.getRuntime().addShutdownHook(new Thread(proc::destroy));
            System.out.println("Smooth scroll helper started (Windows).");
        } catch (Exception e) {
            wheelWriter = null;
        }
    }

    private static void smoothScroll(int unitsDown) {
        if (wheelWriter != null) {
            wheelWriter.println(-unitsDown);
            if (!wheelWriter.checkError()) return;
            wheelWriter = null;
        }
        wheelAccum += unitsDown;
        int clicks = (int) (wheelAccum / 120f);
        if (clicks != 0) {
            robot.mouseWheel(clicks);
            wheelAccum -= clicks * 120f;
        }
    }

    private static void handleClient(Socket client) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), "UTF-8"))) {
            String line;
            while ((line = in.readLine()) != null) {
                try {
                    handle(line);
                } catch (Exception e) {
                    System.out.println("Bad command: " + line + " (" + e.getMessage() + ")");
                }
            }
        } catch (Exception ignored) {
        } finally {
            releaseMouse();
            System.out.println("Phone disconnected");
            try { client.close(); } catch (Exception ignored) {}
        }
    }

    public static synchronized void handle(String cmd) throws Exception {
        if (cmd.isEmpty()) return;

        if (cmd.startsWith("MOVE:")) {
            String[] p = cmd.split(":");
            Point cur = MouseInfo.getPointerInfo().getLocation();
            robot.mouseMove(cur.x + Integer.parseInt(p[1]), cur.y + Integer.parseInt(p[2]));
            return;
        }
        if (cmd.startsWith("SCROLL_UNITS:")) {
            smoothScroll(Integer.parseInt(cmd.substring(13)));
            return;
        }
        if (cmd.startsWith("SCROLL_UP:")) {
            robot.mouseWheel(-Integer.parseInt(cmd.substring(10)));
            return;
        }
        if (cmd.startsWith("SCROLL_DOWN:")) {
            robot.mouseWheel(Integer.parseInt(cmd.substring(12)));
            return;
        }

        switch (cmd) {
            case "LEFT_CLICK":  click(InputEvent.BUTTON1_DOWN_MASK); break;
            case "RIGHT_CLICK": click(InputEvent.BUTTON3_DOWN_MASK); break;
            case "MOUSE_DOWN":  robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); break;
            case "MOUSE_UP":    robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK); break;

            case "CTRL_A": combo(KeyEvent.VK_CONTROL, KeyEvent.VK_A); break;
            case "CTRL_C": combo(KeyEvent.VK_CONTROL, KeyEvent.VK_C); break;
            case "CTRL_V": combo(KeyEvent.VK_CONTROL, KeyEvent.VK_V); break;
            case "CTRL_S": combo(KeyEvent.VK_CONTROL, KeyEvent.VK_S); break;
            case "CLOSE_ALL": combo(KeyEvent.VK_CONTROL, KeyEvent.VK_W); break;

            case "ESCAPE":      tap(KeyEvent.VK_ESCAPE); break;
            case "DELETE":      tap(KeyEvent.VK_DELETE); break;
            case "BACKSPACE":   tap(KeyEvent.VK_BACK_SPACE); break;
            case "PRINTSCREEN": tap(KeyEvent.VK_PRINTSCREEN); break;
            case "WINDOWS":     tap(KeyEvent.VK_WINDOWS); break;
            case "TAB":         tap(KeyEvent.VK_TAB); break;
            case "ENTER":       tap(KeyEvent.VK_ENTER); break;
            case "SPACE":       tap(KeyEvent.VK_SPACE); break;
            case "LEFT":        tap(KeyEvent.VK_LEFT); break;
            case "RIGHT":       tap(KeyEvent.VK_RIGHT); break;
            case "UP":          tap(KeyEvent.VK_UP); break;
            case "DOWN":        tap(KeyEvent.VK_DOWN); break;

            default:
                if (cmd.length() == 1) typeChar(cmd.charAt(0));
                else System.out.println("Unknown: " + cmd);
        }
    }

    private static void click(int mask) {
        robot.mousePress(mask);
        robot.mouseRelease(mask);
    }

    private static void releaseMouse() {
        try { robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK); } catch (Exception ignored) {}
    }

    private static void tap(int key) {
        robot.keyPress(key);
        robot.keyRelease(key);
    }

    private static void combo(int modifier, int key) {
        robot.keyPress(modifier);
        robot.keyPress(key);
        robot.keyRelease(key);
        robot.keyRelease(modifier);
    }

    private static void typeChar(char c) {
        if (c >= 'a' && c <= 'z') {
            tap(KeyEvent.VK_A + (c - 'a'));
        } else if (c >= 'A' && c <= 'Z') {
            combo(KeyEvent.VK_SHIFT, KeyEvent.VK_A + (c - 'A'));
        } else if (c >= '0' && c <= '9') {
            tap(KeyEvent.VK_0 + (c - '0'));
        } else if (PLAIN.containsKey(c)) {
            tap(PLAIN.get(c));
        } else if (SHIFTED.containsKey(c)) {
            combo(KeyEvent.VK_SHIFT, SHIFTED.get(c));
        } else {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(String.valueOf(c)), null);
            robot.delay(30);
            combo(KeyEvent.VK_CONTROL, KeyEvent.VK_V);
        }
    }

    private static void printIpAddresses() throws SocketException {
        System.out.println("=== Type one of these IPs in the phone app ===");
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
            for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                if (a instanceof Inet4Address && a.isSiteLocalAddress())
                    System.out.println("  " + a.getHostAddress() + "   (" + ni.getDisplayName() + ")");
            }
        }
        System.out.println("===============================================");
    }
}
