package mcauthd;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.Properties;

/** Settings from mcauthd.properties (created with defaults on first run). */
final class Config {
    volatile String bind;
    volatile int port;
    volatile String baseUrl;
    volatile Path dataDir;
    volatile String discoverySource;
    volatile boolean skins, capes, capeUpload, webPage, registration, chatSigning, adminPage, skinPreview;
    volatile int adminPort;
    volatile String adminBind;
    volatile String inviteCode;
    volatile String mcDir, mcJar, mcJava, mcMemory, mcJavaArgs, mcArgs, mcInjector, mcAuthUrl;
    volatile boolean mcAutostart, mcWebSettings;
    volatile boolean defaultSkin;
    volatile boolean adminInvites, userInvites;
    volatile int userInviteLimit, userInviteMinutes;
    volatile String serverName;
    volatile String defaultSkinFile;
    volatile String backupDir;
    volatile boolean backupDownload;
    volatile boolean logFiles;
    volatile boolean homepageLink, registerLink;
    Path file;

    private static final String DEFAULTS =
        "# Address to listen on. 0.0.0.0 = every network card; 127.0.0.1 = this machine only.\n"
      + "bind=0.0.0.0\n"
      + "port=80\n"
      + "# The address players and the Minecraft server use to reach this program (no trailing slash).\n"
      + "base-url=http://127.0.0.1\n"
      + "data-dir=data\n"
      + "# Downloaded once, saved as <data-dir>/discovery.json, then rewritten to point at base-url.\n"
      + "discovery-source=https://discovery.minecraftservices.com/minecraft/client\n";

    /** Feature switches. Each is appended to an older settings file that lacks it. */
    private static final String[][] FEATURES = {
        {"skins", "true", "Players have skins."},
        {"capes", "true", "Players have capes."},
        {"cape-upload", "true", "Players may upload their own cape (false = only the console can set capes)."},
        {"web-page", "true", "Serve the account web page at base-url."},
        {"registration", "false", "Anyone who can open the web page may create an account."},
        {"invite-code", "", "If set, registering on the web page requires this code."},
        {"mc-dir", "minecraft_server", "Minecraft server folder."},
        {"mc-jar", "minecraft_server.jar", "Server jar, inside mc-dir unless a full path."},
        {"mc-java", "", "Java program for the Minecraft server (empty = the one running mcauthd). 26.4 needs Java 25."},
        {"mc-memory", "2G", "Maximum memory for the Minecraft server."},
        {"mc-java-args", "", "Extra Java options."},
        {"mc-args", "nogui", "Options after the server jar."},
        {"mc-injector", "", "Your own authlib-injector jar (empty = the bundled 1.2.8)."},
        {"mc-auth-url", "", "Address the Minecraft server uses for mcauthd (empty = worked out from bind and port)."},
        {"mc-autostart", "false", "Start the Minecraft server when mcauthd starts."},
        {"mc-web-settings", "false", "Let the administrator website change the mc- settings. This lets an administrator run any program on this machine."},
        {"admin-invites", "true", "Administrators (and the console) may make invites."},
        {"user-invites", "false", "Ordinary players may make invites."},
        {"user-invite-limit", "5", "Unused invites one ordinary player may have at once (0 = no limit)."},
        {"user-invite-minutes", "10", "How long an ordinary player's invite lasts, in minutes (0 = never expires)."},
        {"backup-dir", "backups", "Where backups are written. Backups are only made when you ask for one."},
        {"backup-download", "false", "Let the administrator website download backups that hold accounts or settings (password hashes and the signing key)."},
        {"launcher-homepage-link", "true", "Launchers show a Homepage link to base-url (needs the web page)."},
        {"launcher-register-link", "true", "Launchers show a Register link while registration is open or invites are on."},
        {"log-files", "true", "Save the console to logs/latest.log (older runs are packed into logs/YYYY-MM-DD-#.log.gz). Takes effect when mcauthd starts."},
        {"server-name", "mcauthd", "The name launchers show for this authentication server."},
        {"default-skin", "true", "Players who have not uploaded a skin get the server's default skin."},
        {"default-skin-file", "", "Your own default skin, a 64x64 PNG (empty = the built-in Steve)."},
        {"chat-signing", "true", "Issue chat signing keys to players."},
        {"skin-preview-3d", "true", "Show a rotating 3D preview of skins on the web pages."},
        {"admin-page", "true", "Serve the administrator website on its own port."},
        {"admin-port", "25585", "Port of the administrator website."},
        {"admin-bind", "0.0.0.0", "Address the administrator website listens on (0.0.0.0 = every network card)."},
    };

    private static boolean on(Properties p, String key) {
        for (String[] f : FEATURES) {
            if (f[0].equals(key)) return Boolean.parseBoolean(p.getProperty(key, f[1]).trim());
        }
        throw new IllegalArgumentException(key);
    }

    private volatile Properties applied;

    /** The settings in use, so that a failed restart can go back to them. */
    Properties current() {
        return applied;
    }

    void use(Properties p) {
        apply(p, file.getParent());
    }

