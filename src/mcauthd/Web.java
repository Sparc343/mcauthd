package mcauthd;

import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** The account web page, its small API, and texture downloads. */
final class Web {
    private final Config cfg;
    private final Store store;
    private final Textures textures;
    private final Map<String, List<Long>> signups = new HashMap<String, List<Long>>();

    Web(Config cfg, Store store, Textures textures) {
        this.cfg = cfg;
        this.store = store;
        this.textures = textures;
    }

    /** Files both websites use: skins, style sheet, font and preview scripts. */
    boolean asset(HttpExchange x, String method, String path) throws IOException {
        if (method.equals("GET") && path.startsWith("/texture/")) {
            byte[] png = textures.read(path.substring(9));
            send(x, png == null ? 404 : 200, "image/png", png == null ? new byte[0] : png);
            return true;
        }
        // Style sheet and font, shared by the player page and the admin page
        if (method.equals("GET") && (path.equals("/style.css") || path.equals("/font.woff2"))) {
            try (InputStream in = Web.class.getResourceAsStream("/web" + path)) {
                send(x, 200, path.endsWith(".css") ? "text/css; charset=utf-8" : "font/woff2", Http.readAll(in, 1 << 20));
            }
            return true;
        }
        if (method.equals("GET") && (path.equals("/preview.js") || path.equals("/invites.js")
                || (path.equals("/skinview3d.js") && cfg.skinPreview))) {
            try (InputStream in = Web.class.getResourceAsStream("/web" + path)) {
                send(x, 200, "text/javascript; charset=utf-8", Http.readAll(in, 1 << 20));
            }
            return true;
        }
        return false;
    }

    boolean handle(HttpExchange x, String method, String path) throws IOException {
        if (asset(x, method, path)) return true;
        String accept = x.getRequestHeaders().getFirst("Accept");
        boolean browser = accept != null && accept.contains("text/html");
        boolean register = path.equals("/register");
        // Fully closed: no register page at all. Invite-only: a link may still explain why it failed
        if (register && method.equals("GET") && cfg.webPage && !cfg.registration
                && ((!cfg.adminInvites && !cfg.userInvites)
                    || (x.getRequestURI().getQuery() == null && !Invites.anyUsable(cfg, store)))) {
            x.getResponseHeaders().set("Location", "web");
            send(x, 302, "text/plain", new byte[0]);
            return true;
        }
        if (method.equals("GET") && cfg.webPage
                && (register || path.equals("/web") || (path.equals("/") && browser))) {
            x.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self'; img-src *");
            x.getResponseHeaders().set("X-Frame-Options", "DENY");
            try (InputStream in = Web.class.getResourceAsStream(register ? "/web/register.html" : "/web/index.html")) {
                send(x, 200, "text/html; charset=utf-8", Http.readAll(in, 1 << 20));
            }
            return true;
        }
        if (!cfg.webPage || !path.startsWith("/web/api/")) return false;

        int status = 200;
        JsonObject out;
        try {
            out = api(x, method, path.substring(9));
        } catch (IllegalArgumentException e) {
            status = 400;
            out = message(e.getMessage());
        } catch (SecurityException e) {
            status = 403;
            out = message(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            status = 500;
            out = message("Server error");
        }
        send(x, status, "application/json; charset=utf-8",
                new Gson().toJson(out).getBytes(StandardCharsets.UTF_8));
        return true;
    }

    static void send(HttpExchange x, int status, String type, byte[] body) throws IOException {
        x.getResponseHeaders().set("Content-Type", type);
        x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        x.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) x.getResponseBody().write(body);
        x.close();
    }

    static JsonObject message(String text) {
        JsonObject o = new JsonObject();
        o.addProperty("errorMessage", text);
        return o;
    }

