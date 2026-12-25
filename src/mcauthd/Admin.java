package mcauthd;

import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.io.*;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** The administrator page and its API. */
final class Admin {
    interface Control {
        void restart(byte[] previousSettings);
        void stop();
        McServer mc();
        Backups backups();
        /** Runs one mcauthd console command; its output goes to the log. */
        void command(String line);
    }

    private static final class Session {
        String userId;
        String passwordHash; // a changed password ends the session
        long expires;
    }

    /** Static so that sessions survive a restart from the page. */
    private static final Map<String, Session> sessions = new ConcurrentHashMap<String, Session>();
    private static final long IDLE_MS = 60 * 60 * 1000;

    /** One-time download links: a plain link cannot carry the sign-in header. */
    private static final Map<String, String> tickets = new ConcurrentHashMap<String, String>();

    private static final String[] SWITCHES = {"skins", "default-skin", "capes", "cape-upload", "web-page",
        "registration", "admin-invites", "user-invites", "chat-signing", "skin-preview-3d", "admin-page",
        "backup-download", "log-files", "launcher-homepage-link", "launcher-register-link"};
    private static final String[] TEXTS = {"server-name", "user-invite-limit", "user-invite-minutes", "invite-code", "bind", "port", "base-url", "admin-bind", "admin-port",
        "discovery-source", "backup-dir"};
    private static final List<String> NEEDS_RESTART = Arrays.asList("bind", "port", "base-url",
            "admin-page", "admin-port", "admin-bind", "discovery-source", "data-dir");

    private final Config cfg;
    private final Store store;
    private final Textures textures;
    private final Http http;
    private final Control control;
    private final Web web;

    Admin(Config cfg, Store store, Textures textures, Http http, Web web, Control control) {
        this.web = web;
        this.cfg = cfg;
        this.store = store;
        this.textures = textures;
        this.http = http;
        this.control = control;
    }

    /** Everything on the administrator port. */
    void serve(HttpExchange x) throws IOException {
        String method = x.getRequestMethod();
        String path = x.getRequestURI().getPath();
        int status = 200;
        JsonElement out;
        try {
            if (method.equals("GET") && (path.equals("/") || path.equals("/admin"))) {
                x.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; "
                        + "script-src 'self' 'unsafe-inline'; style-src 'self'; img-src * data:");
                x.getResponseHeaders().set("X-Frame-Options", "DENY");
                try (InputStream in = Admin.class.getResourceAsStream("/web/admin.html")) {
                    Web.send(x, 200, "text/html; charset=utf-8", Http.readAll(in, 1 << 20));
                }
                return;
            } else if (method.equals("GET") && path.startsWith("/admin/download/")) {
                download(x, path.substring("/admin/download/".length()));
                return;
            } else if (path.startsWith("/admin/api/")) {
                out = api(x, method, path.substring("/admin/api/".length()));
            } else if (web.asset(x, method, path)) {
                return;
            } else {
                status = 404;
                out = Web.message("Not found");
            }
        } catch (Http.ApiError e) {
            status = e.status;
            out = Web.message(e.getMessage());
        } catch (IllegalArgumentException | IllegalStateException | JsonParseException
                | StringIndexOutOfBoundsException e) {
            status = 400;
            out = Web.message(e.getMessage());
        } catch (SecurityException e) {
            status = 401;
            out = Web.message(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            status = 500;
            out = Web.message("Server error: " + e.getMessage());
        }
        x.getResponseHeaders().set("Cache-Control", "no-store");
        Web.send(x, status, "application/json; charset=utf-8",
                new Gson().toJson(out).getBytes(StandardCharsets.UTF_8));
    }

