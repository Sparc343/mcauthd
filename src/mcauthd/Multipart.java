package mcauthd;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Just enough multipart/form-data for a small upload: part name to part bytes. */
final class Multipart {
    static Map<String, byte[]> parse(String contentType, byte[] body) {
        Matcher b = Pattern.compile("boundary=\"?([^\";,]+)").matcher(contentType == null ? "" : contentType);
        if (!b.find()) throw new IllegalArgumentException("Not a multipart upload.");
        // ISO-8859-1 maps every byte to one character, so the file survives the round trip
        String text = "\r\n" + new String(body, StandardCharsets.ISO_8859_1);
        String[] pieces = text.split(Pattern.quote("\r\n--" + b.group(1)));
        Map<String, byte[]> parts = new HashMap<String, byte[]>();
        Pattern name = Pattern.compile("(?i)content-disposition:[^\r\n]*[; ]name=\"([^\"]*)\"");
        for (String piece : pieces) {
            int split = piece.indexOf("\r\n\r\n");
            if (split < 0) continue;
            Matcher n = name.matcher(piece.substring(0, split));
            if (n.find()) parts.put(n.group(1), piece.substring(split + 4).getBytes(StandardCharsets.ISO_8859_1));
        }
        return parts;
    }
}