    private JsonObject api(HttpExchange x, String method, String action) throws IOException {
        if (method.equals("GET") && action.equals("info")) {
            JsonObject o = new JsonObject();
            o.addProperty("skins", cfg.skins);
            o.addProperty("capes", cfg.capes);
            o.addProperty("capeUpload", cfg.capeUpload);
            o.addProperty("registration", cfg.registration);
            o.addProperty("invite", !cfg.inviteCode.isEmpty());
            o.addProperty("apiUrl", cfg.baseUrl + "/authlib-injector");
            o.addProperty("invites", Invites.anyUsable(cfg, store));
            String query = x.getRequestURI().getQuery();
            if (query != null && query.startsWith("invite=")) {
                o.addProperty("inviteValid", Invites.usable(cfg, store, store.invite(query.substring(7))));
            }
            return o;
        }
        JsonObject in = new JsonObject();
        if (method.equals("POST")) {
            // Requiring JSON stops other websites from posting here with a plain form
            String type = x.getRequestHeaders().getFirst("Content-Type");
            if (type == null || !type.startsWith("application/json")) throw new IllegalArgumentException("Send JSON.");
            String text = new String(Http.readAll(x.getRequestBody(), 1 << 18), StandardCharsets.UTF_8);
            in = JsonParser.parseString(text).getAsJsonObject();
        }
        if (method.equals("POST") && action.equals("register")) return register(x, in);

        String h = x.getRequestHeaders().getFirst("Authorization");
        Store.Token t = h != null && h.startsWith("Bearer ") ? store.token(h.substring(7)) : null;
        Store.User u = t == null ? null : store.byId(t.userId);
        if (u == null) throw new SecurityException("Please sign in again.");

        if (method.equals("GET") && action.equals("me")) {
            JsonObject o = new JsonObject();
            o.addProperty("name", u.name);
            o.addProperty("id", u.id);
            o.add("textures", textures.property(u));
            return o;
        }
        if (method.equals("GET") && action.equals("invites")) {
            JsonObject o = new JsonObject();
            o.addProperty("allowed", Invites.allowed(cfg, u));
            o.addProperty("linkBase", Invites.publicBase(cfg));
            o.addProperty("chooseTime", u.admin);
            o.addProperty("minutes", cfg.userInviteMinutes);
            o.add("list", Invites.list(cfg, store, u));
            return o;
        }
        if (!method.equals("POST")) throw new IllegalArgumentException("Unknown request.");
        if (action.equals("invite-create")) {
            Store.Invite i = Invites.create(cfg, store, u, text(in, "minutes"));
            System.out.println("Invite made by " + u.name);
            JsonObject o = message("Invite made.");
            o.addProperty("code", i.code);
            return o;
        }
        if (action.equals("invite-revoke")) {
            Invites.revoke(store, u, text(in, "code"));
            return message("Invite removed.");
        }
        if (action.equals("skin")) {
            textures.setSkin(u, png(in), in.has("slim") && in.get("slim").getAsBoolean());
            return message("Skin saved.");
        }
        if (action.equals("skin-remove")) {
            store.setSkin(u, null, false);
            return message("Skin removed.");
        }
        if (action.equals("cape") || action.equals("cape-remove")) {
            if (!cfg.capeUpload) throw new SecurityException("Capes are set by the server owner.");
            if (action.equals("cape")) textures.setCape(u, png(in));
            else store.setCape(u, null);
            return message("Cape updated.");
        }
        if (action.equals("password")) {
            if (store.checkPassword(u.name, text(in, "old")) == null) {
                pause();
                throw new SecurityException("Current password is wrong.");
            }
            String result = store.setPassword(u.name, text(in, "new"));
            if (!result.equals("Password changed.")) throw new IllegalArgumentException(result);
            return message("Password changed. Sign in again.");
        }
        throw new IllegalArgumentException("Unknown request.");
    }

    private JsonObject register(HttpExchange x, JsonObject in) {
        String code = text(in, "invite").trim();
        boolean invited = !code.isEmpty() && Invites.usable(cfg, store, store.invite(code));
        if (!invited && !cfg.registration && (code.isEmpty() || (!cfg.adminInvites && !cfg.userInvites))) {
            throw new SecurityException("Registration is closed.");
        }
        String ip = x.getRemoteAddress().getAddress().getHostAddress();
        long now = System.currentTimeMillis();
        synchronized (signups) {
            List<Long> recent = signups.get(ip);
            if (recent == null) signups.put(ip, recent = new ArrayList<Long>());
            for (Iterator<Long> i = recent.iterator(); i.hasNext();) if (i.next() < now - 3600000) i.remove();
            if (recent.size() >= 10) throw new SecurityException("Too many tries. Wait an hour.");
            recent.add(now);
        }
        // A personal invite works on its own; otherwise open registration and its shared code apply
        if (!invited && (!cfg.registration || (!cfg.inviteCode.isEmpty() && !cfg.inviteCode.equals(code)))) {
            pause();
            throw new SecurityException("That invite code is wrong, used or expired.");
        }
        String result = invited
                ? store.addInvitedUser(text(in, "username"), text(in, "password"), code)
                : store.addUser(text(in, "username"), text(in, "password"));
        if (!result.startsWith("Added ")) throw new IllegalArgumentException(result);
        System.out.println("Web registration: " + result);
        return message("Account created. You can sign in now.");
    }

    private static void pause() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String text(JsonObject in, String name) {
        JsonElement e = in.get(name);
        return e == null || e.isJsonNull() ? "" : e.getAsString();
    }

    private static byte[] png(JsonObject in) {
        return Base64.getDecoder().decode(text(in, "png"));
    }
}
