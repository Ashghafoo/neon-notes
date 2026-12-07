package com.neon.notes.core;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure Java cryptographic primitives and codecs for the encrypted notes vault.
 * Validated with the standalone JVM test suite; see VaultCryptoTest.
 */
public final class VaultCrypto {
    public static final int KEY_BYTES = 32, NONCE_BYTES = 12, TAG_BYTES = 16,
            SALT_BYTES = 32, KDF_PBKDF2_SHA256 = 1, DEFAULT_ITERATIONS = 600_000,
            MIN_ITERATIONS = 100_000, MAX_ITERATIONS = 10_000_000,
            MAX_PASSWORD_CHARS = 1024, MAX_NOTE_ID_CHARS = 1024,
            MAX_NOTE_BYTES = 64 << 20, MAX_PBKDF2_ITERATIONS = 10_000_000,
            MIN_PBKDF2_ITERATIONS = 100_000,
            MAX_PBKDF2_PASSWORD_BYTES = 4096, MAX_PBKDF2_SALT_BYTES = 1024,
            MIN_PBKDF2_DK_BYTES = 16, MAX_PBKDF2_DK_BYTES = 64;

    private static final int VERSION = 1, ALG_AES_256_GCM = 1;
    private static final byte[] HEADER_MAGIC = ascii("NVHD"), NOTE_MAGIC = ascii("NVNT");
    private static final byte[] PWD_AAD_PREFIX = ascii("NVHD-PWD"), BIO_AAD_PREFIX = ascii("NVHD-BIO");
    private static final byte[] NOTE_INFO_PREFIX = ascii("NVNT-note-v1");
    private static final Pattern ALIAS_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private VaultCrypto() { }

    public static final class VaultException extends Exception {
        public enum Kind { INVALID_ARGUMENT, BAD_FORMAT, UNSUPPORTED_VERSION, AUTH_FAILED, CRYPTO_UNAVAILABLE }
        private final Kind kind;
        private VaultException(Kind kind, String message) { super(message); this.kind = kind; }
        private VaultException(Kind kind, String message, Throwable cause) { super(message, cause); this.kind = kind; }
        public Kind kind() { return kind; }
    }

    public static final class VaultKey implements AutoCloseable {
        private byte[] bytes;
        private VaultKey(byte[] b) { bytes = b.clone(); }
        public static VaultKey fromBytes(byte[] b) throws VaultException {
            if (b == null || b.length != KEY_BYTES) throw invalid("Vault key must be 32 bytes");
            return new VaultKey(b);
        }
        public synchronized boolean isClosed() { return bytes == null; }
        private synchronized byte[] copyForUse() {
            if (bytes == null) throw new IllegalStateException("VaultKey is closed");
            return bytes.clone();
        }
        @Override public synchronized void close() {
            if (bytes != null) { Arrays.fill(bytes, (byte) 0); bytes = null; }
        }
    }

