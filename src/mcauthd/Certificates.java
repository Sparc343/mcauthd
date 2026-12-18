package mcauthd;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;

/** Chat signing: a fresh key pair per request, vouched for with the server's key. */
final class Certificates {
    static String issue(String userId, Keys keys) throws IOException {
        KeyPairGenerator g;
        try {
            g = KeyPairGenerator.getInstance("RSA");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        g.initialize(2048);
        KeyPair pair = g.generateKeyPair();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant expires = now.plus(48, ChronoUnit.HOURS);
        byte[] der = pair.getPublic().getEncoded();

        // Signed bytes: player UUID (16), expiry in milliseconds (8), public key (DER)
        ByteBuffer b = ByteBuffer.allocate(24 + der.length);
        b.putLong(Long.parseUnsignedLong(userId.substring(0, 16), 16));
        b.putLong(Long.parseUnsignedLong(userId.substring(16), 16));
        b.putLong(expires.toEpochMilli());
        b.put(der);

        JsonObject kp = new JsonObject();
        kp.addProperty("privateKey", pem("RSA PRIVATE KEY", pair.getPrivate().getEncoded()));
        kp.addProperty("publicKey", pem("RSA PUBLIC KEY", der));
        JsonObject o = new JsonObject();
        o.add("keyPair", kp);
        o.addProperty("publicKeySignatureV2", keys.sign(b.array()));
        o.addProperty("expiresAt", expires.toString());
        o.addProperty("refreshedAfter", now.plus(36, ChronoUnit.HOURS).toString());
        return new Gson().toJson(o);
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
             + Base64.getMimeEncoder(76, new byte[] {'\n'}).encodeToString(der)
             + "\n-----END " + type + "-----\n";
    }
}
