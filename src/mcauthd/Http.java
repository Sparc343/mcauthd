package mcauthd;

import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** All API routes. Paths are matched by their ending, so any /auth, /session ... prefix works. */
final class Http implements HttpHandler {
    private static final class Join {
        String serverId;
        long expires;
    }

    private static final class Fail {
        int count;
        long until;
    }

    private static final Pattern TEXTURE_PATH = Pattern.compile("/api/user/profile/([0-9a-fA-F-]{32,36})/(skin|cape)$");

    static final class ApiError extends RuntimeException {
        final int status;
        final String error;
        ApiError(int status, String error, String message) {
            super(message);
            this.status = status;
            this.error = error;
        }
    }

    private final Config cfg;
    private final Store store;
    private final Keys keys;
    private final String discovery;
    final Textures textures;
    private final Web web;
    final Admin admin;
    private final Map<String, Join> joins = new ConcurrentHashMap<String, Join>();
    private final Map<String, Fail> fails = new ConcurrentHashMap<String, Fail>();
    private final Gson gson = new Gson();

    Http(Config cfg, Store store, Keys keys, String discovery, Admin.Control control) {
        this.cfg = cfg;
        this.store = store;
        this.keys = keys;
        this.discovery = discovery;
        this.textures = new Textures(cfg, store);
        this.web = new Web(cfg, store, textures);
        this.admin = new Admin(cfg, store, textures, this, web, control);
    }

