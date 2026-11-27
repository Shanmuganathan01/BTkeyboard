package com.shan.btkeyboard;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the PC server on the local network (home Wi-Fi, phone hotspot, PC hotspot...).
 *
 * The phone sends a small UDP message "BTKB_DISCOVER" to port 5001 of
 *   - the broadcast address of every network it is on, and
 *   - every address in its own /24 subnet (works even where broadcast is blocked).
 * The PC server answers "BTKB_HERE:<pc name>:<tcp port>".
 */
public class PcDiscovery {

    public static final int DISCOVERY_PORT = 5001;

    public static class Pc {
        public final String ip;
        public final String name;
        public final int port;

        Pc(String ip, String name, int port) {
            this.ip = ip;
            this.name = name;
            this.port = port;
        }
    }

    /** Blocking - call from a background thread. Returns all PCs that answered. */
    public static List<Pc> find(int timeoutMs, String lastIp) {
        Map<String, Pc> found = new LinkedHashMap<>();
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setBroadcast(true);
            sock.setSoTimeout(150);

            byte[] msg = "BTKB_DISCOVER".getBytes("UTF-8");
            List<String> targets = buildTargets(lastIp);

            long start = System.currentTimeMillis();
            long nextBurst = start;
            long firstFound = 0;
            byte[] buf = new byte[256];

            while (System.currentTimeMillis() - start < timeoutMs) {
                long now = System.currentTimeMillis();

                if (found.isEmpty() && now >= nextBurst) {
                    for (String t : targets) {
                        try {
                            sock.send(new DatagramPacket(msg, msg.length,
                                    InetAddress.getByName(t), DISCOVERY_PORT));
                        } catch (Exception ignored) {
                            // unreachable interface etc. - skip
                        }
                    }
                    nextBurst = now + 900;   // UDP can be lost, so try again
                }

                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    sock.receive(p);
                    String s = new String(p.getData(), 0, p.getLength(), "UTF-8");
                    if (s.startsWith("BTKB_HERE:")) {
                        String[] parts = s.split(":");
                        String name = parts.length > 1 ? parts[1] : "PC";
                        int port = 5000;
                        if (parts.length > 2) {
                            try { port = Integer.parseInt(parts[2].trim()); } catch (Exception ignored) {}
                        }
                        String ip = p.getAddress().getHostAddress();
                        if (!found.containsKey(ip)) {
                            found.put(ip, new Pc(ip, name, port));
                            if (firstFound == 0) firstFound = System.currentTimeMillis();
                        }
                    }
                } catch (SocketTimeoutException ignored) {
                }

                // give other PCs a short moment to answer, then stop
                if (firstFound != 0 && System.currentTimeMillis() - firstFound > 600) break;
            }
        } catch (Exception ignored) {
        } finally {
            if (sock != null) sock.close();
        }
        return new ArrayList<>(found.values());
    }

    private static List<String> buildTargets(String lastIp) {
        Set<String> targets = new LinkedHashSet<>();
        if (lastIp != null && !lastIp.isEmpty()) targets.add(lastIp);   // try the last PC first

        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;

                    InetAddress bc = ia.getBroadcast();
                    if (bc != null) targets.add(bc.getHostAddress());

                    byte[] b = a.getAddress();
                    int self = b[3] & 0xFF;
                    String base = (b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF) + ".";
                    for (int i = 1; i <= 254; i++) {
                        if (i != self) targets.add(base + i);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        targets.add("255.255.255.255");
        return new ArrayList<>(targets);
    }
}