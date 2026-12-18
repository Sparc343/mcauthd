package mcauthd;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.*;

/**
 * Manual backups. Nothing here runs on a schedule or deletes a backup by itself.
 * A backup is a ZIP with up to three parts: accounts/, settings/ and world/.
 */
final class Backups {
    static final List<String> PARTS = Arrays.asList("accounts", "settings", "world");

    private static final Pattern NAME = Pattern.compile(
            "mcauthd?_\\d{4}-\\d\\d-\\d\\d_\\d{6}(?:_\\d+)?_((?:accounts|settings|world)(?:-(?:settings|world))*)\\.zip");
    /** What the server prints once "save-all flush" has finished; chat lines do not match. */
    private static final Pattern SAVED = Pattern.compile("^(\\[[^\\]]*\\] ?){1,2}: Saved the game$");
    /** Files in the Minecraft folder that belong with the world. */
    private static final List<String> WORLD_FILES = Arrays.asList("server.properties", "ops.json",
            "whitelist.json", "banned-players.json", "banned-ips.json", "usercache.json");
    private static final List<String> ACCOUNT_FILES = Arrays.asList("accounts.json", "signing.key", "discovery.json");

    private final Config cfg;
    private final Store store;
    private final McServer mc;

    private String busy;              // what is running now, or null
    private volatile String last = "";
    private volatile boolean lastOk = true;

    Backups(Config cfg, Store store, McServer mc) {
        this.cfg = cfg;
        this.store = store;
        this.mc = mc;
    }

    Path folder() {
        return cfg.file.getParent().resolve(cfg.backupDir).toAbsolutePath().normalize();
    }

    private Path mcDir() {
        return cfg.file.getParent().resolve(cfg.mcDir).toAbsolutePath().normalize();
    }

    synchronized String busy() {
        return busy;
    }

    String last() {
        return last;
    }

    boolean lastOk() {
        return lastOk;
    }

    private synchronized void claim(String what) {
        if (busy != null) throw new IllegalStateException("Please wait: " + busy + " is still running.");
        busy = what;
    }

    private synchronized void done() {
        busy = null;
        notifyAll();
    }

