import org.bouncycastle.asn1.pkcs.Pfx;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayInputStream;
import java.io.Console;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Collections;

/** Loads one operator-provisioned server identity. JSSE handles TLS and client trust. */
final class TlsIdentity {
    private static final int MAX_PASSWORD = 256;
    private static final int MAX_KEYSTORE = 1024 * 1024;
    private static final String SERVER_AUTH = "1.3.6.1.5.5.7.3.1";

    private TlsIdentity() {}

    record Loaded(SSLContext context, String keyAlgorithm) {}

    static Loaded load(Path keystore, Path passwordFile, String host, boolean ip)
            throws IOException, GeneralSecurityException {
        byte[] encoded = readPrivateFile(keystore, MAX_KEYSTORE);
        char[] password = null;
        try {
            if (Pfx.getInstance(encoded).getMacData() == null) {
                throw invalid("The PKCS12 keystore must include integrity protection.");
            }
            password = passwordFile == null ? consolePassword() : filePassword(passwordFile);
            validatePassword(password);
            KeyStore source = KeyStore.getInstance("PKCS12");
            source.load(new ByteArrayInputStream(encoded), password);
            String alias = null;
            for (String candidate : Collections.list(source.aliases())) {
                if (source.entryInstanceOf(candidate, KeyStore.PrivateKeyEntry.class)) {
                    if (alias != null) { throw invalid("The PKCS12 keystore contains multiple private keys."); }
                    alias = candidate;
                }
            }
            if (alias == null || !(source.getKey(alias, password) instanceof PrivateKey privateKey)) {
                throw invalid("The server private key cannot be recovered.");
            }
            var certificates = source.getCertificateChain(alias);
            if (certificates == null || certificates.length == 0 || certificates.length > 10) {
                throw invalid("The server certificate chain is missing or exceeds the supported length.");
            }
            X509Certificate[] chain = new X509Certificate[certificates.length];
            for (int i = 0; i < certificates.length; i++) {
                if (!(certificates[i] instanceof X509Certificate certificate)) {
                    throw invalid("The server certificate chain must use X.509.");
                }
                certificate.checkValidity();
                chain[i] = certificate;
            }
            validateChain(chain);
            String algorithm = validateLeaf(chain[0], host, ip, privateKey);
            // Offer only the validated identity, even if the source has extra certificate entries.
            KeyStore selected = KeyStore.getInstance("PKCS12");
            selected.load(null, null);
            selected.setKeyEntry("server", privateKey, password, chain);
            KeyManagerFactory keysForTls = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keysForTls.init(selected, password);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keysForTls.getKeyManagers(), null, null);
            return new Loaded(context, algorithm);
        } finally {
            Arrays.fill(encoded, (byte) 0);
            if (password != null) { Arrays.fill(password, '\0'); }
        }
    }

    private static void validateChain(X509Certificate[] chain) throws GeneralSecurityException {
        for (int i = 1; i < chain.length; i++) {
            X509Certificate subject = chain[i - 1];
            X509Certificate issuer = chain[i];
            boolean[] usage = issuer.getKeyUsage();
            if (!subject.getIssuerX500Principal().equals(issuer.getSubjectX500Principal())
                    || issuer.getBasicConstraints() < 0 || (usage != null && (usage.length <= 5 || !usage[5]))) {
                throw invalid("The server certificate chain has an invalid issuer.");
            }
            subject.verify(issuer.getPublicKey());
        }
        X509Certificate last = chain[chain.length - 1];
        if (last.getSubjectX500Principal().equals(last.getIssuerX500Principal())) {
            last.verify(last.getPublicKey());
        } else if (chain.length == 1) {
            throw invalid("A CA-issued server certificate requires its issuer chain in the keystore.");
        }
    }

    private static String validateLeaf(X509Certificate leaf, String host, boolean ip, PrivateKey key)
            throws GeneralSecurityException {
        var extendedUsage = leaf.getExtendedKeyUsage();
        boolean[] usage = leaf.getKeyUsage();
        if (leaf.getBasicConstraints() >= 0 || extendedUsage == null || !extendedUsage.contains(SERVER_AUTH)
                || usage == null || usage.length == 0 || !usage[0]) {
            throw invalid("The certificate must be a server leaf with serverAuth and digitalSignature.");
        }
        var names = leaf.getSubjectAlternativeNames();
        if (names == null || names.stream().noneMatch(name -> name.size() >= 2
                && Integer.valueOf(ip ? 7 : 2).equals(name.get(0))
                && name.get(1) instanceof String value && host.equalsIgnoreCase(value))) {
            throw invalid("The certificate SAN does not match the configured HTTPS host.");
        }
        String algorithm;
        String signature;
        switch (leaf.getPublicKey()) {
            case RSAPublicKey rsa when rsa.getModulus().bitLength() >= 2048 -> {
                algorithm = "RSA";
                signature = "SHA256withRSA";
            }
            case ECPublicKey ec when ec.getParams().getCurve().getField().getFieldSize() >= 256 -> {
                algorithm = "ECDSA";
                signature = "SHA256withECDSA";
            }
            default -> throw invalid("The certificate must use an RSA key of at least 2048 bits or a supported EC key.");
        }
        byte[] challenge = "IIT HTTPS identity validation".getBytes(StandardCharsets.US_ASCII);
        Signature proof = Signature.getInstance(signature);
        proof.initSign(key);
        proof.update(challenge);
        byte[] signed = proof.sign();
        proof.initVerify(leaf);
        proof.update(challenge);
        if (!proof.verify(signed)) {
            throw invalid("The server certificate and private key do not match.");
        }
        return algorithm;
    }

    private static char[] consolePassword() throws IOException {
        Console console = System.console();
        if (console == null || !console.isTerminal()) {
            throw new IOException("HTTPS requires an interactive terminal or a configured password file.");
        }
        return console.readPassword("HTTPS keystore password: ");
    }

    private static char[] filePassword(Path file) throws IOException {
        byte[] contents = readPrivateFile(file, MAX_PASSWORD * 4 + 2);
        CharBuffer decoded = null;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(contents));
            int length = decoded.remaining();
            if (length > 0 && decoded.get(length - 1) == '\n') {
                length--;
                if (length > 0 && decoded.get(length - 1) == '\r') { length--; }
            }
            char[] password = new char[length];
            decoded.get(password);
            return password;
        } finally {
            Arrays.fill(contents, (byte) 0);
            if (decoded != null && decoded.hasArray()) { Arrays.fill(decoded.array(), '\0'); }
        }
    }

    private static void validatePassword(char[] password) throws IOException {
        if (password == null || password.length == 0 || password.length > MAX_PASSWORD) {
            throw new IOException("Invalid HTTPS keystore password input.");
        }
        for (char character : password) {
            if (Character.isISOControl(character)) { throw new IOException("Invalid HTTPS keystore password input."); }
        }
    }

    private static byte[] readPrivateFile(Path path, int limit) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() == 0 || attributes.size() > limit) {
            throw new IOException("Invalid HTTPS credential file.");
        }
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")
                && Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).stream()
                .anyMatch(permission -> !permission.name().startsWith("OWNER_"))) {
            throw new IOException("HTTPS credential files must have owner-only permissions.");
        }
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = input.readNBytes(limit + 1);
            if (data.length <= limit) { return data; }
            Arrays.fill(data, (byte) 0);
            throw new IOException("HTTPS credential file exceeded its size limit.");
        }
    }

    private static GeneralSecurityException invalid(String message) {
        return new GeneralSecurityException(message);
    }
}