    private JsonElement api(HttpExchange x, String method, String action) throws IOException {
        boolean post = method.equals("POST");
        JsonObject in = new JsonObject();
        if (post) {
            String type = x.getRequestHeaders().getFirst("Content-Type");
            if (type == null || !type.startsWith("application/json")) {
                throw new IllegalArgumentException("Send JSON.");
            }
            in = JsonParser.parseString(new String(Http.readAll(x.getRequestBody(), 1 << 20),
                    StandardCharsets.UTF_8)).getAsJsonObject();
        }
        if (post && action.equals("login")) {
            String from = x.getRemoteAddress().getAddress().getHostAddress();
            return login(text(in, "username"), text(in, "password"), from);
        }

        String h = x.getRequestHeaders().getFirst("Authorization");
        String key = h != null && h.startsWith("Bearer ") ? h.substring(7) : "";
        Session s = sessions.get(key);
        Store.User me = s == null ? null : store.byId(s.userId);
        if (me == null || !me.admin || me.disabled || !me.hash.equals(s.passwordHash)
                || s.expires < System.currentTimeMillis()) {
            sessions.remove(key);
            throw new SecurityException("Please sign in again.");
        }
        // Background log refreshes do not keep an unattended page signed in
        if (!action.equals("log") && !((action.equals("mc") || action.equals("backups")) && !post)) s.expires = System.currentTimeMillis() + IDLE_MS;

        if (post && action.equals("logout")) {
            sessions.remove(key);
            return Web.message("Signed out.");
        }
        if (!post && action.equals("users")) return users(me);
        if (!post && action.equals("settings")) return settings();
        if (!post && action.equals("invites")) {
            JsonObject o = new JsonObject();
            o.addProperty("allowed", cfg.adminInvites);
            o.addProperty("webPage", cfg.webPage);
            o.addProperty("linkBase", Invites.publicBase(cfg));
            o.addProperty("port", cfg.port);
            o.add("list", Invites.list(cfg, store, null));
            return o;
        }
        if (!post && action.equals("log")) {
            JsonArray a = new JsonArray();
            for (String line : Log.recent()) a.add(line);
            return a;
        }
        if (!post && action.equals("discovery")) {
            Path f = cfg.dataDir.resolve("discovery.json");
            JsonObject o = new JsonObject();
            o.addProperty("text", Files.exists(f)
                    ? new String(Files.readAllBytes(f), StandardCharsets.UTF_8) : "");
            return o;
        }
        if (!post && action.equals("mc")) return mcState();
        if (!post && action.equals("backups")) return backupState();
        if (!post && action.equals("site")) {
            JsonObject o = new JsonObject();
            o.addProperty("port", cfg.port);
            o.addProperty("webPage", cfg.webPage);
            return o;
        }
        if (!post) throw new IllegalArgumentException("Unknown request.");

        if (!action.equals("console")) { // the console logs its own line, with who typed it
            System.out.println("Admin " + me.name + ": " + action + " " + text(in, "name"));
        }
        if (action.equals("mc")) {
            String op = text(in, "op");
            if (!Arrays.asList("start", "stop", "restart", "kill").contains(op)) {
                throw new IllegalArgumentException("Unknown action.");
            }
            return Web.message(control.mc().console(op));
        }
        if (action.equals("mc-command")) return Web.message(control.mc().command(text(in, "line")));
        if (action.equals("mc-settings")) return saveMcSettings(in);
        if (action.equals("backup-create")) {
            control.backups().start(chosen(in));
            return Web.message("Backup started.");
        }
        if (action.equals("backup-delete")) {
            control.backups().delete(text(in, "name"));
            return Web.message("Backup deleted.");
        }
        if (action.equals("backup-restore")) {
            control.backups().restore(text(in, "name"), chosen(in), flag(in, "backupFirst"),
                    !cfg.mcWebSettings, control);
            return Web.message("Restore started.");
        }
        if (action.equals("backup-link")) return downloadLink(text(in, "name"));
        if (action.equals("console")) return console(me.name, text(in, "line"));
        if (action.equals("invite-create")) {
            try {
                JsonObject o = Web.message("Invite made.");
                o.addProperty("code", Invites.create(cfg, store, me, text(in, "minutes")).code);
                return o;
            } catch (SecurityException e) {
                throw new IllegalArgumentException(e.getMessage());
            }
        }
        if (action.equals("invite-revoke")) {
            Invites.revoke(store, null, text(in, "code"));
            return Web.message("Invite removed.");
        }
        if (action.equals("config-file")) return readServerFile(cfg.file);
        if (action.equals("config-file-save")) return saveConfigFile(in.get("content").getAsString());
        if (action.equals("mc-file")) return readServerFile(mcFile(text(in, "name")));
        if (action.equals("mc-file-save")) {
            return saveServerFile(mcFile(text(in, "name")), in.get("content").getAsString());
        }
        if (action.equals("user-add")) {
            String result = store.addUser(text(in, "name"), text(in, "password"));
            if (!result.startsWith("Added ")) throw new IllegalArgumentException(result);
            return Web.message(result);
        }
        if (action.equals("user")) return user(me, in);
        if (action.equals("settings")) return saveSettings(in);
        if (action.equals("discovery")) {
            String doc = text(in, "text");
            if (!JsonParser.parseString(doc).isJsonObject()) throw new IllegalArgumentException("Not a JSON object.");
            Files.write(cfg.dataDir.resolve("discovery.json"), doc.getBytes(StandardCharsets.UTF_8));
            control.restart(null);
            return Web.message("Saved. Restarting...");
        }
        if (action.equals("restart")) {
            control.restart(null);
            return Web.message("Restarting...");
        }
        if (action.equals("stop")) {
            control.stop();
            return Web.message("Server stopped. Start it again on the server machine.");
        }
        throw new IllegalArgumentException("Unknown request.");
    }

