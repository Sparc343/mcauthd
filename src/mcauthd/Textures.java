package mcauthd;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Iterator;

/** Skin and cape files, stored as data/textures/<sha256>. */
final class Textures {
    private final Config cfg;
    private final Store store;
    private Path dir() {
        return cfg.dataDir.resolve("textures");
    }

    Textures(Config cfg, Store store) {
        this.cfg = cfg;
        this.store = store;
    }

    /** Checks the size before decoding, then re-writes the PNG so only pixels are kept. */
    private String save(byte[] png, boolean skin) throws IOException {
        BufferedImage img;
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(png))) {
            Iterator<ImageReader> it = ImageIO.getImageReaders(in);
            if (!it.hasNext()) throw new IllegalArgumentException("Not a PNG image.");
            ImageReader r = it.next();
            try {
                r.setInput(in);
                if (!r.getFormatName().equalsIgnoreCase("png")) throw new IllegalArgumentException("Not a PNG image.");
                int w = r.getWidth(0), h = r.getHeight(0);
                boolean ok = w == 64 && (h == 32 || (skin && h == 64));
                if (!ok) {
                    throw new IllegalArgumentException(skin ? "Skins must be 64x64 or 64x32." : "Capes must be 64x32.");
                }
                img = r.read(0);
            } finally {
                r.dispose();
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        byte[] clean = out.toByteArray();
        try {
            StringBuilder name = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(clean)) name.append(String.format("%02x", b & 255));
            Files.createDirectories(dir());
            Files.write(dir().resolve(name.toString()), clean);
            return name.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String defaultKey, defaultName;

    /** The skin to show: the player's own, else the server default, else null. */
    String skinOf(Store.User u) {
        if (!cfg.skins) return null;
        if (u.skin != null) return u.skin;
        return cfg.defaultSkin ? defaultSkin() : null;
    }

    private synchronized String defaultSkin() {
        try {
            Path own = cfg.defaultSkinFile.isEmpty() ? null : cfg.file.getParent().resolve(cfg.defaultSkinFile);
            boolean usable = own != null && Files.isRegularFile(own) && Files.size(own) <= 65536;
            // Reload when the setting, the file or the data folder changes
            String key = dir() + "|" + own + "|" + (usable ? Files.getLastModifiedTime(own).toMillis() : 0);
            if (key.equals(defaultKey) && Files.exists(dir().resolve(defaultName))) return defaultName;
            String name = null;
            if (usable) {
                try {
                    name = save(Files.readAllBytes(own), true);
                } catch (IllegalArgumentException e) {
                    System.out.println("default-skin-file: " + e.getMessage() + " Using the built-in skin.");
                }
            } else if (own != null) {
                System.out.println("default-skin-file is missing or over 64 KB; using the built-in skin.");
            }
            if (name == null) {
                try (InputStream in = Textures.class.getResourceAsStream("/skin/default-skin.png")) {
                    name = save(Http.readAll(in, 65536), true);
                }
            }
            defaultKey = key;
            defaultName = name;
            return name;
        } catch (IOException | InvalidPathException e) {
            System.out.println("Could not load the default skin: " + e.getMessage());
            return null;
        }
    }

    void setSkin(Store.User u, byte[] png, boolean slim) throws IOException {
        if (!cfg.skins) throw new IllegalArgumentException("Skins are turned off.");
        store.setSkin(u, save(png, true), slim);
    }

    void setCape(Store.User u, byte[] png) throws IOException {
        if (!cfg.capes) throw new IllegalArgumentException("Capes are turned off.");
        store.setCape(u, save(png, false));
    }

    byte[] read(String name) throws IOException {
        if (!name.matches("[0-9a-f]{64}")) return null;
        Path p = dir().resolve(name);
        return Files.exists(p) ? Files.readAllBytes(p) : null;
    }

    String url(String name) {
        return cfg.baseUrl + "/texture/" + name;
    }

    /** The "textures" object inside a profile property. */
    JsonObject property(Store.User u) {
        JsonObject o = new JsonObject();
        String skin = skinOf(u);
        if (skin != null) {
            JsonObject s = new JsonObject();
            s.addProperty("url", url(skin));
            if (u.slim) {
                JsonObject m = new JsonObject();
                m.addProperty("model", "slim");
                s.add("metadata", m);
            }
            o.add("SKIN", s);
        }
        if (cfg.capes && u.cape != null) {
            JsonObject c = new JsonObject();
            c.addProperty("url", url(u.cape));
            o.add("CAPE", c);
        }
        return o;
    }

    /** Skin or cape list in the /minecraft/profile response. */
    JsonArray list(Store.User u, boolean skin) {
        JsonArray a = new JsonArray();
        String name = skin ? skinOf(u) : (cfg.capes ? u.cape : null);
        if (name != null) {
            JsonObject o = new JsonObject();
            o.addProperty("id", u.id);
            o.addProperty("state", "ACTIVE");
            o.addProperty("url", url(name));
            if (skin) o.addProperty("variant", u.slim ? "SLIM" : "CLASSIC");
            else o.addProperty("alias", "Cape");
            a.add(o);
        }
        return a;
    }
}
