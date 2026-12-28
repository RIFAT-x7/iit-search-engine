import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Small UTF-8 form reader that keeps password values in clearable buffers. */
final class BoundedAuthForm implements AutoCloseable {
    private static final int LIMIT = 8192;
    private final Map<String, char[]> values = new HashMap<>();

    static BoundedAuthForm read(HttpExchange exchange) throws IOException {
        String type = AuthorizationHttp.single(exchange, "Content-Type");
        if (type == null || !(type.equalsIgnoreCase("application/x-www-form-urlencoded")
                || type.equalsIgnoreCase("application/x-www-form-urlencoded; charset=UTF-8"))
                || exchange.getRequestHeaders().containsKey("Content-Encoding")) {
            throw new Invalid(415);
        }
        byte[] raw = exchange.getRequestBody().readNBytes(LIMIT + 1);
        var form = new BoundedAuthForm();
        boolean parsed = false;
        try {
            if (raw.length > LIMIT) { throw new Invalid(413); }
            int start = 0;
            while (start < raw.length) {
                int end = start;
                int delimiter = -1;
                while (end < raw.length && raw[end] != '&') {
                    if (raw[end] == '=' && delimiter < 0) { delimiter = end; }
                    end++;
                }
                if (delimiter <= start || delimiter - start > 16 || (end == raw.length - 1 && raw[end] == '&')) {
                    throw new Invalid(400);
                }
                String key = new String(raw, start, delimiter - start, StandardCharsets.US_ASCII);
                if (!key.matches("[a-z]+") || form.values.containsKey(key)) { throw new Invalid(400); }
                form.values.put(key, decode(raw, delimiter + 1, end));
                start = end + 1;
            }
            parsed = true;
            return form;
        } finally {
            Arrays.fill(raw, (byte) 0);
            if (!parsed) { form.close(); }
        }
    }

    private static char[] decode(byte[] raw, int start, int end) throws Invalid {
        byte[] decoded = new byte[end - start];
        CharBuffer chars = null;
        try {
            int length = 0;
            for (int i = start; i < end; i++) {
                int b = raw[i] & 0xff;
                if (b == '%') {
                    if (i + 2 >= end) { throw new Invalid(400); }
                    int first = Character.digit((char) (raw[++i] & 0xff), 16);
                    int second = Character.digit((char) (raw[++i] & 0xff), 16);
                    if (first < 0 || second < 0) { throw new Invalid(400); }
                    b = 16 * first + second;
                } else if (b == '+') {
                    b = ' ';
                }
                decoded[length++] = (byte) b;
            }
            chars = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(decoded, 0, length));
            char[] value = new char[chars.remaining()];
            chars.get(value);
            return value;
        } catch (CharacterCodingException malformed) {
            throw new Invalid(400);
        } finally {
            Arrays.fill(decoded, (byte) 0);
            if (chars != null && chars.hasArray()) { Arrays.fill(chars.array(), '\0'); }
        }
    }

    void require(String... fields) throws Invalid {
        if (!values.keySet().equals(Set.of(fields))) { throw new Invalid(400); }
    }

    String text(String field) throws Invalid {
        char[] value = values.get(field);
        if (value == null) { throw new Invalid(400); }
        return new String(value);
    }

    char[] password() { return values.get("password"); }

    @Override public void close() {
        values.values().forEach(value -> Arrays.fill(value, '\0'));
        values.clear();
    }

    static final class Invalid extends IOException {
        final int status;
        Invalid(int status) { this.status = status; }
    }
}