    private JsonElement login(String name, String password, String from) {
        // Counted per caller, so failed game logins cannot lock the administrator out
        Store.User u = http.login(name, password, "admin " + from + " ");
        if (!u.admin) throw new SecurityException("That account is not an administrator.");
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        Session s = new Session();
        s.userId = u.id;
        s.passwordHash = u.hash;
        s.expires = System.currentTimeMillis() + IDLE_MS;
        sessions.put(key, s);
        System.out.println("Admin " + u.name + " signed in");
        JsonObject o = new JsonObject();
        o.addProperty("token", key);
        return o;
    }

    private JsonElement users(Store.User me) {
        JsonArray a = new JsonArray();
        for (Store.User u : store.all()) {
            JsonObject o = new JsonObject();
            o.addProperty("name", u.name);
            o.addProperty("id", u.id);
            o.addProperty("admin", u.admin);
            o.addProperty("disabled", u.disabled);
            o.addProperty("slim", u.slim);
            o.addProperty("self", u.id.equals(me.id));
            String skin = textures.skinOf(u);
            o.addProperty("skin", skin == null ? null : "texture/" + skin);
            o.addProperty("cape", u.cape == null ? null : "texture/" + u.cape);
            a.add(o);
        }
        return a;
    }

    private JsonElement user(Store.User me, JsonObject in) throws IOException {
        Store.User u = store.byName(text(in, "name"));
        if (u == null) throw new IllegalArgumentException("No such account.");
        String op = text(in, "op");
        boolean self = u.id.equals(me.id);
        if (self && (op.equals("delete") || op.equals("disable") || op.equals("unadmin"))) {
            throw new IllegalArgumentException("You can't do that to your own account.");
        }
        String result = "Done.";
        if (op.equals("delete")) result = store.deleteUser(u.name);
        else if (op.equals("disable")) store.setDisabled(u, true);
        else if (op.equals("enable")) store.setDisabled(u, false);
        else if (op.equals("admin")) store.setAdmin(u, true);
        else if (op.equals("unadmin")) store.setAdmin(u, false);
        else if (op.equals("signout")) store.revokeAll(u);
        else if (op.equals("rename")) {
            result = store.rename(u, text(in, "value"));
            if (!result.equals("Renamed.")) throw new IllegalArgumentException(result);
        } else if (op.equals("password")) {
            result = store.setPassword(u.name, text(in, "value"));
            if (!result.equals("Password changed.")) throw new IllegalArgumentException(result);
        } else if (op.equals("skin")) {
            textures.setSkin(u, Base64.getDecoder().decode(text(in, "value")),
                    in.has("slim") && in.get("slim").getAsBoolean());
        } else if (op.equals("cape")) textures.setCape(u, Base64.getDecoder().decode(text(in, "value")));
        else if (op.equals("unskin")) store.setSkin(u, null, false);
        else if (op.equals("uncape")) store.setCape(u, null);
        else throw new IllegalArgumentException("Unknown action.");
        return Web.message(result);
    }

    private Properties properties() throws IOException {
        return Config.read(cfg.file);
    }

    private static final String[] MC_TEXTS = {"mc-dir", "mc-jar", "mc-java", "mc-memory", "mc-java-args",
        "mc-args", "mc-injector", "mc-auth-url"};

