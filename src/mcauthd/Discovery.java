package mcauthd;

import com.google.gson.*;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Minecraft 26.3+ asks a "discovery" URL where each service lives. Rather than hard-code
 * the layout, take Mojang's own document and rewrite the host names to point here.
 */
final class Discovery {
    private static final String[][] HOSTS = {
        {"sessionserver.mojang.com", "/session"},
        {"api.minecraftservices.com", "/services"},
        {"api.mojang.com", "/account"},
        {"authserver.mojang.com", "/auth"},
        {"textures.minecraft.net", ""},
    };

    static String load(Config cfg) {
        Path file = cfg.dataDir.resolve("discovery.json");
        try {
            if (!Files.exists(file)) {
                try {
                    download(cfg.discoverySource, file);
                } catch (Exception e) {
                    System.out.println("Could not download the discovery document (" + e.getMessage()
                            + "); using the copy inside authlib-injector.");
                }
            }
            String text = new String(Files.exists(file) ? Files.readAllBytes(file) : bundled(),
                    StandardCharsets.UTF_8);
            Set<String> untouched = new TreeSet<String>();
            JsonElement out = rewrite(JsonParser.parseString(text), cfg.baseUrl, untouched);
            if (!untouched.isEmpty()) {
                System.out.println("Discovery: these URLs still point elsewhere:");
                for (String u : untouched) System.out.println("  " + u);
            }
            return new Gson().toJson(out);
        } catch (Exception e) {
            System.out.println("Discovery document unavailable: " + e);
            System.out.println("Open " + cfg.discoverySource + " in a browser, save it as "
                    + file.toAbsolutePath() + " and restart. Needed for Minecraft 26.3 and later.");
            return null;
        }
    }

    private static byte[] bundled() throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(McServer.bundled()))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null;) {
                if (e.getName().equals("discovery_minecraftservices_com_minecraft_client.json")) {
                    return Http.readAll(zip, 1 << 20);
                }
            }
        }
        throw new IOException("No bundled discovery document");
    }

    private static void download(String source, Path file) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(source).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        try (InputStream in = c.getInputStream()) {
            byte[] body = Http.readAll(in, 1 << 20);
            JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
            Files.write(file, body);
            System.out.println("Saved discovery document to " + file);
        }
    }

    static JsonElement rewrite(JsonElement e, String base, Set<String> untouched) {
        if (e.isJsonObject()) {
            JsonObject o = new JsonObject();
            for (Map.Entry<String, JsonElement> en : e.getAsJsonObject().entrySet()) {
                o.add(en.getKey(), rewrite(en.getValue(), base, untouched));
            }
            return o;
        }
        if (e.isJsonArray()) {
            JsonArray a = new JsonArray();
            for (JsonElement item : e.getAsJsonArray()) a.add(rewrite(item, base, untouched));
            return a;
        }
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            String s = e.getAsString();
            for (String[] h : HOSTS) {
                s = s.replace("https://" + h[0], base + h[1]).replace("http://" + h[0], base + h[1]);
            }
            if (s.startsWith("http") && !s.startsWith(base)) untouched.add(s);
            return new JsonPrimitive(s);
        }
        return e;
    }
}
