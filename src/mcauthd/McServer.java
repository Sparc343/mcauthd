package mcauthd;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs the Minecraft server as a child process with authlib-injector pointing it here. */
final class McServer {
    static final String BUNDLED = "authlib-injector 1.2.8 (bundled)";

    private final Config cfg;
    private final LinkedList<String> lines = new LinkedList<String>();
    private Process process;
    private boolean stopping;
    private String hold;   // why the server may not be started right now, or null
    private long total;    // lines ever added, so a caller can watch for new ones

    McServer(Config cfg) {
        this.cfg = cfg;
    }

    synchronized boolean running() {
        return process != null && process.isAlive();
    }

    synchronized String status() {
        return !running() ? "stopped" : stopping ? "stopping" : "running";
    }

    synchronized List<String> recent() {
        return new ArrayList<String>(lines);
    }

    private synchronized void add(String line) {
        lines.add(line);
        total++;
        if (lines.size() > 500) lines.removeFirst();
        notifyAll();
    }

    synchronized long mark() {
        return total;
    }

    /** Waits for a server line, printed after mark, that matches. */
    synchronized boolean awaitLine(long mark, Pattern wanted, long ms) {
        long until = System.currentTimeMillis() + ms;
        while (true) {
            int fresh = (int) Math.min(total - mark, lines.size());
            for (String line : lines.subList(lines.size() - fresh, lines.size())) {
                if (wanted.matcher(line).matches()) return true;
            }
            mark = total;
            long left = until - System.currentTimeMillis();
            if (left <= 0 || !running()) return false;
            try {
                wait(Math.min(left, 500));
            } catch (InterruptedException e) {
                return false;
            }
        }
    }

    /** Stops the server from being started until release(). */
    synchronized boolean hold(String why) {
        if (hold != null) return false;
        hold = why;
        return true;
    }

    synchronized boolean holdIfStopped(String why) {
        return !running() && hold(why);
    }

    synchronized void release() {
        hold = null;
    }

    private Path home() {
        return cfg.file.getParent();
    }

    /** The user's own agent if set, otherwise the bundled one, unpacked into the data folder. */
    private Path injector() throws IOException {
        if (!cfg.mcInjector.isEmpty()) {
            Path own = home().resolve(cfg.mcInjector);
            if (!Files.isRegularFile(own)) throw new IOException("No authlib-injector at " + own);
            return own;
        }
        byte[] jar = bundled();
        Path out = cfg.dataDir.resolve("authlib-injector-1.2.8.jar");
        if (!Files.exists(out) || !Arrays.equals(Files.readAllBytes(out), jar)) Files.write(out, jar);
        return out;
    }

    static byte[] bundled() throws IOException {
        try (InputStream in = McServer.class.getResourceAsStream("/agent/authlib-injector.jar")) {
            if (in == null) throw new IOException("This build has no bundled authlib-injector");
            return Http.readAll(in, 8 << 20);
        }
    }

    /** The address the Minecraft server (same machine) uses to reach mcauthd. */
    private String authUrl() {
        if (!cfg.mcAuthUrl.isEmpty()) return cfg.mcAuthUrl;
        String host = cfg.bind.equals("0.0.0.0") || cfg.bind.equals("::") ? "127.0.0.1" : cfg.bind;
        if (host.contains(":")) host = "[" + host + "]";
        return "http://" + host + ":" + cfg.port + "/authlib-injector";
    }

    static List<String> split(String args) {
        List<String> out = new ArrayList<String>();
        Matcher m = Pattern.compile("\"([^\"]*)\"|(\\S+)").matcher(args);
        while (m.find()) out.add(m.group(1) != null ? m.group(1) : m.group(2));
        return out;
    }