    private void apply(Properties p, Path home) {
        applied = p;
        skins = on(p, "skins");
        capes = on(p, "capes");
        capeUpload = on(p, "cape-upload");
        webPage = on(p, "web-page");
        registration = on(p, "registration");
        chatSigning = on(p, "chat-signing");
        defaultSkin = on(p, "default-skin");
        adminInvites = on(p, "admin-invites");
        userInvites = on(p, "user-invites");
        userInviteLimit = Integer.parseInt(p.getProperty("user-invite-limit", "5").trim());
        userInviteMinutes = Integer.parseInt(p.getProperty("user-invite-minutes", "10").trim());
        serverName = p.getProperty("server-name", "mcauthd").trim();
        if (serverName.isEmpty()) serverName = "mcauthd";
        defaultSkinFile = p.getProperty("default-skin-file", "").trim();
        skinPreview = on(p, "skin-preview-3d");
        adminPage = on(p, "admin-page");
        backupDir = p.getProperty("backup-dir", "backups").trim();
        if (backupDir.isEmpty()) backupDir = "backups";
        backupDownload = on(p, "backup-download");
        logFiles = on(p, "log-files");
        homepageLink = on(p, "launcher-homepage-link");
        registerLink = on(p, "launcher-register-link");
        mcDir = p.getProperty("mc-dir", "minecraft_server").trim();
        mcJar = p.getProperty("mc-jar", "minecraft_server.jar").trim();
        mcJava = p.getProperty("mc-java", "").trim();
        mcMemory = p.getProperty("mc-memory", "2G").trim();
        mcJavaArgs = p.getProperty("mc-java-args", "").trim();
        mcArgs = p.getProperty("mc-args", "nogui").trim();
        mcInjector = p.getProperty("mc-injector", "").trim();
        mcAuthUrl = p.getProperty("mc-auth-url", "").trim();
        mcAutostart = on(p, "mc-autostart");
        mcWebSettings = on(p, "mc-web-settings");
        adminPort = Integer.parseInt(p.getProperty("admin-port", "25585").trim());
        adminBind = p.getProperty("admin-bind", "0.0.0.0").trim();
        inviteCode = p.getProperty("invite-code", "").trim();
        bind = p.getProperty("bind", "0.0.0.0").trim();
        port = Integer.parseInt(p.getProperty("port", "80").trim());
        baseUrl = p.getProperty("base-url", "http://127.0.0.1" + (port == 80 ? "" : ":" + port)).trim().replaceAll("/+$", "");
        dataDir = home.resolve(p.getProperty("data-dir", "data").trim());
        discoverySource = p.getProperty("discovery-source",
                "https://discovery.minecraftservices.com/minecraft/client").trim();
    }

    static Config load(Path file) throws IOException {
        Config c = new Config();
        c.file = file.toAbsolutePath();
        c.reload();
        return c;
    }

    /** Settings written by the first launcher build, never used: move them to the current names. */
    private void renameOldDefaults(Properties p) throws IOException {
        if (!"minecraft".equals(p.getProperty("mc-dir")) || !"server.jar".equals(p.getProperty("mc-jar"))
                || Files.exists(file.getParent().resolve("minecraft").resolve("server.jar"))) return;
        p.setProperty("mc-dir", "minecraft_server");
        p.setProperty("mc-jar", "minecraft_server.jar");
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().equals("mc-dir=minecraft")) lines.set(i, "mc-dir=minecraft_server");
            if (lines.get(i).trim().equals("mc-jar=server.jar")) lines.set(i, "mc-jar=minecraft_server.jar");
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    /** The program used to be called mcauth: the same settings, under the new name. */
    static String fromOldName(String text) {
        return text.replaceAll("(?m)^([#!].*?)\\bmcauth\\b", "$1mcauthd")
                .replaceAll("(?m)^(\\s*server-name\\s*=\\s*)mcauth[ \\t]*(?=\r?$)", "$1mcauthd");
    }

    /**
     * Carries mcauth.properties over to mcauthd.properties the first time. The old file is kept,
     * renamed so it is clear that it is no longer read.
     */
    static void adoptOldFile(Path file) throws IOException {
        Path old = file.resolveSibling("mcauth.properties");
        if (Files.exists(file) || !Files.exists(old)) return;
        String text = new String(Files.readAllBytes(old), StandardCharsets.UTF_8);
        Files.write(file, fromOldName(text).getBytes(StandardCharsets.UTF_8));
        Files.move(old, file.resolveSibling("mcauth.properties.old"), StandardCopyOption.REPLACE_EXISTING);
        System.out.println("Settings copied from mcauth.properties to " + file.getFileName() + ".");
    }

    /** Backslashes are taken literally, so Windows paths work as typed. */
    static Properties read(Path file) throws IOException {
        return parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
    }

    static Properties parse(String text) throws IOException {
        Properties p = new Properties();
        p.load(new StringReader(text.replace("\\", "\\\\")));
        return p;
    }

    /** Re-reads the settings file into this object. */
    synchronized void reload() throws IOException {
        if (!Files.exists(file)) {
            Files.write(file, DEFAULTS.getBytes(StandardCharsets.UTF_8));
        }
        Properties p = read(file);
        StringBuilder add = new StringBuilder();
        for (String[] f : FEATURES) {
            if (!p.containsKey(f[0])) add.append("\n# ").append(f[2]).append('\n').append(f[0]).append('=').append(f[1]).append('\n');
        }
        if (add.length() > 0) {
            Files.write(file, add.toString().getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        }
        renameOldDefaults(p);
        apply(p, file.getParent());
    }
}
