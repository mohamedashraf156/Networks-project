package chat;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.Path;
import java.util.Collections;

/**
 * Entry point.
 *
 *   java -cp out chat.Main [httpPort] [wsPort] [--no-persist]
 *
 * Defaults: HTTP on 8080 (web page + protocol A), WebSocket on 8081 (protocol B).
 */

public class Main {
    public static void main(String[] args) throws Exception {
        int httpPort = 8080, wsPort = 8081;
        boolean persist = true;
        int n = 0;
        try {
            for (String a : args) {
                if (a.equals("--no-persist")) persist = false;
                else if (n++ == 0) httpPort = Integer.parseInt(a);
                else wsPort = Integer.parseInt(a);
            }
        } catch (NumberFormatException e) {
            System.out.println("Ports must be numbers, e.g. run.bat 8080 8081");
            return;
        }

        new ChatServer(httpPort, wsPort, Path.of("data"), Path.of("client"), persist).start();

        System.out.println("Chat server is running (persistence " + (persist ? "ON" : "OFF") + ").");
        System.out.println("Open one of these on every phone connected to the same Wi-Fi:");
 // List this laptop's IPv4 addresses so the team knows what to type on the phones.
        for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!nic.isUp() || nic.isLoopback()) continue;
            for (InetAddress addr : Collections.list(nic.getInetAddresses())) {
                if (addr instanceof Inet4Address)
                    System.out.println("   http://" + addr.getHostAddress() + ":" + httpPort
                            + "      (" + nic.getDisplayName() + ")");
            }
        }
        System.out.println("On this laptop:  http://localhost:" + httpPort);
        System.out.println("Live metrics:    http://localhost:" + httpPort + "/dashboard.html");
        System.out.println("Press Ctrl+C to stop.");
    }
}
