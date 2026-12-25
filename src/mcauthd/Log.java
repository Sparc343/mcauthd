package mcauthd;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.function.Consumer;

/** Copies everything printed into a short history for the window and the admin page. */
final class Log {
    private static final LinkedList<String> lines = new LinkedList<String>();
    private static Consumer<String> listener;
    private static Writer file;
    private static final SimpleDateFormat CLOCK = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    /**
     * Like the Minecraft server: logs/latest.log is the current run. When the program starts, the
     * previous latest.log is packed into logs/YYYY-MM-DD-#.log.gz (the date it was last written).
     */
    static synchronized void toFiles(Path dir) {
        try {
            Files.createDirectories(dir);
            Path latest = dir.resolve("latest.log");
            if (Files.isRegularFile(latest)) archive(dir, latest);
            file = new OutputStreamWriter(Files.newOutputStream(latest), StandardCharsets.UTF_8);
            for (String s : lines) write(s); // what was printed before this point
        } catch (IOException | RuntimeException e) {
            file = null;
            System.out.println("Log files are off: " + e.getMessage());
        }
    }

    /** Stops writing (the log-files setting). */
    static synchronized void stopFiles() {
        if (file == null) return;
        try {
            file.close();
        } catch (IOException ignored) {
        }
        file = null;
    }

    private static void write(String line) {
        if (file == null) return;
        try {
            file.write("[" + CLOCK.format(new Date()) + "] " + line + "\n");
            file.flush();
        } catch (IOException e) {
            file = null; // do not fail on every line
        }
    }

    private static void archive(Path dir, Path latest) throws IOException {
        if (Files.size(latest) == 0) return;
        String day = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
                .format(new Date(Files.getLastModifiedTime(latest).toMillis()));
        int n = 1;
        while (Files.exists(dir.resolve(day + "-" + n + ".log.gz"))) n++;
        String name = day + "-" + n + ".log";
        Path gz = dir.resolve(name + ".gz");
        Path part = dir.resolve(name + ".gz.part");
        // Written by hand so that the file name is stored inside, as the vanilla server's are
        CRC32 crc = new CRC32();
        long size = 0;
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(part));
             InputStream in = Files.newInputStream(latest)) {
            long t = Files.getLastModifiedTime(latest).toMillis() / 1000;
            out.write(new byte[] {0x1f, (byte) 0x8b, 8, 8, (byte) t, (byte) (t >> 8), (byte) (t >> 16), (byte) (t >> 24), 0, (byte) 255});
            out.write(name.getBytes(StandardCharsets.ISO_8859_1));
            out.write(0);
            Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
            DeflaterOutputStream z = new DeflaterOutputStream(out, d);
            byte[] b = new byte[65536];
            for (int r; (r = in.read(b)) > 0;) {
                crc.update(b, 0, r);
                size += r;
                z.write(b, 0, r);
            }
            z.finish();
            d.end();
            long c = crc.getValue();
            out.write(new byte[] {(byte) c, (byte) (c >> 8), (byte) (c >> 16), (byte) (c >> 24),
                (byte) size, (byte) (size >> 8), (byte) (size >> 16), (byte) (size >> 24)});
        }
        Files.move(part, gz);
        Files.delete(latest);
    }

    static void install() {
        final PrintStream console = System.out;
        OutputStream tee = new OutputStream() {
            private final ByteArrayOutputStream line = new ByteArrayOutputStream();

            public synchronized void write(int b) throws IOException {
                console.write(b);
                if (b == '\n') {
                    add(line.toString().replace("\r", ""));
                    line.reset();
                    console.flush();
                } else {
                    line.write(b);
                }
            }
        };
        PrintStream p = new PrintStream(tee, true);
        System.setOut(p);
        System.setErr(p);
    }

    private static synchronized void add(String line) {
        lines.add(line);
        write(line);
        if (lines.size() > 500) lines.removeFirst();
        if (listener != null) listener.accept(line);
    }

    static synchronized void listen(Consumer<String> c) {
        listener = c;
        for (String s : lines) c.accept(s);
    }

    static synchronized List<String> recent() {
        return new ArrayList<String>(lines);
    }
}
