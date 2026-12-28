package auth;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

public final class PasswordHasher {
    public static final int MEMORY_KIB = 19_456;
    public static final int ITERATIONS = 2;
    public static final int PARALLELISM = 1;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final String PREFIX = "$argon2id$v=19$m=" + MEMORY_KIB + ",t=" + ITERATIONS
            + ",p=" + PARALLELISM + "$";
    private static final Pattern BODY = Pattern.compile("[A-Za-z0-9+/]{22}\\$[A-Za-z0-9+/]{43}");
    private static final Base64.Encoder ENCODER = Base64.getEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getDecoder();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Semaphore WORKERS = new Semaphore(4);

    public String hash(char[] password) {
        if (!valid(password)) {
            throw new IllegalArgumentException("Password must have 12–256 UTF-16 code units and valid Unicode.");
        }
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] hash = derive(password, salt);
        try {
            return PREFIX + ENCODER.encodeToString(salt) + "$" + ENCODER.encodeToString(hash);
        } finally {
            Arrays.fill(hash, (byte) 0);
        }
    }

    public boolean verify(char[] password, String encoded) {
        if (!valid(password) || !supported(encoded)) {
            return false;
        }
        int split = PREFIX.length() + 22;
        byte[] salt = DECODER.decode(encoded.substring(PREFIX.length(), split));
        byte[] expected = DECODER.decode(encoded.substring(split + 1));
        try {
            byte[] actual = derive(password, salt);
            try {
                return MessageDigest.isEqual(actual, expected);
            } finally {
                Arrays.fill(actual, (byte) 0);
            }
        } finally {
            Arrays.fill(expected, (byte) 0);
        }
    }

    static boolean supported(String encoded) {
        if (encoded == null || encoded.length() != PREFIX.length() + 66
                || !encoded.startsWith(PREFIX) || !BODY.matcher(encoded.substring(PREFIX.length())).matches()) {
            return false;
        }
        int split = PREFIX.length() + 22;
        String salt = encoded.substring(PREFIX.length(), split);
        String hash = encoded.substring(split + 1);
        return ENCODER.encodeToString(DECODER.decode(salt)).equals(salt)
                && ENCODER.encodeToString(DECODER.decode(hash)).equals(hash);
    }

    static boolean valid(char[] password) {
        if (password == null || password.length < 12 || password.length > 256) {
            return false;
        }
        for (int i = 0; i < password.length; i++) {
            char current = password[i];
            if (Character.isHighSurrogate(current)) {
                if (++i == password.length || !Character.isLowSurrogate(password[i])) {
                    return false;
                }
            } else if (Character.isLowSurrogate(current)) {
                return false;
            }
        }
        return true;
    }

    private static byte[] derive(char[] password, byte[] salt) {
        if (!WORKERS.tryAcquire()) {
            throw new BusyException();
        }
        byte[] utf8 = null;
        try {
            utf8 = org.bouncycastle.crypto.PasswordConverter.UTF8.convert(password);
            byte[] result = new byte[HASH_BYTES];
            Argon2Parameters parameters = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withMemoryAsKB(MEMORY_KIB).withIterations(ITERATIONS).withParallelism(PARALLELISM)
                    .withSalt(salt).build();
            Argon2BytesGenerator generator = new Argon2BytesGenerator();
            generator.init(parameters);
            generator.generateBytes(utf8, result);
            return result;
        } finally {
            if (utf8 != null) {
                Arrays.fill(utf8, (byte) 0);
            }
            WORKERS.release();
        }
    }

    static final class BusyException extends IllegalStateException {
        BusyException() { super("Password hashing capacity is busy."); }
    }
}