    static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) != -1;) {
            out.write(buf, 0, n);
            if (out.size() > max) throw new IOException("too large");
        }
        return out.toByteArray();
    }

    @Override
    public void handle(HttpExchange x) throws IOException {
        String method = x.getRequestMethod();
        String path = x.getRequestURI().getPath().replaceAll("/{2,}", "/");
        if (path.length() > 1) path = path.replaceAll("/$", "");
        int status = 200;
        String body;
        try {
            if (web.handle(x, method, path)) {
                System.out.println(method + " " + path + " (web)");
                return;
            }
            body = route(x, method, path);
            if (body == null) status = 204;
        } catch (ApiError e) {
            status = e.status;
            body = error(e.error, e.getMessage());
        } catch (JsonParseException | IllegalStateException | ClassCastException
                | UnsupportedOperationException e) {
            status = 400;
            body = error("IllegalArgumentException", "Bad request");
        } catch (Exception e) {
            e.printStackTrace();
            status = 500;
            body = error("InternalError", "Server error");
        }
        System.out.println(method + " " + path + " -> " + status);
        // Only on the bare address; elsewhere it would move the Minecraft server off its local URL
        if (path.equals("/")) {
            x.getResponseHeaders().set("X-Authlib-Injector-API-Location", cfg.baseUrl + "/authlib-injector");
        }
        if (body == null) {
            x.sendResponseHeaders(status, -1);
        } else {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
        }
        x.close();
    }

    static String error(String type, String message) {
        JsonObject o = new JsonObject();
        o.addProperty("error", type);
        o.addProperty("errorMessage", message);
        return new Gson().toJson(o);
    }

    private String route(HttpExchange x, String method, String path) throws IOException {
        boolean get = method.equals("GET");
        boolean post = method.equals("POST");

        if (get && path.endsWith("/discovery/minecraft/client")) {
            if (discovery == null) throw new ApiError(503, "Unavailable", "No discovery document");
            return discovery;
        }
        if (get && (path.equals("/") || path.equals("/authlib-injector"))) return metadata();

        if (post && path.endsWith("/authenticate")) return authenticate(body(x).getAsJsonObject());
        if (post && path.endsWith("/refresh")) return refresh(body(x).getAsJsonObject());
        if (post && path.endsWith("/validate")) {
            requireToken(str(body(x).getAsJsonObject(), "accessToken"));
            return null;
        }
        if (post && path.endsWith("/invalidate")) {
            store.revoke(str(body(x).getAsJsonObject(), "accessToken"));
            return null;
        }
        if (post && path.endsWith("/signout")) {
            JsonObject in = body(x).getAsJsonObject();
            store.revokeAll(login(str(in, "username"), str(in, "password")));
            return null;
        }

        if (post && path.endsWith("/session/minecraft/join")) return join(body(x).getAsJsonObject());
        if (get && path.endsWith("/session/minecraft/hasJoined")) return hasJoined(query(x));
        if (get && path.contains("/session/minecraft/profile/")) {
            Store.User u = store.byId(last(path));
            if (u == null) return null;
            return gson.toJson(profile(u, "false".equals(query(x).get("unsigned"))));
        }

        Matcher upload = TEXTURE_PATH.matcher(path);
        if ((method.equals("PUT") || method.equals("DELETE")) && upload.find()) {
            texture(x, method.equals("PUT"), upload.group(1), upload.group(2).equals("skin"));
            return null;
        }

        if (get && path.endsWith("/publickeys")) return publicKeys();
        if (post && path.endsWith("/player/certificates")) {
            Store.User u = bearer(x);
            if (!cfg.chatSigning) throw new ApiError(404, "Not Found", "Chat signing is off");
            return Certificates.issue(u.id, keys);
        }

        // Name and UUID lookups (used by /whitelist, /op and similar)
        if (post && (path.endsWith("/profiles/minecraft") || path.endsWith("/lookup/bulk/byname"))) {
            JsonArray out = new JsonArray();
            for (JsonElement n : body(x).getAsJsonArray()) {
                if (out.size() >= 10) break;
                Store.User u = store.byName(n.getAsString());
                if (u != null) out.add(brief(u));
            }
            return gson.toJson(out);
        }
        if (get && (path.contains("/users/profiles/minecraft/") || path.contains("/profile/lookup/name/"))) {
            return found(store.byName(last(path)));
        }
        if (get && path.contains("/profile/lookup/")) return found(store.byId(last(path)));

        // What the game client asks about the signed-in player
        if (get && path.endsWith("/minecraft/profile")) {
            JsonObject o = brief(bearer(x));
            Store.User u = bearer(x);
            o.add("skins", textures.list(u, true));
            o.add("capes", textures.list(u, false));
            return gson.toJson(o);
        }
        if (post && path.endsWith("/events")) return null; // game telemetry: discarded
        if ((get || post) && path.endsWith("/player/attributes")) {
            bearer(x);
            return "{\"privileges\":{\"onlineChat\":{\"enabled\":true},"
                 + "\"multiplayerServer\":{\"enabled\":true},"
                 + "\"multiplayerRealms\":{\"enabled\":false},"
                 + "\"telemetry\":{\"enabled\":false}},"
                 + "\"profanityFilterPreferences\":{\"profanityFilterOn\":false}}";
        }
        if (get && path.endsWith("/privacy/blocklist")) {
            bearer(x);
            return "{\"blockedProfiles\":[]}";
        }

        throw new ApiError(404, "Not Found", "No such endpoint");
    }

    private String found(Store.User u) {
        if (u == null) throw new ApiError(404, "Not Found", "Couldn't find that profile");
        return gson.toJson(brief(u));
    }

    private static String last(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private JsonElement body(HttpExchange x) throws IOException {
        try (InputStream in = x.getRequestBody()) {
            return JsonParser.parseString(new String(readAll(in, 1 << 18), StandardCharsets.UTF_8));
        }
    }

    private static Map<String, String> query(HttpExchange x) throws IOException {
        Map<String, String> out = new HashMap<String, String>();
        String q = x.getRequestURI().getRawQuery();
        if (q != null) {
            for (String part : q.split("&")) {
                int i = part.indexOf('=');
                if (i > 0) out.put(part.substring(0, i),
                        java.net.URLDecoder.decode(part.substring(i + 1), "UTF-8"));
            }
        }
        return out;
    }

    private static String str(JsonObject o, String name) {
        JsonElement e = o.get(name);
        if (e == null || e.isJsonNull()) {
            throw new ApiError(400, "IllegalArgumentException", "Missing " + name);
        }
        return e.getAsString();
    }

    private Store.Token requireToken(String access) {
        Store.Token t = store.token(access);
        if (t == null) throw new ApiError(403, "ForbiddenOperationException", "Invalid token.");
        return t;
    }

    private Store.User bearer(HttpExchange x) {
        String h = x.getRequestHeaders().getFirst("Authorization");
        Store.Token t = h != null && h.startsWith("Bearer ") ? store.token(h.substring(7)) : null;
        Store.User u = t == null ? null : store.byId(t.userId);
        if (u == null) throw new ApiError(401, "Unauthorized", "Invalid token.");
        return u;
    }

    private Store.User login(String name, String password) {
        return login(name, password, "");
    }

    /** scope separates the failed-attempt counters of different callers. */
    Store.User login(String name, String password, String scope) {
        String k = scope + name.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        Fail f = fails.get(k);
        if (f != null && f.count >= 5 && f.until > now) {
            throw new ApiError(429, "TooManyRequestsException", "Too many attempts. Wait a minute.");
        }
        Store.User u = store.checkPassword(name, password);
        if (u == null) {
            if (fails.size() > 10000) fails.clear();
            if (f == null || f.until <= now) f = new Fail();
            f.count++;
            f.until = now + 60000;
            fails.put(k, f);
            throw new ApiError(403, "ForbiddenOperationException",
                    "Invalid credentials. Invalid username or password.");
        }
        fails.remove(k);
        return u;
    }

    private JsonObject brief(Store.User u) {
        JsonObject o = new JsonObject();
        o.addProperty("id", u.id);
        o.addProperty("name", u.name);
        return o;
    }

    private String session(Store.User u, String clientToken, boolean requestUser) {
        JsonObject o = new JsonObject();
        o.addProperty("accessToken", store.issueToken(u, clientToken));
        o.addProperty("clientToken", clientToken);
        JsonArray profiles = new JsonArray();
        profiles.add(brief(u));
        o.add("availableProfiles", profiles);
        o.add("selectedProfile", brief(u));
        if (requestUser) {
            JsonObject user = new JsonObject();
            user.addProperty("id", u.id);
            user.add("properties", new JsonArray());
            o.add("user", user);
        }
        return gson.toJson(o);
    }

    private static boolean wantsUser(JsonObject in) {
        return in.has("requestUser") && in.get("requestUser").getAsBoolean();
    }

    private String authenticate(JsonObject in) {
        Store.User u = login(str(in, "username"), str(in, "password"));
        String client = in.has("clientToken") ? str(in, "clientToken")
                : UUID.randomUUID().toString().replace("-", "");
        return session(u, client, wantsUser(in));
    }

    private String refresh(JsonObject in) {
        String access = str(in, "accessToken");
        Store.Token t = requireToken(access);
        if (in.has("clientToken") && !str(in, "clientToken").equals(t.clientToken)) {
            throw new ApiError(403, "ForbiddenOperationException", "Invalid token.");
        }
        Store.User u = store.byId(t.userId);
        store.revoke(access);
        return session(u, t.clientToken, wantsUser(in));
    }

    private String join(JsonObject in) {
        Store.Token t = requireToken(str(in, "accessToken"));
        if (!t.userId.equalsIgnoreCase(str(in, "selectedProfile").replace("-", ""))) {
            throw new ApiError(403, "ForbiddenOperationException", "Invalid token.");
        }
        Join j = new Join();
        j.serverId = str(in, "serverId");
        j.expires = System.currentTimeMillis() + 30000;
        joins.put(t.userId, j);
        return null;
    }

    private String hasJoined(Map<String, String> q) {
        Store.User u = q.containsKey("username") ? store.byName(q.get("username")) : null;
        if (u == null) return null;
        Join j = joins.get(u.id);
        if (j == null || !j.serverId.equals(q.get("serverId"))
                || j.expires < System.currentTimeMillis()) return null;
        joins.remove(u.id);
        return gson.toJson(profile(u, true));
    }

    private JsonObject profile(Store.User u, boolean signed) {
        JsonObject textures = new JsonObject();
        textures.addProperty("timestamp", System.currentTimeMillis());
        textures.addProperty("profileId", u.id);
        textures.addProperty("profileName", u.name);
        textures.add("textures", this.textures.property(u));
        if (signed) textures.addProperty("signatureRequired", true);
        String value = Base64.getEncoder()
                .encodeToString(gson.toJson(textures).getBytes(StandardCharsets.UTF_8));
        JsonObject p = new JsonObject();
        p.addProperty("name", "textures");
        p.addProperty("value", value);
        if (signed) p.addProperty("signature", keys.sign(value));
        JsonArray props = new JsonArray();
        props.add(p);
        // Launchers only offer "edit skin" for the types listed here
        String uploadable = uploadable();
        if (!uploadable.isEmpty()) {
            JsonObject up = new JsonObject();
            up.addProperty("name", "uploadableTextures");
            up.addProperty("value", uploadable);
            if (signed) up.addProperty("signature", keys.sign(uploadable));
            props.add(up);
        }
        JsonObject o = brief(u);
        o.add("properties", props);
        return o;
    }

    private String uploadable() {
        boolean cape = cfg.capes && cfg.capeUpload;
        return cfg.skins ? (cape ? "skin,cape" : "skin") : (cape ? "cape" : "");
    }

    /** PUT (multipart "model" and "file") or DELETE of api/user/profile/{uuid}/{skin|cape}. */
    private void texture(HttpExchange x, boolean put, String uuid, boolean skin) throws IOException {
        Store.User u = bearer(x);
        if (!u.id.equalsIgnoreCase(uuid.replace("-", ""))) {
            throw new ApiError(403, "ForbiddenOperationException", "That is another player's profile.");
        }
        if (!Arrays.asList(uploadable().split(",")).contains(skin ? "skin" : "cape")) {
            throw new ApiError(403, "ForbiddenOperationException",
                    skin ? "Skin upload is turned off." : "Cape upload is turned off.");
        }
        if (!put) {
            if (skin) store.setSkin(u, null, false);
            else store.setCape(u, null);
            return;
        }
        try {
            Map<String, byte[]> parts = Multipart.parse(x.getRequestHeaders().getFirst("Content-Type"),
                    readAll(x.getRequestBody(), 100000));
            byte[] png = parts.get("file");
            if (png == null || png.length > 65536) throw new IllegalArgumentException("Send a PNG of at most 64 KB.");
            if (skin) {
                byte[] model = parts.get("model");
                textures.setSkin(u, png, model != null && new String(model, StandardCharsets.UTF_8).trim().equals("slim"));
            } else {
                textures.setCape(u, png);
            }
        } catch (IllegalArgumentException | IOException e) {
            throw new ApiError(400, "IllegalArgumentException", e.getMessage());
        }
    }

    private String publicKeys() {
        JsonObject key = new JsonObject();
        key.addProperty("publicKey", keys.publicBase64);
        JsonArray a = new JsonArray();
        a.add(key);
        JsonObject o = new JsonObject();
        o.add("profilePropertyKeys", a);
        o.add("playerCertificateKeys", a);
        return gson.toJson(o);
    }

    private String metadata() {
        JsonObject meta = new JsonObject();
        meta.addProperty("serverName", cfg.serverName);
        meta.addProperty("implementationName", "mcauthd");
        meta.addProperty("implementationVersion", "0.2");
        meta.addProperty("feature.non_email_login", true);
        // authlib-injector leaves chat signing off unless the server asks for it
        meta.addProperty("feature.enable_profile_key", cfg.chatSigning);
        // The launcher's Homepage and Register links, only for pages that are really there
        JsonObject links = new JsonObject();
        if (cfg.webPage && cfg.homepageLink) links.addProperty("homepage", cfg.baseUrl + "/");
        if (cfg.webPage && cfg.registerLink && (cfg.registration || cfg.adminInvites || cfg.userInvites)) {
            links.addProperty("register", cfg.baseUrl + "/register");
        }
        if (links.size() > 0) meta.add("links", links);
        JsonObject o = new JsonObject();
        o.add("meta", meta);
        JsonArray domains = new JsonArray();
        domains.add(java.net.URI.create(cfg.baseUrl).getHost());
        o.add("skinDomains", domains);
        o.addProperty("signaturePublickey", "-----BEGIN PUBLIC KEY-----\n" + keys.publicBase64
                .replaceAll("(.{64})", "$1\n").replaceAll("\n$", "") + "\n-----END PUBLIC KEY-----\n");
        return gson.toJson(o);
    }
}
