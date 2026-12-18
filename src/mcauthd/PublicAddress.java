package mcauthd;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;

/**
 * Skin and cape links carry one address (base-url) and every player gets the same link, so that
 * address has to work over IPv4 and IPv6. This says whether it does.
 */
final class PublicAddress {
    private static boolean[] families(String host) throws IOException {
        boolean v4 = false, v6 = false;
        for (InetAddress a : InetAddress.getAllByName(host)) {
            // Loopback and link-local answers are no use to another computer
            if (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress()) continue;
            v4 |= a instanceof Inet4Address;
            v6 |= a instanceof Inet6Address;
        }
        return new boolean[] {v4, v6};
    }

    static String describe(Config cfg) {
        try {
            String host = URI.create(cfg.baseUrl).getHost();
            boolean[] f = families(host);
            if (f[0] && f[1]) return "Public address " + host + " has both IPv4 and IPv6 (as looked up on this computer).";
            String problem;
            if (!f[0] && !f[1]) {
                problem = "Public address " + host + " only works on this computer: others will not see skins or capes.";
            } else {
                problem = "Public address " + host + " is " + (f[0] ? "IPv4" : "IPv6") + " only: players using only "
                        + (f[0] ? "IPv6" : "IPv4") + " will not see skins or capes.";
            }
            return problem + " Use a host name that has both kinds of address." + suggestion(cfg);
        } catch (IOException | RuntimeException e) {
            return "Public address " + cfg.baseUrl + " could not be looked up: " + e.getMessage();
        }
    }

    /** This computer's own name, offered only if it really resolves to both. */
    private static String suggestion(Config cfg) {
        try {
            String name = InetAddress.getLocalHost().getHostName();
            boolean[] f = families(name);
            if (f[0] && f[1]) {
                return " On a home network, try http://" + name + ":" + cfg.port + " (this computer's name).";
            }
        } catch (IOException ignored) {
        }
        return "";
    }

    private static boolean answers(String address, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(address, port), 1000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Tries both loopback addresses, when listening on every network card. */
    static String listening(Config cfg) {
        if (!cfg.bind.equals("0.0.0.0") && !cfg.bind.equals("::")) return null;
        boolean v4 = answers("127.0.0.1", cfg.port), v6 = answers("::1", cfg.port);
        return "Checked on this computer: IPv4 " + (v4 ? "works" : "does not work")
                + ", IPv6 " + (v6 ? "works" : "does not work") + ".";
    }
}