    private JsonElement mcState() throws IOException {
        Properties p = properties();
        JsonObject o = new JsonObject();
        o.addProperty("status", control.mc().status());
        JsonArray log = new JsonArray();
        for (String line : control.mc().recent()) log.add(line);
        o.add("log", log);
        JsonObject texts = new JsonObject();
        for (String k : MC_TEXTS) texts.addProperty(k, p.getProperty(k, "").trim());
        o.add("texts", texts);
        o.addProperty("autostart", cfg.mcAutostart);
        o.addProperty("editable", cfg.mcWebSettings);
        o.addProperty("bundled", McServer.BUNDLED);
        return o;
    }

    private static final String NEW_EULA = "# Setting eula=true means you agree to the Minecraft EULA: "
            + "https://aka.ms/MinecraftEULA\neula=false\n";

    /** Only these two files can be read or written from the website. */
    private Path mcFile(String name) {
        if (!name.equals("eula.txt") && !name.equals("server.properties")) {
            throw new IllegalArgumentException("That file cannot be edited here.");
        }
        return cfg.file.getParent().resolve(cfg.mcDir).resolve(name);
    }

    /** server.properties from older servers may not be UTF-8. */
    private static Charset charsetOf(byte[] b) {
        try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b));
            return StandardCharsets.UTF_8;
        } catch (CharacterCodingException e) {
            return StandardCharsets.ISO_8859_1;
        }
    }

    private JsonElement readServerFile(Path f) throws IOException {
        boolean exists = Files.isRegularFile(f);
        String content = "";
        if (exists) {
            byte[] b = Files.readAllBytes(f);
            content = new String(b, charsetOf(b));
        } else if (f.getFileName().toString().equals("eula.txt")) {
            content = NEW_EULA;
        }
        JsonObject o = new JsonObject();
        o.addProperty("content", content);
        o.addProperty("exists", exists);
        o.addProperty("path", f.toString());
        return o;
    }

    private JsonElement console(String admin, String line) {
        line = line.replaceAll("[\r\n]", " ").trim();
        if (line.equalsIgnoreCase("stop")) {
            System.out.println(admin + "> stop");
            control.stop(); // later, so this request still gets its answer
            return Web.message("Server stopped. Start it again on the server machine.");
        }
        if (line.toLowerCase(Locale.ROOT).split("\\s+")[0].equals("restore")) {
            throw new IllegalArgumentException("Restore from the Backups tab, or type it on the server machine.");
        }
        // Passwords stay out of the log
        System.out.println(admin + "> " + line.replaceAll("(?i)^(adduser|passwd)(\\s+\\S+)\\s+.*", "$1$2 ****"));
        control.command(line);
        return Web.message("");
    }

    private static List<String> chosen(JsonObject in) {
        List<String> out = new ArrayList<String>();
        for (String p : Backups.PARTS) if (flag(in, p)) out.add(p);
        return out;
    }

    private static boolean flag(JsonObject in, String name) {
        JsonElement e = in.get(name);
        return e != null && !e.isJsonNull() && e.getAsBoolean();
    }

    private JsonElement backupState() throws IOException {
        Backups b = control.backups();
        JsonObject o = new JsonObject();
        o.addProperty("busy", b.busy());
        o.addProperty("last", b.last());
        o.addProperty("lastOk", b.lastOk());
        o.addProperty("folder", b.folder().toString());
        o.addProperty("download", cfg.backupDownload);
        o.addProperty("mcRunning", control.mc().running());
        o.add("list", b.list());
        return o;
    }

    private void checkDownload(String name) {
        Set<String> parts = Backups.partsOf(name);
        if (!cfg.backupDownload && (parts.contains("accounts") || parts.contains("settings"))) {
            throw new IllegalArgumentException("Downloading accounts or settings is turned off.");
        }
    }

    private JsonElement downloadLink(String name) {
        checkDownload(name);
        control.backups().file(name);
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        tickets.put(ticket, (System.currentTimeMillis() + 60000) + " " + name);
        JsonObject o = new JsonObject();
        o.addProperty("url", "admin/download/" + ticket);
        return o;
    }

    private void download(HttpExchange x, String ticket) throws IOException {
        String t = tickets.remove(ticket);
        String[] a = t == null ? null : t.split(" ", 2);
        if (a == null || Long.parseLong(a[0]) < System.currentTimeMillis()) {
            throw new IllegalArgumentException("That download link has expired.");
        }
        checkDownload(a[1]);
        Path f = control.backups().file(a[1]);
        x.getResponseHeaders().set("Content-Type", "application/zip");
        x.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + a[1] + "\"");
        x.getResponseHeaders().set("Cache-Control", "no-store");
        x.sendResponseHeaders(200, Files.size(f));
        Files.copy(f, x.getResponseBody());
        x.close();
    }

    private JsonElement saveServerFile(Path f, String content) throws IOException {
        writeText(f, content);
        return Web.message("Saved " + f.getFileName() + ". Restart the Minecraft server to apply it.");
    }

    /**
     * The whole of mcauthd.properties. It gets the same checks as the Settings tab, and while
     * mc-web-settings is off the mc- lines cannot be changed, or this editor would undo that lock.
     */
    private JsonElement saveConfigFile(String content) throws IOException {
        if (content.trim().isEmpty()) throw new IllegalArgumentException("The file cannot be empty.");
        Properties before = properties();
        Properties after = Config.parse(content);
        if (!cfg.mcWebSettings) {
            Set<String> keys = new TreeSet<String>(before.stringPropertyNames());
            keys.addAll(after.stringPropertyNames());
            for (String k : keys) {
                if (k.startsWith("mc-") && changed(before, after, k)) {
                    throw new IllegalArgumentException("Not saved: " + k + " can only be changed in the file "
                            + "itself, unless mc-web-settings=true is set there.");
                }
            }
        }
        for (String k : TEXTS) {
            if (after.containsKey(k) && changed(before, after, k)) check(k, after.getProperty(k).trim());
        }
        String port = after.getProperty("port", "80").trim();
        String adminPort = after.getProperty("admin-port", "25585").trim();
        check("port", port);
        check("admin-port", adminPort);
        if (Integer.parseInt(port) == Integer.parseInt(adminPort)) {
            throw new IllegalArgumentException("The two websites need different ports.");
        }
        boolean restart = false;
        for (String k : NEEDS_RESTART) restart |= changed(before, after, k);
        byte[] old = Files.readAllBytes(cfg.file);
        writeText(cfg.file, content);
        try {
            cfg.reload();
        } catch (RuntimeException e) {
            Files.write(cfg.file, old);
            cfg.reload();
            throw new IllegalArgumentException("Not saved: " + e.getMessage());
        }
        if (!restart) return Web.message("Saved and applied.");
        control.restart(old);
        JsonObject o = Web.message("Saved. Restarting; if the address changed, open the new one.");
        o.addProperty("restart", true);
        return o;
    }

    private static boolean changed(Properties before, Properties after, String key) {
        return !before.getProperty(key, "").trim().equals(after.getProperty(key, "").trim());
    }

    private void writeText(Path f, String content) throws IOException {
        Files.createDirectories(f.getParent());
        Charset charset = StandardCharsets.UTF_8;
        content = content.replace("\r\n", "\n");
        if (Files.isRegularFile(f)) {
            byte[] old = Files.readAllBytes(f);
            charset = charsetOf(old);
            // Browsers send plain newlines; keep Windows line endings where the file had them
            if (new String(old, charset).contains("\r\n")) content = content.replace("\n", "\r\n");
        }
        if (!charset.newEncoder().canEncode(content)) charset = StandardCharsets.UTF_8;
        Files.write(f, content.getBytes(charset));
        System.out.println("Administrator website saved " + f);
    }

    private JsonElement saveMcSettings(JsonObject in) throws IOException {
        if (!cfg.mcWebSettings) {
            throw new IllegalArgumentException("Set mc-web-settings=true in the settings file to edit these here.");
        }
        Map<String, String> changes = new LinkedHashMap<String, String>();
        for (String k : MC_TEXTS) {
            if (!in.has(k)) continue;
            String v = in.get(k).getAsString().trim();
            if (v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) {
                throw new IllegalArgumentException(k + " has characters that are not allowed.");
            }
            changes.put(k, v);
        }
        if (in.has("mc-autostart")) changes.put("mc-autostart", String.valueOf(in.get("mc-autostart").getAsBoolean()));
        write(changes);
        cfg.reload();
        return Web.message("Saved. Takes effect the next time the Minecraft server starts.");
    }

    /** Replaces key=value lines in the settings file, leaving comments alone. */
    private void write(Map<String, String> changes) throws IOException {
        List<String> lines = Files.readAllLines(cfg.file, StandardCharsets.UTF_8);
        for (Map.Entry<String, String> c : changes.entrySet()) {
            boolean found = false;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).trim().startsWith(c.getKey() + "=")) {
                    lines.set(i, c.getKey() + "=" + c.getValue());
                    found = true;
                }
            }
            if (!found) lines.add(c.getKey() + "=" + c.getValue());
        }
        Files.write(cfg.file, lines, StandardCharsets.UTF_8);
    }

    private JsonElement settings() throws IOException {
        Properties p = properties();
        JsonObject o = new JsonObject();
        JsonObject switches = new JsonObject();
        for (String k : SWITCHES) switches.addProperty(k, Boolean.parseBoolean(p.getProperty(k, "false").trim()));
        JsonObject texts = new JsonObject();
        for (String k : TEXTS) texts.addProperty(k, p.getProperty(k, "").trim());
        o.add("switches", switches);
        o.add("texts", texts);
        o.addProperty("addressNote", PublicAddress.describe(cfg));
        o.addProperty("dataDir", cfg.dataDir.toAbsolutePath().normalize().toString());
        return o;
    }

    private static void check(String key, String v) throws IOException {
        // A Windows folder has backslashes, and the settings file takes them as they are
        if (v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0 || (v.indexOf('\\') >= 0 && !key.equals("backup-dir"))) {
            throw new IllegalArgumentException(key + " has characters that are not allowed.");
        }
        if (key.equals("backup-dir")) {
            if (v.isEmpty()) throw new IllegalArgumentException("backup-dir can't be empty.");
            Paths.get(v);
        }
        if (key.equals("server-name") && v.length() > 64) {
            throw new IllegalArgumentException("server-name can be at most 64 characters.");
        }
        if (key.equals("user-invite-limit") && !v.matches("[0-9]{1,4}")) {
            throw new IllegalArgumentException("user-invite-limit must be a number (0 = no limit).");
        }
        if (key.equals("user-invite-minutes") && !v.matches("[0-9]{1,7}")) {
            throw new IllegalArgumentException("user-invite-minutes must be a number (0 = never expires).");
        }
        if (key.endsWith("port") && !(v.matches("[0-9]{1,5}") && Integer.parseInt(v) >= 1
                && Integer.parseInt(v) <= 65535)) {
            throw new IllegalArgumentException(key + " must be 1-65535.");
        }
        if (key.endsWith("bind")) {
            if (v.isEmpty()) throw new IllegalArgumentException(key + " can't be empty.");
            InetAddress.getByName(v);
        }
        if (key.equals("base-url") || key.equals("discovery-source")) {
            URI u = URI.create(v);
            if (u.getHost() == null || !("http".equals(u.getScheme()) || "https".equals(u.getScheme()))) {
                throw new IllegalArgumentException(key + " must be an http or https address.");
            }
        }
    }

    private JsonElement saveSettings(JsonObject in) throws IOException {
        Map<String, String> changes = new LinkedHashMap<String, String>();
        for (String k : SWITCHES) {
            if (in.has(k)) changes.put(k, String.valueOf(in.get(k).getAsBoolean()));
        }
        for (String k : TEXTS) {
            if (!in.has(k)) continue;
            String v = in.get(k).getAsString().trim();
            check(k, v);
            changes.put(k, v);
        }
        Properties before = properties();
        String port = changes.containsKey("port") ? changes.get("port") : String.valueOf(cfg.port);
        String adminPort = changes.containsKey("admin-port") ? changes.get("admin-port") : String.valueOf(cfg.adminPort);
        if (Integer.parseInt(port) == Integer.parseInt(adminPort)) {
            throw new IllegalArgumentException("The two websites need different ports.");
        }
        byte[] old = Files.readAllBytes(cfg.file);
        boolean restart = false;
        Map<String, String> changed = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> c : changes.entrySet()) {
            if (c.getValue().equals(before.getProperty(c.getKey(), "").trim())) continue;
            restart |= NEEDS_RESTART.contains(c.getKey());
            changed.put(c.getKey(), c.getValue());
        }
        write(changed);
        cfg.reload();
        if (!restart) return Web.message("Saved and applied.");
        control.restart(old);
        JsonObject o = Web.message("Saved. Restarting; if the address changed, open the new one.");
        o.addProperty("restart", true);
        return o;
    }

    private static String text(JsonObject in, String name) {
        JsonElement e = in.get(name);
        return e == null || e.isJsonNull() ? "" : e.getAsString();
    }
}
