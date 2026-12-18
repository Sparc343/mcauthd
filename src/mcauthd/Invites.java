package mcauthd;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.URI;

/**
 * Who may make invites and which ones still work. Administrators and ordinary players have
 * separate switches; turning one off also stops that group's unused invites until it is on again.
 */
final class Invites {
    static boolean allowed(Config cfg, Store.User u) {
        return !u.disabled && (u.admin ? cfg.adminInvites : cfg.userInvites);
    }

    private static boolean makerAllowed(Config cfg, Store store, Store.Invite i) {
        if (i.by.equals(Store.CONSOLE)) return cfg.adminInvites;
        Store.User u = store.byId(i.by);
        return u != null && allowed(cfg, u);
    }

    static boolean usable(Config cfg, Store store, Store.Invite i) {
        return i != null && i.open() && makerAllowed(cfg, store, i);
    }

    static boolean anyUsable(Config cfg, Store store) {
        for (Store.Invite i : store.invites()) if (usable(cfg, store, i)) return true;
        return false;
    }

    /**
     * maker is null for the server console. Only administrators and the console choose how long
     * an invite lasts; what an ordinary player asks for is ignored.
     */
    static Store.Invite create(Config cfg, Store store, Store.User maker, String minutes) {
        if (maker == null ? !cfg.adminInvites : !allowed(cfg, maker)) {
            throw new SecurityException("Making invites is turned off.");
        }
        if (maker != null && !maker.admin) minutes = String.valueOf(cfg.userInviteMinutes);
        if (!minutes.matches("[0-9]{1,7}")) {
            throw new IllegalArgumentException("Minutes must be 0 (never expires) to 9999999.");
        }
        if (maker != null && !maker.admin && cfg.userInviteLimit > 0) {
            int waiting = 0;
            for (Store.Invite i : store.invites()) if (i.by.equals(maker.id) && i.open()) waiting++;
            if (waiting >= cfg.userInviteLimit) {
                throw new SecurityException("You already have " + waiting + " unused invites. Revoke one first.");
            }
        }
        long m = Long.parseLong(minutes);
        return store.createInvite(maker == null ? Store.CONSOLE : maker.id,
                m == 0 ? 0 : System.currentTimeMillis() + m * 60000L);
    }

    /** owner limits it to that player's own invites; null means any. */
    static void revoke(Store store, Store.User owner, String code) {
        Store.Invite i = store.invite(code);
        if (i == null || (owner != null && !i.by.equals(owner.id))) {
            throw new IllegalArgumentException("No such invite.");
        }
        store.removeInvite(code);
    }

    /** Newest first. */
    static JsonArray list(Config cfg, Store store, Store.User owner) {
        JsonArray out = new JsonArray();
        java.util.List<Store.Invite> all = store.invites();
        java.util.Collections.reverse(all);
        for (Store.Invite i : all) {
            if (owner != null && !i.by.equals(owner.id)) continue;
            Store.User maker = store.byId(i.by);
            JsonObject o = new JsonObject();
            o.addProperty("code", i.code);
            o.addProperty("by", maker != null ? maker.name : "console");
            o.addProperty("expires", i.expires);
            o.addProperty("usedBy", i.usedBy);
            o.addProperty("status", i.usedBy != null ? "used" : !i.open() ? "expired"
                    : makerAllowed(cfg, store, i) ? "available" : "off");
            out.add(o);
        }
        return out;
    }

    /** base-url if other machines could use it, else "" and the page builds links from its own address. */
    static String publicBase(Config cfg) {
        try {
            String host = URI.create(cfg.baseUrl).getHost();
            boolean local = host == null || host.equals("localhost") || host.startsWith("127.")
                    || host.equals("[::1]") || host.equals("0.0.0.0");
            return local ? "" : cfg.baseUrl;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
