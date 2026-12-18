package mcauthd;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.*;
import java.util.function.Consumer;

/** A console window like the Minecraft server's: status on the left, log and command line on the right. */
final class Window {
    private final JTextArea log = new JTextArea();
    private final DefaultListModel<String> accounts = new DefaultListModel<String>();
    private final JLabel memory = new JLabel();
    private final JTextField input = new JTextField();
    private final JFrame frame = new JFrame("mcauthd server");
    private volatile Consumer<String> onCommand;
    private volatile Runnable onClose = new Runnable() {
        public void run() { System.exit(0); }
    };

    Window() {
        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        input.setEnabled(false);
        input.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                final String line = input.getText();
                input.setText("");
                final Consumer<String> c = onCommand;
                // Off the UI thread: hashing a password takes a moment
                if (c != null) new Thread(new Runnable() {
                    public void run() { c.accept(line); }
                }).start();
            }
        });

        JPanel stats = new JPanel(new BorderLayout());
        stats.setBorder(new TitledBorder("Status"));
        stats.add(memory, BorderLayout.NORTH);
        JPanel people = new JPanel(new BorderLayout());
        people.setBorder(new TitledBorder("Accounts"));
        people.add(new JScrollPane(new JList<String>(accounts)), BorderLayout.CENTER);
        JPanel left = new JPanel(new BorderLayout());
        left.setPreferredSize(new Dimension(230, 0));
        left.add(stats, BorderLayout.NORTH);
        left.add(people, BorderLayout.CENTER);

        JPanel right = new JPanel(new BorderLayout());
        right.setBorder(new TitledBorder("Log and console"));
        right.add(new JScrollPane(log), BorderLayout.CENTER);
        right.add(input, BorderLayout.SOUTH);

        frame.add(left, BorderLayout.WEST);
        frame.add(right, BorderLayout.CENTER);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            public void windowClosing(WindowEvent e) { onClose.run(); }
        });
        frame.setSize(900, 520);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        Log.listen(new Consumer<String>() {
            public void accept(String line) { append(line + "\n"); }
        });
    }

    private void append(final String text) {
        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                log.append(text.replace("\r", ""));
                int extra = log.getLineCount() - 2000;
                if (extra > 0) {
                    try {
                        log.replaceRange("", 0, log.getLineEndOffset(extra - 1));
                    } catch (javax.swing.text.BadLocationException ignored) {
                    }
                }
                log.setCaretPosition(log.getDocument().getLength());
            }
        });
    }

    void ready(final Store store, Consumer<String> commands, final Runnable stop, final Config cfg) {
        onCommand = commands;
        onClose = new Runnable() {
            public void run() {
                if (JOptionPane.showConfirmDialog(frame, "Stop the auth server?", "mcauthd",
                        JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) stop.run();
            }
        };
        input.setEnabled(true);
        input.requestFocusInWindow();
        ActionListener tick = new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                Runtime r = Runtime.getRuntime();
                memory.setText("<html>" + cfg.baseUrl + "<br>Memory: "
                        + ((r.totalMemory() - r.freeMemory()) >> 20) + " MB</html>");
                java.util.List<String> names = store.names();
                if (names.size() != accounts.size()) {
                    accounts.clear();
                    for (String s : names) accounts.addElement(s.split("  ")[0]);
                }
            }
        };
        tick.actionPerformed(null);
        new javax.swing.Timer(1000, tick).start();
    }
}
