package mcauthd;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Accounts and access tokens, kept in one JSON file. All public methods are thread-safe. */
final class Store {
    static final class User {
        String id;      // UUID without dashes
        String name;
        String salt;
        String hash;
        String skin;    // texture file name (SHA-256), or null
        boolean slim;
        String cape;
        boolean admin;
        boolean disabled;
    }

    static final class Invite {
        String code;
        String by;      // user id of the maker, or CONSOLE
        long created;
        long expires;   // 0 = never
        String usedBy;  // name of the account made with it, or null

        boolean open() {
            return usedBy == null && (expires == 0 || System.currentTimeMillis() < expires);
        }
    }

    static final String CONSOLE = "console";

    static final class Token {
        String userId;
        String clientToken;
        long expires;
    }

    private static final class Data {
        Map<String, User> users = new LinkedHashMap<String, User>();    // key: lower-case name
        Map<String, Token> tokens = new LinkedHashMap<String, Token>(); // key: access token
        Map<String, Invite> invites = new LinkedHashMap<String, Invite>(); // key: code
    }

    private static final long TOKEN_LIFE_MS = 30L * 24 * 60 * 60 * 1000;
    private static final int ITERATIONS = 120000;

    private Path file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final SecureRandom random = new SecureRandom();
    private Data data = new Data();

    Store(Path dir) throws IOException {
        open(dir);
    }

    /** Switches to the accounts in another folder; does nothing if it is the one already open. */
    synchronized void open(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path next = dir.resolve("accounts.json");
        if (next.equals(file)) return;
        Data loaded = null;
        if (Files.exists(next)) {
            try (Reader r = Files.newBufferedReader(next, StandardCharsets.UTF_8)) {
                loaded = gson.fromJson(r, Data.class);
            }
        }
        file = next;
        data = loaded != null ? loaded : new Data();
    }

    /** Reads accounts.json again after it has been replaced. */
    synchronized void reload() throws IOException {
        Path current = file;
        file = null;
        open(current.getParent());
    }

    /** After a restore: old sign-ins and used or revoked invites must not come back to life. */
    synchronized void dropSessions() {
        data.tokens.clear();
        for (Iterator<Invite> i = data.invites.values().iterator(); i.hasNext();) {
            if (i.next().usedBy == null) i.remove();
        }
        if (Files.exists(file)) save();
    }