    /** So that closing mcauthd never cuts a backup or a restore in half. */
    synchronized void awaitIdle() {
        if (busy != null) System.out.println("Waiting for " + busy + " to finish...");
        while (busy != null) {
            try {
                wait();
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void report(boolean ok, String text) {
        lastOk = ok;
        last = text;
        System.out.println(text);
    }

    static Set<String> partsOf(String name) {
        Matcher m = NAME.matcher(name);
        if (!m.matches()) throw new IllegalArgumentException("No such backup.");
        return new LinkedHashSet<String>(Arrays.asList(m.group(1).split("-")));
    }

    /** Only names this program could have written, so a request cannot reach other files. */
    Path file(String name) {
        partsOf(name);
        Path f = folder().resolve(name);
        if (!Files.isRegularFile(f)) throw new IllegalArgumentException("No such backup.");
        return f;
    }

    void delete(String name) throws IOException {
        claim("a delete");
        try {
            Files.delete(file(name));
            System.out.println("Deleted backup " + name);
        } finally {
            done();
        }
    }

    /** Newest first. */
    JsonArray list() throws IOException {
        List<Path> found = new ArrayList<Path>();
        if (Files.isDirectory(folder())) {
            try (DirectoryStream<Path> dir = Files.newDirectoryStream(folder())) {
                for (Path f : dir) if (NAME.matcher(f.getFileName().toString()).matches()) found.add(f);
            }
        }
        Collections.sort(found, new Comparator<Path>() {
            public int compare(Path a, Path b) {
                return b.getFileName().toString().compareTo(a.getFileName().toString());
            }
        });
        JsonArray out = new JsonArray();
        for (Path f : found) {
            String name = f.getFileName().toString();
            JsonObject o = new JsonObject();
            o.addProperty("name", name);
            o.addProperty("size", Files.size(f));
            o.addProperty("time", Files.getLastModifiedTime(f).toMillis());
            JsonArray parts = new JsonArray();
            for (String p : partsOf(name)) parts.add(p);
            o.add("parts", parts);
            out.add(o);
        }
        return out;
    }

    private static Set<String> ordered(Collection<String> parts) {
        for (String p : parts) {
            if (!PARTS.contains(p)) throw new IllegalArgumentException("Choose from: accounts, settings, world.");
        }
        Set<String> out = new LinkedHashSet<String>();
        for (String p : PARTS) if (parts.contains(p)) out.add(p);
        if (out.isEmpty()) throw new IllegalArgumentException("Choose at least one thing.");
        return out;
    }

    // ---- making a backup ----

    /** Starts in the background; the result goes to the log and to last(). */
    void start(Collection<String> parts) {
        final Set<String> want = ordered(parts);
        claim("a backup");
        new Thread(new Runnable() {
            public void run() {
                try {
                    Path f = create(want, false);
                    report(true, "Backup saved: " + f.getFileName() + " (" + size(Files.size(f)) + ")");
                } catch (Exception e) {
                    report(false, "Backup failed: " + reason(e));
                } finally {
                    done();
                }
            }
        }, "backup").start();
    }

    private Path create(Set<String> parts, boolean alreadyHeld) throws IOException {
        Files.createDirectories(folder());
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).format(new Date());
        String suffix = "_" + join(parts) + ".zip";
        Path target = folder().resolve("mcauthd_" + stamp + suffix);
        for (int n = 2; Files.exists(target); n++) target = folder().resolve("mcauthd_" + stamp + "_" + n + suffix);
        Path part = target.resolveSibling(target.getFileName() + ".part");
        boolean ok = false;
        try {
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(part)),
                    StandardCharsets.UTF_8)) {
                if (parts.contains("accounts")) addAccounts(zip);
                if (parts.contains("settings")) add(zip, "settings/mcauthd.properties", cfg.file);
                if (parts.contains("world")) addWorld(zip, alreadyHeld);
            }
            Files.move(part, target); // only a complete backup gets the .zip name
            ok = true;
            return target;
        } finally {
            if (!ok) Files.deleteIfExists(part);
        }
    }

    private void addAccounts(ZipOutputStream zip) throws IOException {
        Path data = cfg.dataDir;
        for (String name : ACCOUNT_FILES) {
            if (Files.isRegularFile(data.resolve(name))) add(zip, "accounts/" + name, data.resolve(name));
        }
        if (Files.isDirectory(data.resolve("textures"))) {
            try (DirectoryStream<Path> dir = Files.newDirectoryStream(data.resolve("textures"))) {
                for (Path f : dir) add(zip, "accounts/textures/" + f.getFileName(), f);
            }
        }
    }

    private void addWorld(ZipOutputStream zip, boolean alreadyHeld) throws IOException {
        boolean held = false, savingOff = false;
        if (!alreadyHeld) {
            // Nothing may start the Minecraft server while its files are being read
            if (!mc.hold("a world backup is running")) throw new IOException("The Minecraft server is busy.");
            held = true;
        }
        try {
            if (mc.running()) {
                System.out.println("Asking the Minecraft server to save and pause saving...");
                long mark = mc.mark();
                savingOff = true;
                mc.command("save-off");
                mc.command("save-all flush");
                if (!mc.awaitLine(mark, SAVED, 120000)) {
                    throw new IOException("The Minecraft server did not confirm the save."
                            + " If it is still starting, try again once it has finished.");
                }
            }
            addWorldFiles(zip);
        } finally {
            if (savingOff && mc.running()) mc.command("save-on");
            if (held) mc.release();
        }
    }

    private String levelName() throws IOException {
        Path f = mcDir().resolve("server.properties");
        Properties p = new Properties();
        if (Files.isRegularFile(f)) {
            byte[] b = Files.readAllBytes(f);
            String text;
            try {
                text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString();
            } catch (CharacterCodingException e) {
                text = new String(b, StandardCharsets.ISO_8859_1);
            }
            p.load(new StringReader(text));
        }
        String level = p.getProperty("level-name", "world").trim();
        if (level.isEmpty()) level = "world";
        Path world = mcDir().resolve(level).normalize();
        if (!mcDir().equals(world.getParent())) {
            throw new IOException("level-name in server.properties must be a folder name, not \"" + level + "\".");
        }
        return world.getFileName().toString();
    }

    private boolean hasWorld() throws IOException {
        return Files.isDirectory(mcDir().resolve(levelName()));
    }

    private void addWorldFiles(final ZipOutputStream zip) throws IOException {
        String level = levelName();
        if (!hasWorld()) throw new IOException("There is no world yet at " + mcDir().resolve(level));
        // Paper and Spigot keep the other dimensions in folders of their own
        for (final String folder : new String[] {level, level + "_nether", level + "_the_end"}) {
            final Path root = mcDir().resolve(folder);
            if (!Files.isDirectory(root)) continue;
            Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), 64, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                    String name = f.getFileName().toString();
                    if (!name.equals("session.lock") && !f.toAbsolutePath().normalize().startsWith(folder())) {
                        add(zip, "world/" + folder + "/" + root.relativize(f).toString().replace('\\', '/'), f);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        for (String name : WORLD_FILES) {
            if (Files.isRegularFile(mcDir().resolve(name))) add(zip, "world/" + name, mcDir().resolve(name));
        }
    }

    private static void add(ZipOutputStream zip, String entry, Path f) throws IOException {
        ZipEntry e = new ZipEntry(entry);
        e.setTime(Files.getLastModifiedTime(f).toMillis());
        zip.putNextEntry(e);
        Files.copy(f, zip);
        zip.closeEntry();
    }

    // ---- restoring ----

    /**
     * Starts a restore in the background.
     *
     * @param keepLaunchLines keep this server's mc- settings: the website must not be able to
     *                        change them by restoring an older file while they are locked
     */
    void restore(final String name, Collection<String> parts, final boolean backupFirst,
                 final boolean keepLaunchLines, final Admin.Control control) {
        final Set<String> want = ordered(parts);
        final Path zip = file(name);
        if (!partsOf(name).containsAll(want)) {
            throw new IllegalArgumentException("That backup only holds: " + join(partsOf(name)) + ".");
        }
        claim("a restore");
        final boolean world = want.contains("world");
        if (world && !mc.holdIfStopped("a world restore is running")) {
            done();
            throw new IllegalStateException("Stop the Minecraft server before restoring the world.");
        }
        new Thread(new Runnable() {
            public void run() {
                byte[] previousSettings = null;
                boolean restart = false;
                String saved = "";
                try {
                    verify(zip); // a damaged file must be found before anything is replaced
                    if (backupFirst) {
                        Set<String> now = new LinkedHashSet<String>(want);
                        if (world && !hasWorld()) now.remove("world");
                        if (!now.isEmpty()) {
                            Path f = create(now, true);
                            saved = " What you had before is in " + f.getFileName() + ".";
                        }
                    }
                    if (world) restoreWorld(zip);
                    if (want.contains("settings")) {
                        previousSettings = Files.readAllBytes(cfg.file);
                        restoreSettings(zip, keepLaunchLines);
                        restart = true;
                    }
                    if (want.contains("accounts")) {
                        restoreAccounts(zip);
                        restart = true;
                    }
                    report(true, "Restored " + join(want) + " from " + name + "." + saved
                            + (want.contains("accounts") ? " Everyone has to sign in again, and unused invites"
                                    + " were removed." : ""));
                } catch (Exception e) {
                    report(false, "Restore failed: " + reason(e) + saved);
                } finally {
                    if (world) mc.release();
                    done();
                }
                if (restart) control.restart(previousSettings);
            }
        }, "restore").start();
    }

    /** Reads everything once; a ZipInputStream checks each file's checksum. */
    private static void verify(Path zip) throws IOException {
        new ZipFile(zip.toFile()).close(); // a cut-off file has no index at the end
        byte[] buffer = new byte[65536];
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zip)),
                StandardCharsets.UTF_8)) {
            while (in.getNextEntry() != null) while (in.read(buffer) >= 0) { }
        }
    }

    /** Unpacks the files below prefix into dir, refusing names that would end up outside it. */
    private static void unpack(Path zip, String prefix, Path dir) throws IOException {
        try (ZipFile z = new ZipFile(zip.toFile(), StandardCharsets.UTF_8)) {
            for (Enumeration<? extends ZipEntry> all = z.entries(); all.hasMoreElements();) {
                ZipEntry e = all.nextElement();
                if (e.isDirectory() || !e.getName().startsWith(prefix)) continue;
                Path out = dir.resolve(e.getName().substring(prefix.length())).normalize();
                if (!out.startsWith(dir)) throw new IOException("Unsafe file name in the backup: " + e.getName());
                Files.createDirectories(out.getParent());
                try (InputStream in = z.getInputStream(e)) {
                    Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /** Puts staged folders in place of the current ones; all of them, or none. */
    private static final class Swap {
        private final List<Path[]> done = new ArrayList<Path[]>(); // {target, replaced}

        void folder(Path staged, Path target) throws IOException {
            Path old = target.resolveSibling(target.getFileName() + ".replaced");
            delete(old);
            boolean had = Files.exists(target);
            if (had) Files.move(target, old);
            done.add(new Path[] {target, had ? old : null});
            Files.move(staged, target);
        }

        void undo() {
            for (Path[] p : done) {
                try {
                    delete(p[0]);
                    if (p[1] != null) Files.move(p[1], p[0]);
                } catch (IOException e) {
                    System.out.println("Could not put back " + p[0] + "; it is at " + p[1]);
                }
            }
        }

        void finish() {
            for (Path[] p : done) {
                try {
                    if (p[1] != null) delete(p[1]);
                } catch (IOException e) {
                    System.out.println("Old copy left at " + p[1]);
                }
            }
        }
    }

    private void restoreWorld(Path zip) throws IOException {
        Path dir = mcDir();
        Files.createDirectories(dir);
        Path stage = dir.resolve(".restoring");
        delete(stage);
        List<Path> extra = new ArrayList<Path>();
        Swap swap = new Swap();
        boolean ok = false;
        try {
            unpack(zip, "world/", stage);
            List<Path> folders = new ArrayList<Path>(), files = new ArrayList<Path>();
            try (DirectoryStream<Path> top = Files.newDirectoryStream(stage)) {
                for (Path p : top) (Files.isDirectory(p) ? folders : files).add(p);
            }
            for (Path staged : folders) {
                Path target = dir.resolve(staged.getFileName().toString());
                if (Files.isSymbolicLink(target)) {
                    // A world kept on another drive: replace what the link points to, not the link
                    target = target.toRealPath();
                    Path near = target.resolveSibling(target.getFileName() + ".restoring");
                    delete(near);
                    extra.add(near);
                    copy(staged, near);
                    staged = near;
                }
                swap.folder(staged, target);
            }
            for (Path f : files) {
                String name = f.getFileName().toString();
                if (WORLD_FILES.contains(name)) Files.copy(f, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
            ok = true;
        } finally {
            if (ok) swap.finish(); else swap.undo();
            delete(stage);
            for (Path p : extra) delete(p);
        }
    }

    private void restoreSettings(Path zip, boolean keepLaunchLines) throws IOException {
        String restored;
        boolean oldName;
        try (ZipFile z = new ZipFile(zip.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry e = z.getEntry("settings/mcauthd.properties");
            oldName = e == null; // made before the program was renamed
            if (oldName) e = z.getEntry("settings/mcauth.properties");
            if (e == null) throw new IOException("The backup has no settings file.");
            try (InputStream in = z.getInputStream(e)) {
                restored = new String(Http.readAll(in, 1 << 20), StandardCharsets.UTF_8);
            }
        }
        if (oldName) restored = Config.fromOldName(restored);
        byte[] old = Files.readAllBytes(cfg.file);
        if (keepLaunchLines) restored = keepLaunchLines(restored, new String(old, StandardCharsets.UTF_8));
        Files.write(cfg.file, restored.getBytes(StandardCharsets.UTF_8));
        try {
            cfg.reload();
        } catch (IOException | RuntimeException e) {
            Files.write(cfg.file, old);
            cfg.reload();
            throw new IOException("the old settings file could not be read: " + e.getMessage());
        }
    }

    /** The restored settings, but with every mc- line as it is now. */
    static String keepLaunchLines(String restored, String current) throws IOException {
        StringBuilder out = new StringBuilder();
        for (String line : restored.split("\r\n|\r|\n")) if (!isLaunchLine(line)) out.append(line).append('\n');
        for (String line : current.split("\r\n|\r|\n")) if (isLaunchLine(line)) out.append(line).append('\n');
        return out.toString();
    }

    private static boolean isLaunchLine(String line) throws IOException {
        for (String key : Config.parse(line).stringPropertyNames()) if (key.startsWith("mc-")) return true;
        return false;
    }

    private void restoreAccounts(Path zip) throws IOException {
        synchronized (store) { // nothing may save the old accounts over the restored ones
            Path data = cfg.dataDir;
            Files.createDirectories(data);
            Path stage = data.resolve(".restoring");
            delete(stage);
            Swap swap = new Swap();
            boolean ok = false;
            try {
                unpack(zip, "accounts/", stage);
                if (!Files.isRegularFile(stage.resolve("accounts.json"))
                        && !Files.isRegularFile(stage.resolve("signing.key"))) {
                    throw new IOException("The backup has no account data.");
                }
                Files.createDirectories(stage.resolve("textures"));
                swap.folder(stage.resolve("textures"), data.resolve("textures"));
                for (String name : ACCOUNT_FILES) {
                    if (Files.isRegularFile(stage.resolve(name))) swap.folder(stage.resolve(name), data.resolve(name));
                }
                ok = true;
            } finally {
                if (ok) swap.finish(); else swap.undo();
                delete(stage);
            }
            store.open(data);
            store.reload();
            store.dropSessions();
        }
    }

    // ---- small helpers ----

    private static void copy(final Path from, final Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(d).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                Files.copy(f, to.resolve(from.relativize(f).toString()));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void delete(Path p) throws IOException {
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(p, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                Files.delete(f);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
                Files.delete(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static String join(Set<String> parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) b.append(b.length() > 0 ? "-" : "").append(p);
        return b.toString();
    }

    static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes + 512) / 1024 + " KB";
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0);
    }

    private static String reason(Exception e) {
        return e instanceof FileSystemException || e.getMessage() == null ? e.toString() : e.getMessage();
    }
}
