package mcauthd;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;

/** The server's RSA key pair, used to sign profile properties. */
final class Keys {
    private final PrivateKey privateKey;
    final String publicBase64;

    private Keys(PrivateKey priv, PublicKey pub) {
        privateKey = priv;
        publicBase64 = Base64.getEncoder().encodeToString(pub.getEncoded());
    }

    static Keys loadOrCreate(Path dir) throws IOException, GeneralSecurityException {
        Path file = dir.resolve("signing.key");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (Files.exists(file)) {
            List<String> lines = Files.readAllLines(file, StandardCharsets.US_ASCII);
            return new Keys(
                kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(lines.get(0)))),
                kf.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(lines.get(1)))));
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(4096);
        KeyPair pair = g.generateKeyPair();
        String text = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()) + "\n"
                    + Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()) + "\n";
        Files.write(file, text.getBytes(StandardCharsets.US_ASCII));
        return new Keys(pair.getPrivate(), pair.getPublic());
    }

    String sign(String value) {
        return sign(value.getBytes(StandardCharsets.US_ASCII));
    }

    String sign(byte[] value) {
        try {
            Signature s = Signature.getInstance("SHA1withRSA");
            s.initSign(privateKey);
            s.update(value);
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