    private void save() {
        try {
            Path tmp = file.resolveSibling("accounts.json.tmp");
            Files.write(tmp, gson.toJson(data).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static String hash(String password, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256);
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return Base64.getEncoder().encodeToString(f.generateSecret(spec).getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private void setPasswordOn(User u, String password) {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        u.salt = Base64.getEncoder().encodeToString(salt);
        u.hash = hash(password, salt);
    }

    synchronized String addUser(String name, String password) {
        if (!name.matches("[A-Za-z0-9_]{3,16}")) return "Names are 3-16 letters, digits or _.";
        if (password.length() < 8) return "Password must be at least 8 characters.";
        if (data.users.containsKey(key(name))) return "That name is taken.";
        User u = new User();
        u.id = UUID.randomUUID().toString().replace("-", "");
        u.name = name;
        setPasswordOn(u, password);
        data.users.put(key(name), u);
        save();
        return "Added " + name + " (" + u.id + ")";
    }

    synchronized Invite createInvite(String by, long expires) {
        byte[] b = new byte[16];
        random.nextBytes(b);
        Invite i = new Invite();
        i.code = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        i.by = by;
        i.created = System.currentTimeMillis();
        i.expires = expires;
        data.invites.put(i.code, i);
        save();
        return i;
    }

    synchronized Invite invite(String code) {
        return data.invites.get(code);
    }

    synchronized List<Invite> invites() {
        return new ArrayList<Invite>(data.invites.values());
    }

    synchronized void removeInvite(String code) {
        if (data.invites.remove(code) != null) save();
    }

    /** Creates the account and uses up the invite in one step, so it cannot be used twice. */
    synchronized String addInvitedUser(String name, String password, String code) {
        Invite i = data.invites.get(code);
        if (i == null || !i.open()) return "That invite has been used or has expired.";
        String result = addUser(name, password);
        if (result.startsWith("Added ")) {
            i.usedBy = name;
            save();
        }
        return result;
    }

    synchronized String setPassword(String name, String password) {
        User u = data.users.get(key(name));
        if (u == null) return "No such user.";
        if (password.length() < 8) return "Password must be at least 8 characters.";
        setPasswordOn(u, password);
        dropTokens(u.id);
        save();
        return "Password changed.";
    }

    synchronized String deleteUser(String name) {
        User u = data.users.remove(key(name));
        if (u == null) return "No such user.";
        dropTokens(u.id);
        // Invites they made go with them
        for (Iterator<Invite> i = data.invites.values().iterator(); i.hasNext();) {
            if (i.next().by.equals(u.id)) i.remove();
        }
        save();
        return "Deleted " + u.name;
    }

    synchronized List<String> names() {
        List<String> out = new ArrayList<String>();
        for (User u : data.users.values()) out.add(u.name + "  " + u.id);
        return out;
    }

    synchronized User checkPassword(String name, String password) {
        User u = data.users.get(key(name));
        if (u == null || u.disabled) return null;
        String h = hash(password, Base64.getDecoder().decode(u.salt));
        return MessageDigest.isEqual(h.getBytes(StandardCharsets.UTF_8),
                u.hash.getBytes(StandardCharsets.UTF_8)) ? u : null;
    }

    synchronized List<User> all() {
        return new ArrayList<User>(data.users.values());
    }

    synchronized void setAdmin(User u, boolean admin) {
        u.admin = admin;
        save();
    }

    synchronized void setDisabled(User u, boolean disabled) {
        u.disabled = disabled;
        if (disabled) dropTokens(u.id);
        save();
    }

    /** Keeps the UUID, so the player's world data stays with them on an online-mode server. */
    synchronized String rename(User u, String name) {
        if (!name.matches("[A-Za-z0-9_]{3,16}")) return "Names are 3-16 letters, digits or _.";
        User other = data.users.get(key(name));
        if (other != null && other != u) return "That name is taken.";
        data.users.remove(key(u.name));
        u.name = name;
        data.users.put(key(name), u);
        dropTokens(u.id);
        save();
        return "Renamed.";
    }

    synchronized void setSkin(User u, String hash, boolean slim) {
        u.skin = hash;
        u.slim = hash != null && slim;
        save();
    }

    synchronized void setCape(User u, String hash) {
        u.cape = hash;
        save();
    }

    synchronized User byName(String name) {
        return data.users.get(key(name));
    }

    synchronized User byId(String id) {
        String want = id.replace("-", "");
        for (User u : data.users.values()) if (u.id.equalsIgnoreCase(want)) return u;
        return null;
    }

    synchronized String issueToken(User u, String clientToken) {
        long now = System.currentTimeMillis();
        for (Iterator<Token> it = data.tokens.values().iterator(); it.hasNext();) {
            if (it.next().expires < now) it.remove();
        }
        byte[] b = new byte[32];
        random.nextBytes(b);
        String access = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        Token t = new Token();
        t.userId = u.id;
        t.clientToken = clientToken;
        t.expires = now + TOKEN_LIFE_MS;
        data.tokens.put(access, t);
        save();
        return access;
    }

    synchronized Token token(String access) {
        Token t = access == null ? null : data.tokens.get(access);
        return t == null || t.expires < System.currentTimeMillis() ? null : t;
    }

    synchronized void revoke(String access) {
        if (data.tokens.remove(access) != null) save();
    }

    synchronized void revokeAll(User u) {
        dropTokens(u.id);
        save();
    }

    private void dropTokens(String userId) {
        for (Iterator<Token> it = data.tokens.values().iterator(); it.hasNext();) {
            if (it.next().userId.equals(userId)) it.remove();
        }
    }
}
