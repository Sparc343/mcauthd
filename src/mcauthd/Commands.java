package mcauthd;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Commands typed at the console or in the window. */
final class Commands {
    private final Store store;
    private final Textures textures;
    private final Runnable stop;

    private final McServer mc;
    private final Config cfg;

    private final Runnable restart;

    private final Admin.Control control;

    Commands(Store store, Textures textures, Runnable stop, Runnable restart, Config cfg, Admin.Control control) {
        this.cfg = cfg;
        this.control = control;
        this.restart = restart;
        this.mc = control.mc();
        this.store = store;
        this.textures = textures;
        this.stop = stop;
    }

    synchronized void run(String line) {
        String[] a = line.trim().split("\\s+", 3);
        String cmd = a[0].toLowerCase(java.util.Locale.ROOT);
        try {
            if (cmd.isEmpty()) return;
            if (cmd.equals("mc")) {
                System.out.println(mc.console(line.trim().substring(2).trim()));
                return;
            }
            if (cmd.equals("backup") || cmd.equals("backups") || cmd.equals("delbackup") || cmd.equals("restore")) {
                backup(cmd, line.trim().split("\\s+"));
                return;
            }
            if (cmd.equals("adduser") && a.length == 3) System.out.println(store.addUser(a[1], a[2]));
            else if (cmd.equals("passwd") && a.length == 3) System.out.println(store.setPassword(a[1], a[2]));
            else if (cmd.equals("deluser") && a.length == 2) System.out.println(store.deleteUser(a[1]));
            else if (cmd.equals("invite") && a.length <= 2) {
                Store.Invite i = Invites.create(cfg, store, null, a.length == 2 ? a[1] : "10080");
                String base = Invites.publicBase(cfg);
                System.out.println("Invite code: " + i.code + "\n" + (base.isEmpty() ? cfg.baseUrl : base)
                        + "/register?invite=" + i.code);
            }
            else if (cmd.equals("invites")) {
                for (com.google.gson.JsonElement e : Invites.list(cfg, store, null)) {
                    com.google.gson.JsonObject o = e.getAsJsonObject();
                    System.out.println(o.get("code").getAsString() + "  " + o.get("status").getAsString()
                            + "  by " + o.get("by").getAsString());
                }
            }
            else if (cmd.equals("uninvite") && a.length == 2) {
                Invites.revoke(store, null, a[1]);
                System.out.println("Invite removed.");
            }
            else if (cmd.equals("list")) for (String s : store.names()) System.out.println(s);
            else if (cmd.equals("stop")) stop.run();
            else if (cmd.equals("restart")) restart.run();
            else if ((cmd.equals("admin") || cmd.equals("unadmin")) && a.length == 2) {
                Store.User u = store.byName(a[1]);
                if (u == null) System.out.println("No such user.");
                else {
                    store.setAdmin(u, cmd.equals("admin"));
                    System.out.println(u.name + (u.admin ? " is now an administrator." : " is no longer an administrator."));
                }
            }
            else if ((cmd.equals("skin") || cmd.equals("cape")) && a.length == 3) texture(cmd, a[1], a[2]);
            else if ((cmd.equals("unskin") || cmd.equals("uncape")) && a.length == 2) {
                Store.User u = store.byName(a[1]);
                if (u == null) System.out.println("No such user.");
                else {
                    if (cmd.equals("unskin")) store.setSkin(u, null, false); else store.setCape(u, null);
                    System.out.println("Removed.");
                }
            } else {
                System.out.println("Commands: adduser <name> <password> | passwd <name> <password> | deluser <name>"
                        + " | list | admin <name> | unadmin <name>\n  skin <name> <file.png> [slim] | cape <name> <file.png> | unskin <name>"
                        + " | uncape <name> | restart | stop\n"
                        + "  invite [minutes, 0 = never] | invites | uninvite <code>\n"
                        + "  mc start | mc stop | mc restart | mc status | mc kill | mc <server command>\n"
                        + "  backup [accounts] [settings] [world] (nothing = all) | backups | delbackup <file>\n"
                        + "  restore <file> [accounts] [settings] [world] [nobackup]");
            }
        } catch (IOException | IllegalArgumentException | IllegalStateException | SecurityException e) {
            System.out.println("Failed: " + e.getMessage());
        }
    }

    private void backup(String cmd, String[] a) throws IOException {
        Backups backups = control.backups();
        List<String> words = new ArrayList<String>();
        for (int i = 1; i < a.length; i++) words.add(a[i].toLowerCase(java.util.Locale.ROOT));
        if (cmd.equals("backup")) {
            backups.start(words.isEmpty() || words.equals(Arrays.asList("all")) ? Backups.PARTS : words);
            System.out.println("Backup started.");
        } else if (cmd.equals("backups")) {
            com.google.gson.JsonArray list = backups.list();
            if (list.size() == 0) System.out.println("No backups in " + backups.folder());
            for (com.google.gson.JsonElement e : list) {
                com.google.gson.JsonObject o = e.getAsJsonObject();
                System.out.println(o.get("name").getAsString() + "  " + Backups.size(o.get("size").getAsLong()));
            }
        } else if (words.isEmpty()) {
            System.out.println("Name a backup; type backups to list them.");
        } else if (cmd.equals("delbackup")) {
            backups.delete(a[1]);
        } else {
            words.remove(0);
            boolean first = !words.remove("nobackup");
            // Nothing named means everything the file holds
            backups.restore(a[1], words.isEmpty() ? Backups.partsOf(a[1]) : words, first, false, control);
            System.out.println("Restore started.");
        }
    }

    private void texture(String cmd, String name, String rest) throws IOException {
        Store.User u = store.byName(name);
        if (u == null) {
            System.out.println("No such user.");
            return;
        }
        boolean slim = cmd.equals("skin") && rest.endsWith(" slim");
        if (slim) rest = rest.substring(0, rest.length() - 5).trim();
        Path file = Paths.get(rest.replaceAll("^\"|\"$", ""));
        if (!Files.isRegularFile(file) || Files.size(file) > 65536) {
            System.out.println("No such file, or it is over 64 KB: " + file);
            return;
        }
        if (cmd.equals("skin")) textures.setSkin(u, Files.readAllBytes(file), slim);
        else textures.setCape(u, Files.readAllBytes(file));
        System.out.println("Saved.");
    }
}
