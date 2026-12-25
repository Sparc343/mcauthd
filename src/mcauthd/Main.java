package mcauthd;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.awt.GraphicsEnvironment;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class Main {
    /** Folder holding the JAR, so a double-click finds its files wherever it was started from. */
    private static Path home() {
        try {
            File f = new File(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return (f.isFile() ? f.getParentFile() : new File(".")).toPath();
        } catch (Exception e) {
            return Paths.get(".");
        }
    }

    /** Usage: java -jar mcauthd.jar [nogui] [settings-file] */
    public static void main(String[] args) {
        Log.install();
        Log.toFiles(home().resolve("logs"));
        boolean gui = true;
        Path settings = null;
        for (String a : args) {
            if (a.equalsIgnoreCase("nogui") || a.equalsIgnoreCase("--nogui")) gui = false;
            else settings = Paths.get(a);
        }
        // Set before anything touches AWT, so that nogui never connects to a display
        if (!gui) System.setProperty("java.awt.headless", "true");
        else gui = !GraphicsEnvironment.isHeadless();
        Window window = null;
        if (gui) {
            try {
                window = new Window();
            } catch (Throwable t) {
                System.out.println("No window available: " + t);
            }
        }
        try {
            if (settings == null) {
                settings = home().resolve("mcauthd.properties");
                Config.adoptOldFile(settings);
            }
            start(settings, window);
        } catch (Exception e) {
            System.out.println("Could not start: " + e);
            // With a window, stay open so the message can be read
            if (window == null) System.exit(1);
        }
    }

    private static HttpServer server, adminServer;
    private static ExecutorService pool, adminPool;

    private static Http serve(Config cfg, Store store, Admin.Control control) throws Exception {
        if (cfg.adminPage && cfg.adminPort == cfg.port) {
            throw new IOException("port and admin-port must be different");
        }
        store.open(cfg.dataDir);
        createServerFolder(cfg);
        Keys keys = Keys.loadOrCreate(cfg.dataDir);
        String discovery = Discovery.load(cfg);
        final Http http = new Http(cfg, store, keys, discovery, control);
        HttpServer s;
        try {
            s = HttpServer.create(new InetSocketAddress(cfg.bind, cfg.port), 0);
        } catch (IOException e) {
            throw new IOException("port " + cfg.port + ": " + e.getMessage() + portHint(cfg.port, e.getMessage()), e);
        }
        HttpServer a = null;
        if (cfg.adminPage) {
            try {
                a = HttpServer.create(new InetSocketAddress(cfg.adminBind, cfg.adminPort), 0);
            } catch (IOException e) {
                // A server that never started keeps its port open after stop()
                s.start();
                s.stop(0);
                throw new IOException("admin port " + cfg.adminPort + ": " + e.getMessage(), e);
            }
        }
        s.createContext("/", http);
        pool = Executors.newFixedThreadPool(8);
        s.setExecutor(pool);
        s.start();
        server = s;
        System.out.println("mcauthd listening on " + cfg.bind + ":" + cfg.port + " (" + cfg.baseUrl + ")");
        adminServer = a;
        if (a != null) {
            a.createContext("/", new HttpHandler() {
                public void handle(HttpExchange x) throws IOException { http.admin.serve(x); }
            });
            adminPool = Executors.newFixedThreadPool(4);
            a.setExecutor(adminPool);
            a.start();
            System.out.println("Administrator website on " + cfg.adminBind + ":" + cfg.adminPort);
        }
        String listening = PublicAddress.listening(cfg);
        if (listening != null) System.out.println(listening);
        System.out.println(PublicAddress.describe(cfg));
        return http;
    }

    private static String portHint(int port, String problem) {
        String fix = "change port and base-url in the settings file.";
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        if (!windows && port < 1024 && String.valueOf(problem).contains("Permission denied")) {
            return ". Linux reserves ports below 1024: run"
                    + " 'sudo sysctl net.ipv4.ip_unprivileged_port_start=" + port + "', or " + fix;
        }
        return ". If another program is using it (IIS or another web server), close that or " + fix;
    }

    private static void shutDown() {
        server.stop(0);
        pool.shutdown();
        if (adminServer != null) {
            adminServer.stop(0);
            adminPool.shutdown();
        }
    }

    private static void start(Path settings, Window window) throws Exception {
        final Config cfg = Config.load(settings);
        if (!cfg.logFiles) Log.stopFiles();
        final Store store = new Store(cfg.dataDir);
        System.out.println("Loading keys...");

        final Runnable stop = new Runnable() {
            public void run() {
                shutDown();
                System.exit(0);
            }
        };
        final McServer mc = new McServer(cfg);
        final Backups backups = new Backups(cfg, store, mc);
        Runtime.getRuntime().addShutdownHook(new Thread() {
            public void run() {
                backups.awaitIdle();
                mc.shutdown();
            }
        });
        final Commands[] commands = new Commands[1];
        final Admin.Control control = new Admin.Control() {
            public McServer mc() { return mc; }

            public Backups backups() { return backups; }

            public void command(String line) { commands[0].run(line); }

            public void stop() { later(stop); }

            public void restart(final byte[] previousSettings) {
                final Admin.Control self = this;
                later(new Runnable() {
                    public void run() {
                        shutDown();
                        try {
                            serve(cfg, store, self);
                        } catch (Exception e) {
                            System.out.println("Restart failed (" + e + "). Putting the old settings back.");
                            try {
                                if (previousSettings != null) Files.write(cfg.file, previousSettings);
                                cfg.reload();
                                serve(cfg, store, self);
                            } catch (Exception again) {
                                System.out.println("Could not restart: " + again);
                            }
                        }
                    }
                });
            }
        };

        Http http = serve(cfg, store, control);
        commands[0] = new Commands(store, http.textures, stop, new Runnable() {
            public void run() {
                later(new Runnable() {
                    public void run() { restartFromFile(cfg, store, control, mc); }
                });
            }
        }, cfg, control);
        System.out.println("Type help for commands.");
        if (cfg.mcAutostart) System.out.println(mc.start());
        if (window != null) {
            window.ready(store, new Consumer<String>() {
                public void accept(String line) { commands[0].run(line); }
            }, new Runnable() {
                public void run() { later(stop); } // off the UI thread: stopping can take a while
            }, cfg);
        }

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = in.readLine()) != null;) commands[0].run(line);
        // No console: the HTTP threads keep the program running.
    }

    /** So there is somewhere to drop the server jar. A bad mc-dir must not stop mcauthd itself. */
    private static void createServerFolder(Config cfg) {
        try {
            Path dir = cfg.file.getParent().resolve(cfg.mcDir);
            if (!Files.isDirectory(dir)) {
                Files.createDirectories(dir);
                System.out.println("Created " + dir + " - put " + cfg.mcJar + " in it.");
            }
        } catch (IOException | RuntimeException e) {
            System.out.println("Could not create the Minecraft server folder: " + e.getMessage());
        }
    }

    /** The "restart" command: re-read the settings file and reopen the websites. */
    private static synchronized void restartFromFile(Config cfg, Store store, Admin.Control control, McServer mc) {
        System.out.println("Restarting...");
        Properties before = cfg.current();
        boolean down = false;
        try {
            cfg.reload();
            shutDown();
            down = true;
            serve(cfg, store, control);
            System.out.println("Restarted with the settings in " + cfg.file.getFileName() + "."
                    + (mc.running() ? " The Minecraft server kept running; use mc restart if the address changed." : ""));
        } catch (Exception e) {
            System.out.println("Restart failed: " + e.getMessage());
            cfg.use(before);
            try {
                if (down) serve(cfg, store, control);
                System.out.println("Still running with the previous settings. Fix the file and type restart again.");
            } catch (Exception again) {
                System.out.println("Could not restart: " + again.getMessage());
            }
        }
    }

    /** Runs after the current web request has had time to be answered. */
    private static void later(final Runnable r) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {
                }
                r.run();
            }
        }).start();
    }
}