    synchronized String start() {
        if (running()) return "The Minecraft server is already running.";
        if (hold != null) return "Not started: " + hold + ".";
        try {
            Path dir = home().resolve(cfg.mcDir);
            Files.createDirectories(dir);
            Path jar = dir.resolve(cfg.mcJar);
            if (!Files.isRegularFile(jar)) return "No server jar at " + jar + ". Put it there or change mc-jar.";
            String java = cfg.mcJava.isEmpty()
                    ? Paths.get(System.getProperty("java.home"), "bin", "java").toString() : cfg.mcJava;
            List<String> cmd = new ArrayList<String>();
            cmd.add(java);
            if (!cfg.mcMemory.isEmpty()) cmd.add("-Xmx" + cfg.mcMemory);
            cmd.addAll(split(cfg.mcJavaArgs));
            cmd.add("-javaagent:" + injector().toAbsolutePath() + "=" + authUrl());
            cmd.add("-jar");
            cmd.add(jar.toAbsolutePath().toString());
            cmd.addAll(split(cfg.mcArgs));
            final Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
            process = p;
            stopping = false;
            System.out.println("Starting Minecraft server: " + cmd);
            Thread t = new Thread(new Runnable() {
                public void run() { follow(p); }
            }, "minecraft-output");
            t.setDaemon(true);
            t.start();
            return "Minecraft server starting.";
        } catch (IOException | InvalidPathException e) {
            return "Could not start the Minecraft server: " + e.getMessage();
        }
    }

    private void follow(Process p) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), Charset.defaultCharset()))) {
            for (String line; (line = r.readLine()) != null;) {
                add(line);
                System.out.println("[MC] " + line);
            }
            int code = p.waitFor();
            add("Server process ended with code " + code);
            System.out.println("Minecraft server stopped (exit code " + code + ").");
        } catch (IOException | InterruptedException e) {
            System.out.println("Lost the Minecraft server output: " + e.getMessage());
        }
    }

    /** Sends a line to the server console. */
    synchronized String command(String line) {
        if (!running()) return "The Minecraft server is not running.";
        try {
            OutputStream out = process.getOutputStream();
            out.write((line.replaceAll("[\r\n]", " ") + "\n").getBytes(Charset.defaultCharset()));
            out.flush();
            add("> " + line);
            return "Sent.";
        } catch (IOException e) {
            return "Could not send: " + e.getMessage();
        }
    }

    /** Asks the server to save and exit. */
    synchronized String stop() {
        String sent = command("stop");
        if (!sent.equals("Sent.")) return sent;
        stopping = true;
        return "Minecraft server stopping.";
    }

    synchronized String kill() {
        if (!running()) return "The Minecraft server is not running.";
        process.destroyForcibly();
        return "Minecraft server killed.";
    }

    String restart() {
        if (!running()) return start();
        synchronized (this) {
            if (hold != null) return "Not restarted: " + hold + ".";
        }
        final Process old;
        synchronized (this) { old = process; }
        String result = stop();
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (old.waitFor(120, TimeUnit.SECONDS)) System.out.println(start());
                    else System.out.println("Restart given up: the server did not stop.");
                } catch (InterruptedException ignored) {
                }
            }
        }).start();
        return result.startsWith("Minecraft") ? "Minecraft server restarting." : result;
    }

    /** Used when mcauthd itself exits, so no server is left behind without a console. */
    void shutdown() {
        final Process p;
        synchronized (this) { p = process; }
        if (p == null || !p.isAlive()) return;
        System.out.println("Stopping the Minecraft server first...");
        stop();
        try {
            if (!p.waitFor(90, TimeUnit.SECONDS)) p.destroyForcibly();
        } catch (InterruptedException e) {
            p.destroyForcibly();
        }
    }

    /** "mc ..." from the mcauthd console. */
    String console(String rest) {
        if (rest.equals("start")) return start();
        if (rest.equals("stop")) return stop();
        if (rest.equals("restart")) return restart();
        if (rest.equals("kill")) return kill();
        if (rest.equals("status") || rest.isEmpty()) return "Minecraft server: " + status();
        return command(rest);
    }
}
