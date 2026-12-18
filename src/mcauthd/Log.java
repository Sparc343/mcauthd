package mcauthd;

import java.io.*;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.function.Consumer;

/** Copies everything printed into a short history for the window and the admin page. */
final class Log {
    private static final LinkedList<String> lines = new LinkedList<String>();
    private static Consumer<String> listener;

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