    public static final class Header {
        private final int version, kdfId, iterations;
        private final byte[] salt, passwordWrap, biometricBlob;
        private final String biometricAlias;
        private Header(int version, int kdfId, int iterations, byte[] salt, byte[] pw, String alias, byte[] bio) {
            this.version = version; this.kdfId = kdfId; this.iterations = iterations;
            this.salt = salt.clone(); this.passwordWrap = pw.clone();
            this.biometricAlias = alias; this.biometricBlob = bio == null ? null : bio.clone();
        }
        public int version() { return version; }
        public int kdfId() { return kdfId; }
        public int iterations() { return iterations; }
        public byte[] salt() { return salt.clone(); }
        public byte[] passwordWrap() { return passwordWrap.clone(); }
        public boolean hasBiometric() { return biometricBlob != null; }
        public String biometricAlias() { return biometricAlias; }
        public byte[] biometricBlob() { return biometricBlob == null ? null : biometricBlob.clone(); }
        public byte[] encode() {
            int aliasLen = biometricAlias == null ? 0 : biometricAlias.getBytes(StandardCharsets.UTF_8).length;
            int size = 12 + salt.length + NONCE_BYTES + KEY_BYTES + TAG_BYTES;
            if (hasBiometric()) size += 1 + aliasLen + 2 + biometricBlob.length;
            ByteBuffer b = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN);
            b.put(HEADER_MAGIC).put((byte) version).put((byte) kdfId).put((byte) (hasBiometric() ? 1 : 0));
            b.put((byte) salt.length).putInt(iterations).put(salt).put(passwordWrap);
            if (hasBiometric()) b.put((byte) aliasLen).put(biometricAlias.getBytes(StandardCharsets.UTF_8))
                    .putShort((short) biometricBlob.length).put(biometricBlob);
            return b.array();
        }
        public static Header decode(byte[] data) throws VaultException {
            if (data == null) throw invalid("Header is null");
            if (data.length < 12 + 16 + 12 + 48) throw bad("Truncated header");
            ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
            byte[] magic = new byte[4]; b.get(magic);
            if (!Arrays.equals(magic, HEADER_MAGIC)) throw bad("Bad header magic");
            int version = b.get() & 255, kdf = b.get() & 255, flags = b.get() & 255, saltLen = b.get() & 255;
            if (version != VERSION || kdf != KDF_PBKDF2_SHA256) throw unsupported("Unsupported header version or KDF");
            if ((flags & ~1) != 0) throw bad("Reserved header flags are set");
            int iterations = b.getInt(); checkIterationsFormat(iterations);
            if (saltLen < 16 || saltLen > 64 || b.remaining() < saltLen + 60) throw bad("Invalid salt length or truncated wrapper");
            byte[] salt = new byte[saltLen], pw = new byte[60]; b.get(salt).get(pw);
            String alias = null; byte[] bio = null;
            if ((flags & 1) != 0) {
                if (b.remaining() < 1) throw bad("Missing biometric alias length");
                int n = b.get() & 255;
                if (n < 1 || n > 64 || b.remaining() < n + 2) throw bad("Invalid biometric alias length");
                byte[] ab = new byte[n]; b.get(ab); alias = decodeUtf8(ab, true);
                if (!ALIAS_PATTERN.matcher(alias).matches()) throw bad("Invalid biometric alias");
                int blobLen = b.getShort() & 65535;
                if (blobLen != 61 || b.remaining() != blobLen) throw bad("Invalid biometric blob length");
                bio = new byte[blobLen]; b.get(bio);
                parseBiometricBlob(bio);
            }
            if (b.hasRemaining()) throw bad("Trailing header bytes");
            return new Header(version, kdf, iterations, salt, pw, alias, bio);
        }
        public Header withBiometric(String alias, byte[] blob) throws VaultException {
            validateAlias(alias);
            parseBiometricBlob(blob);
            return new Header(version, kdfId, iterations, salt, passwordWrap, alias, blob);
        }
        public Header withoutBiometric() { return new Header(version, kdfId, iterations, salt, passwordWrap, null, null); }
    }

    public static final class NewVault {
        public final Header header; public final VaultKey key;
        private NewVault(Header h, VaultKey k) { header = h; key = k; }
    }

    public static final class BiometricBlob {
        private final byte[] iv, ciphertext;
        private BiometricBlob(byte[] iv, byte[] ciphertext) { this.iv = iv; this.ciphertext = ciphertext; }
        public byte[] iv() { return iv.clone(); }
        public byte[] ciphertext() { return ciphertext.clone(); }
        public GCMParameterSpec gcmSpec() { return new GCMParameterSpec(TAG_BYTES * 8, iv); }
    }

    public static NewVault createVault(char[] password, int iterations) throws VaultException {
        checkIterations(iterations); byte[] salt = random(SALT_BYTES), vk = random(KEY_BYTES);
        VaultKey key = new VaultKey(vk);
        try { return new NewVault(makeHeader(password, iterations, salt, vk), key); }
        catch (VaultException e) { key.close(); throw e; }
        finally { wipe(salt); wipe(vk); }
    }

    public static VaultKey unlockWithPassword(Header h, char[] password) throws VaultException {
        if (h == null) throw invalid("Header is null");
        byte[] kek = deriveKek(password, h.salt, h.iterations), raw = null;
        try {
            Cipher c = cipher(); c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(kek, "AES"),
                    new GCMParameterSpec(128, Arrays.copyOfRange(h.passwordWrap, 0, 12)));
            c.updateAAD(passwordAad(h.version, h.kdfId, h.iterations, h.salt));
            raw = c.doFinal(h.passwordWrap, 12, 48);
            if (raw.length != KEY_BYTES) throw new VaultException(VaultException.Kind.CRYPTO_UNAVAILABLE, "Invalid unwrapped key length");
            return new VaultKey(raw);
        } catch (VaultException e) { throw e; }
        catch (Exception e) { if (isAuthFailure(e)) throw auth(); throw crypto("Password unwrap failed", e); }
        finally { wipe(kek); wipe(raw); }
    }

    public static Header rewrapPassword(Header h, VaultKey vk, char[] newPassword, int iterations) throws VaultException {
        if (h == null || vk == null) throw invalid("Header/key is null"); checkIterations(iterations);
        byte[] raw = vk.copyForUse(), salt = random(SALT_BYTES);
        try { return withOptionalBiometric(makeHeader(newPassword, iterations, salt, raw), h); }
        finally { wipe(raw); wipe(salt); }
    }

    public static Header changePassword(Header h, char[] oldPw, char[] newPw, int iterations) throws VaultException {
        try (VaultKey key = unlockWithPassword(h, oldPw)) { return rewrapPassword(h, key, newPw, iterations); }
    }

    private static Header withOptionalBiometric(Header replacement, Header original) {
        return original.hasBiometric()
                ? new Header(replacement.version, replacement.kdfId, replacement.iterations, replacement.salt,
                        replacement.passwordWrap, original.biometricAlias, original.biometricBlob)
                : replacement;
    }
    public static byte[] sealVaultKeyBiometric(Cipher encryptCipher, String alias, VaultKey vk) throws VaultException {
        validateCipher(encryptCipher, "AES/GCM/NoPadding"); validateAlias(alias);
        if (vk == null) throw invalid("VaultKey is null");
        byte[] raw = vk.copyForUse();
        try {
            byte[] iv = encryptCipher.getIV();
            if (iv == null || iv.length != NONCE_BYTES) throw crypto("Biometric cipher IV must be 12 bytes", null);
            encryptCipher.updateAAD(biometricAad(alias));
            byte[] ct = encryptCipher.doFinal(raw);
            if (ct.length != KEY_BYTES + TAG_BYTES) throw crypto("Biometric cipher returned wrong output size", null);
            ByteBuffer out = ByteBuffer.allocate(61); out.put((byte) NONCE_BYTES).put(iv).put(ct); return out.array();
        } catch (VaultException e) { throw e; }
        catch (Exception e) { throw crypto("Biometric sealing failed", e); }
        finally { wipe(raw); }
    }

    public static BiometricBlob parseBiometricBlob(byte[] blob) throws VaultException {
        if (blob == null || blob.length != 61 || (blob[0] & 255) != NONCE_BYTES) throw bad("Invalid biometric blob");
        return new BiometricBlob(Arrays.copyOfRange(blob, 1, 13), Arrays.copyOfRange(blob, 13, 61));
    }

    public static VaultKey openVaultKeyBiometric(Cipher decryptCipher, String alias, byte[] blob) throws VaultException {
        validateCipher(decryptCipher, "AES/GCM/NoPadding"); validateAlias(alias);
        BiometricBlob parsed = parseBiometricBlob(blob);
        byte[] suppliedIv = decryptCipher.getIV();
        if (suppliedIv == null || !Arrays.equals(suppliedIv, parsed.iv)) throw invalid("Decrypt cipher must be initialized with the blob IV");
        try {
            decryptCipher.updateAAD(biometricAad(alias)); byte[] raw = decryptCipher.doFinal(parsed.ciphertext);
            if (raw.length != KEY_BYTES) { wipe(raw); throw crypto("Biometric wrapper has wrong plaintext size", null); }
            try { return new VaultKey(raw); } finally { wipe(raw); }
        } catch (VaultException e) { throw e; }
        catch (Exception e) { if (isAuthFailure(e)) throw auth(); throw crypto("Biometric unwrap failed", e); }
    }

    public static byte[] encryptNote(VaultKey vk, String noteId, byte[] plaintext) throws VaultException {
        if (vk == null || plaintext == null) throw invalid("Key/plaintext is null");
        if (plaintext.length > MAX_NOTE_BYTES) throw invalid("Note exceeds maximum size");
        byte[] id = noteIdBytes(noteId), raw = vk.copyForUse(), key = null, nonce = random(NONCE_BYTES);
        try {
            key = noteKey(raw, id); Cipher c = cipher(); c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            c.updateAAD(noteAad(id)); byte[] sealed = c.doFinal(plaintext);
            ByteBuffer out = ByteBuffer.allocate(18 + sealed.length).order(ByteOrder.BIG_ENDIAN);
            out.put(NOTE_MAGIC).put((byte) VERSION).put((byte) ALG_AES_256_GCM).put(nonce).put(sealed);
            return out.array();
        } catch (VaultException e) { throw e; }
        catch (Exception e) { throw crypto("Note encryption failed", e); }
        finally { wipe(id); wipe(raw); wipe(key); wipe(nonce); }
    }

    public static byte[] decryptNote(VaultKey vk, String noteId, byte[] envelope) throws VaultException {
        if (vk == null || envelope == null) throw invalid("Key/envelope is null");
        if (envelope.length < 34) throw bad("Truncated note envelope");
        if (envelope.length > MAX_NOTE_BYTES + 34) throw invalid("Envelope exceeds maximum size");
        ByteBuffer b = ByteBuffer.wrap(envelope).order(ByteOrder.BIG_ENDIAN); byte[] magic = new byte[4]; b.get(magic);
        if (!Arrays.equals(magic, NOTE_MAGIC)) throw bad("Bad note magic");
        int version = b.get() & 255, alg = b.get() & 255;
        if (version != VERSION || alg != ALG_AES_256_GCM) throw unsupported("Unsupported note version or algorithm");
        byte[] nonce = new byte[NONCE_BYTES]; b.get(nonce); byte[] sealed = new byte[b.remaining()]; b.get(sealed);
        byte[] id = noteIdBytes(noteId), raw = vk.copyForUse(), key = null;
        try {
            key = noteKey(raw, id); Cipher c = cipher(); c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            c.updateAAD(noteAad(id)); return c.doFinal(sealed);
        } catch (VaultException e) { throw e; }
        catch (Exception e) { if (isAuthFailure(e)) throw auth(); throw crypto("Note decryption failed", e); }
        finally { wipe(nonce); wipe(sealed); wipe(id); wipe(raw); wipe(key); }
    }

    public static byte[] deriveKek(char[] password, byte[] salt, int iterations) throws VaultException {
        if (password == null || salt == null) throw invalid("Password/salt is null");
        if (password.length == 0 || password.length > MAX_PASSWORD_CHARS) throw invalid("Invalid password length");
        if (salt.length < 16 || salt.length > 64) throw invalid("Invalid salt length"); checkIterations(iterations);
        byte[] p = passwordUtf8(password);
        try { return pbkdf2HmacSha256(p, salt, iterations, KEY_BYTES); } finally { wipe(p); }
    }

    /**
     * PBKDF2 primitive for known-answer tests. Bounds: password 1..4096 bytes,
     * salt 1..1024 bytes, iterations 100,000..10,000,000, derived key 16..64 bytes.
     * Use deriveKek for vault passwords, which enforces the vault's minimum cost.
     */
    public static byte[] pbkdf2HmacSha256(byte[] passwordUtf8, byte[] salt, int iterations, int dkLen) throws VaultException {
        if (passwordUtf8 == null || salt == null || passwordUtf8.length < 1 || passwordUtf8.length > MAX_PBKDF2_PASSWORD_BYTES
                || salt.length < 1 || salt.length > MAX_PBKDF2_SALT_BYTES
                || iterations < MIN_PBKDF2_ITERATIONS || iterations > MAX_PBKDF2_ITERATIONS
                || dkLen < MIN_PBKDF2_DK_BYTES || dkLen > MAX_PBKDF2_DK_BYTES) throw invalid("Invalid PBKDF2 parameters");
        byte[] out = new byte[dkLen], u = null, t = new byte[32], block = new byte[salt.length + 4];
        System.arraycopy(salt, 0, block, 0, salt.length);
        try {
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(passwordUtf8, "HmacSHA256"));
            for (int i = 1, pos = 0; pos < dkLen; i++) {
                block[block.length - 4] = (byte) (i >>> 24); block[block.length - 3] = (byte) (i >>> 16);
                block[block.length - 2] = (byte) (i >>> 8); block[block.length - 1] = (byte) i;
                u = mac.doFinal(block); System.arraycopy(u, 0, t, 0, 32);
                for (int j = 1; j < iterations; j++) { byte[] next = mac.doFinal(u); wipe(u); u = next; for (int k = 0; k < 32; k++) t[k] ^= u[k]; }
                int n = Math.min(32, dkLen - pos); System.arraycopy(t, 0, out, pos, n); pos += n;
                wipe(u); u = null; wipe(t); Arrays.fill(t, (byte) 0);
            }
            return out;
        } catch (Exception e) { wipe(out); throw crypto("PBKDF2 unavailable", e); }
        finally { wipe(u); wipe(t); wipe(block); }
    }

    public static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int len) throws VaultException {
        if (ikm == null || info == null || len < 1 || len > 255 * 32) throw invalid("Invalid HKDF parameters");
        byte[] actualSalt = salt == null || salt.length == 0 ? new byte[32] : salt.clone();
        byte[] prk = null, out = new byte[len], previous = new byte[0];
        try {
            prk = hmac(actualSalt, ikm); int pos = 0;
            for (int i = 1; pos < len; i++) {
                byte[] input = concat(previous, info, new byte[]{(byte) i}); byte[] next = hmac(prk, input);
                wipe(input); wipe(previous); previous = next; int n = Math.min(32, len - pos); System.arraycopy(previous, 0, out, pos, n); pos += n;
            }
            return out;
        } catch (Exception e) { wipe(out); throw crypto("HKDF unavailable", e); }
        finally { wipe(actualSalt); wipe(prk); wipe(previous); }
    }

    private static Header makeHeader(char[] password, int iterations, byte[] salt, byte[] vk) throws VaultException {
        byte[] kek = deriveKek(password, salt, iterations), nonce = random(NONCE_BYTES);
        try {
            Cipher c = cipher(); c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(kek, "AES"), new GCMParameterSpec(128, nonce));
            c.updateAAD(passwordAad(VERSION, KDF_PBKDF2_SHA256, iterations, salt)); byte[] sealed = c.doFinal(vk);
            byte[] wrap = concat(nonce, sealed);
            try { return new Header(VERSION, KDF_PBKDF2_SHA256, iterations, salt, wrap, null, null); }
            finally { wipe(wrap); wipe(sealed); }
        } catch (Exception e) { throw crypto("Password wrapper creation failed", e); }
        finally { wipe(kek); wipe(nonce); }
    }

    private static byte[] passwordUtf8(char[] password) throws VaultException {
        if (password == null || password.length == 0 || password.length > MAX_PASSWORD_CHARS) throw invalid("Invalid password length");
        boolean ascii = true; for (char c : password) if (c > 0x7f) { ascii = false; break; }
        char[] normalized = null;
        try {
            CharBuffer chars;
            if (ascii) chars = CharBuffer.wrap(password);
            else { normalized = Normalizer.normalize(CharBuffer.wrap(password), Normalizer.Form.NFKC).toCharArray(); chars = CharBuffer.wrap(normalized); }
            CharsetEncoder enc = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            ByteBuffer result = enc.encode(chars); byte[] bytes = new byte[result.remaining()]; result.get(bytes); return bytes;
        } catch (CharacterCodingException | RuntimeException e) { throw invalid("Password contains invalid Unicode"); }
        finally { wipe(normalized); }
    }

    private static byte[] noteKey(byte[] raw, byte[] id) throws VaultException {
        byte[] info = concat(NOTE_INFO_PREFIX, id);
        try { return hkdfSha256(raw, new byte[0], info, KEY_BYTES); }
        finally { wipe(info); }
    }
    private static byte[] noteAad(byte[] id) { return concat(NOTE_MAGIC, new byte[]{VERSION, ALG_AES_256_GCM, (byte) (id.length >>> 8), (byte) id.length}, id); }
    private static byte[] passwordAad(int version, int kdf, int iterations, byte[] salt) {
        return concat(PWD_AAD_PREFIX, new byte[]{(byte) version, (byte) kdf}, intBytes(iterations), new byte[]{(byte) salt.length}, salt);
    }
    private static byte[] biometricAad(String alias) throws VaultException {
        byte[] bytes = utf8(alias); return concat(BIO_AAD_PREFIX, new byte[]{VERSION, (byte) bytes.length}, bytes);
    }
    private static byte[] noteIdBytes(String id) throws VaultException {
        if (id == null || id.length() < 1 || id.length() > MAX_NOTE_ID_CHARS) throw invalid("Invalid note id length");
        byte[] bytes = utf8(id); if (bytes.length > 65535) throw invalid("Note id encoding is too long"); return bytes;
    }
    private static byte[] utf8(String s) throws VaultException {
        if (s == null) throw invalid("String is null");
        try { ByteBuffer b = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(s)); byte[] out = new byte[b.remaining()]; b.get(out); return out; }
        catch (CharacterCodingException e) { throw invalid("Invalid Unicode"); }
    }
    private static String decodeUtf8(byte[] bytes, boolean strict) throws VaultException {
        try { return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException e) { throw bad("Invalid UTF-8"); }
    }
    private static void validateAlias(String alias) throws VaultException { if (alias == null || !ALIAS_PATTERN.matcher(alias).matches()) throw invalid("Invalid biometric alias"); }
    private static void validateCipher(Cipher c, String alg) throws VaultException { if (c == null || !alg.equalsIgnoreCase(c.getAlgorithm())) throw crypto("Expected " + alg, null); }
    private static Cipher cipher() throws VaultException { try { return Cipher.getInstance("AES/GCM/NoPadding"); } catch (Exception e) { throw crypto("AES-GCM unavailable", e); } }
    private static byte[] random(int n) throws VaultException { try { byte[] b = new byte[n]; new java.security.SecureRandom().nextBytes(b); return b; } catch (Exception e) { throw crypto("Secure random unavailable", e); } }
    private static byte[] hmac(byte[] key, byte[] input) throws Exception { Mac m = Mac.getInstance("HmacSHA256"); m.init(new SecretKeySpec(key, "HmacSHA256")); return m.doFinal(input); }
    private static byte[] intBytes(int v) { return ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array(); }
    private static byte[] concat(byte[]... arrays) { ByteArrayOutputStream o = new ByteArrayOutputStream(); for (byte[] a : arrays) o.write(a, 0, a.length); return o.toByteArray(); }
    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }
    private static boolean isAuthFailure(Exception e) { return e instanceof javax.crypto.AEADBadTagException || (e.getCause() instanceof javax.crypto.AEADBadTagException); }
    private static void checkIterations(int i) throws VaultException { if (i < MIN_ITERATIONS || i > MAX_ITERATIONS || i > MAX_PBKDF2_ITERATIONS) throw invalid("Iterations out of range"); }
    private static void checkIterationsFormat(int i) throws VaultException { if (i < MIN_ITERATIONS || i > MAX_ITERATIONS || i > MAX_PBKDF2_ITERATIONS) throw bad("Iterations out of range"); }
    private static void wipe(byte[] b) { if (b != null) Arrays.fill(b, (byte) 0); }
    private static void wipe(char[] b) { if (b != null) Arrays.fill(b, '\0'); }
    private static VaultException invalid(String s) { return new VaultException(VaultException.Kind.INVALID_ARGUMENT, s); }
    private static VaultException bad(String s) { return new VaultException(VaultException.Kind.BAD_FORMAT, s); }
    private static VaultException unsupported(String s) { return new VaultException(VaultException.Kind.UNSUPPORTED_VERSION, s); }
    private static VaultException auth() { return new VaultException(VaultException.Kind.AUTH_FAILED, "Authentication failed"); }
    private static VaultException crypto(String s, Throwable e) { return e == null ? new VaultException(VaultException.Kind.CRYPTO_UNAVAILABLE, s) : new VaultException(VaultException.Kind.CRYPTO_UNAVAILABLE, s, e); }
}
