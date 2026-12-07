import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.*;
import com.neon.notes.core.VaultCrypto.VaultException.Kind;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Standalone JVM tests: javac -d out app/src/com/neon/notes/core/VaultCrypto.java tests/VaultCryptoTest.java
 * This corrected suite was compiled and run successfully in the delivery environment.
 */
public final class VaultCryptoTest {
    private static int passed;
    private static void check(boolean ok, String name) { if (!ok) throw new AssertionError(name); passed++; }
    private static void expect(Kind kind, RunnableCall call, String name) throws Exception {
        try { call.run(); throw new AssertionError(name + " did not fail"); }
        catch (VaultException e) { check(e.kind() == kind, name + " kind=" + e.kind()); }
    }
    private static void expectIllegalState(RunnableCall call, String name) throws Exception {
        try { call.run(); throw new AssertionError(name + " did not fail"); }
        catch (IllegalStateException e) { check(true, name); }
    }
    private interface RunnableCall { void run() throws Exception; }
    private static byte[] hex(String s) { byte[] b = new byte[s.length()/2]; for (int i=0;i<b.length;i++) b[i]=(byte)Integer.parseInt(s.substring(2*i,2*i+2),16); return b; }
    private static boolean eq(byte[] a, byte[] b) { return Arrays.equals(a,b); }

    public static void main(String[] args) throws Exception {
        byte[] p = "password".getBytes(StandardCharsets.US_ASCII), s = "salt".getBytes(StandardCharsets.US_ASCII);
        byte[] reference = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(new PBEKeySpec("password".toCharArray(),s,100000,256)).getEncoded();
        check(eq(VaultCrypto.pbkdf2HmacSha256(p,s,100000,32),reference), "PBKDF2-SHA256 independent reference");
        byte[] ikm = new byte[22]; Arrays.fill(ikm,(byte)0x0b);
        check(eq(VaultCrypto.hkdfSha256(ikm,hex("000102030405060708090a0b0c"),hex("f0f1f2f3f4f5f6f7f8f9"),42),
                hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")), "HKDF RFC5869 test case 1");

        char[] pw = "vault-pass".toCharArray(); char[] original = pw.clone();
        NewVault nv = VaultCrypto.createVault(pw,100000);
        check(Arrays.equals(pw,original), "caller password preserved");
        byte[] salt16 = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        check(eq(VaultCrypto.deriveKek("caf\u00e9".toCharArray(),salt16,100000),
                VaultCrypto.deriveKek("cafe\u0301".toCharArray(),salt16,100000)), "NFKC password equivalence");
        try (VaultKey unlocked = VaultCrypto.unlockWithPassword(nv.header,pw)) {
            byte[] note = "private note 🌙".getBytes(StandardCharsets.UTF_8);
            byte[] envelope = VaultCrypto.encryptNote(unlocked,"note-α",note);
            check(eq(VaultCrypto.decryptNote(unlocked,"note-α",envelope),note), "note round trip");
            expect(Kind.AUTH_FAILED, () -> VaultCrypto.decryptNote(unlocked,"other",envelope), "note id AAD");
            byte[] tampered = envelope.clone(); tampered[tampered.length-1]^=1;
            expect(Kind.AUTH_FAILED, () -> VaultCrypto.decryptNote(unlocked,"note-α",tampered), "note tag tamper");
            Header changed = VaultCrypto.rewrapPassword(nv.header,unlocked,"new-pass".toCharArray(),100000);
            try (VaultKey re = VaultCrypto.unlockWithPassword(changed,"new-pass".toCharArray())) {
                check(eq(VaultCrypto.decryptNote(re,"note-α",envelope),note), "password rewrap preserves VK");
            }
            expect(Kind.AUTH_FAILED, () -> VaultCrypto.unlockWithPassword(changed,pw), "old password rejected");
            Header changedAgain = VaultCrypto.changePassword(nv.header,pw,"next-pass".toCharArray(),100000);
            try (VaultKey re = VaultCrypto.unlockWithPassword(changedAgain,"next-pass".toCharArray())) {
                check(eq(VaultCrypto.decryptNote(re,"note-α",envelope),note), "changePassword preserves VK");
            }
            byte[] headerBytes = nv.header.encode();
            byte[] tamperedSalt = headerBytes.clone(); tamperedSalt[12]^=1;
            expect(Kind.AUTH_FAILED, () -> VaultCrypto.unlockWithPassword(Header.decode(tamperedSalt),pw), "salt bound as AAD");
            byte[] tamperedIterations = headerBytes.clone(); tamperedIterations[11]^=1;
            expect(Kind.AUTH_FAILED, () -> VaultCrypto.unlockWithPassword(Header.decode(tamperedIterations),pw), "iterations bound as AAD");
            byte[] unknownVersion = headerBytes.clone(); unknownVersion[4]=2;
            expect(Kind.UNSUPPORTED_VERSION, () -> Header.decode(unknownVersion), "unknown header version");
            byte[] unknownKdf = headerBytes.clone(); unknownKdf[5]=2;
            expect(Kind.UNSUPPORTED_VERSION, () -> Header.decode(unknownKdf), "unknown KDF");
            byte[] defensive = nv.header.salt(); defensive[0]^=1;
            check(!eq(defensive,nv.header.salt()), "header returns defensive copies");
            byte[] first = VaultCrypto.encryptNote(unlocked,"note-α",note), second = VaultCrypto.encryptNote(unlocked,"note-α",note);
            check(!Arrays.equals(Arrays.copyOfRange(first,6,18),Arrays.copyOfRange(second,6,18)), "fresh note nonces");
            expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.encryptNote(unlocked,"",note), "empty id rejected");
            expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.encryptNote(unlocked,"\ud800",note), "malformed Unicode id rejected");
            expect(Kind.BAD_FORMAT, () -> VaultCrypto.decryptNote(unlocked,"note-α",new byte[33]), "truncated envelope rejected");
            byte[] oversized = new byte[VaultCrypto.MAX_NOTE_BYTES + 35];
            expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.decryptNote(unlocked,"note-α",oversized), "oversized envelope rejected");
        }

        byte[] keyBytes = new byte[32]; Arrays.fill(keyBytes,(byte)7);
        try (VaultKey key = VaultKey.fromBytes(keyBytes)) {
            Cipher enc = Cipher.getInstance("AES/GCM/NoPadding"); byte[] bioAes = new byte[32]; Arrays.fill(bioAes,(byte)9);
            enc.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(bioAes,"AES"),new GCMParameterSpec(128,new byte[12]));
            byte[] blob = VaultCrypto.sealVaultKeyBiometric(enc,"bio.alias",key);
            Header bioHeader = nv.header.withBiometric("bio.alias",blob);
            Header decoded = Header.decode(bioHeader.encode());
            check(decoded.hasBiometric() && decoded.biometricAlias().equals("bio.alias"), "header biometric round trip");
            try (VaultKey alsoUnlocked = VaultCrypto.unlockWithPassword(decoded,"vault-pass".toCharArray())) {
                check(!alsoUnlocked.isClosed(), "biometric metadata independent of password wrapper");
            }
            BiometricBlob parsed = VaultCrypto.parseBiometricBlob(blob);
            Cipher dec = Cipher.getInstance("AES/GCM/NoPadding"); dec.init(Cipher.DECRYPT_MODE,new SecretKeySpec(bioAes,"AES"),parsed.gcmSpec());
            try (VaultKey bioKey = VaultCrypto.openVaultKeyBiometric(dec,"bio.alias",blob)) {
                check(!bioKey.isClosed(), "biometric unwrap");
            }
            byte[] badHeader = nv.header.encode(); badHeader[badHeader.length-1]^=1;
            expect(Kind.AUTH_FAILED, () -> VaultCrypto.unlockWithPassword(Header.decode(badHeader),"vault-pass".toCharArray()), "header tamper");
            byte[] trailing = Arrays.copyOf(nv.header.encode(),nv.header.encode().length+1);
            expect(Kind.BAD_FORMAT, () -> Header.decode(trailing), "header trailing byte");
            byte[] reservedFlags = nv.header.encode(); reservedFlags[6]=2;
            expect(Kind.BAD_FORMAT, () -> Header.decode(reservedFlags), "reserved header flags rejected");
            byte[] badSaltLength = nv.header.encode(); badSaltLength[7]=15;
            expect(Kind.BAD_FORMAT, () -> Header.decode(badSaltLength), "short header salt rejected");
            byte[] malformedAlias = bioHeader.encode(); int aliasOffset = 12 + decoded.salt().length + 60 + 1; malformedAlias[aliasOffset]='!';
            expect(Kind.BAD_FORMAT, () -> Header.decode(malformedAlias), "invalid biometric alias rejected");
            byte[] badBioLength = bioHeader.encode(); int lengthOffset = 12 + decoded.salt().length + 60 + 1 + decoded.biometricAlias().length();
            badBioLength[lengthOffset]=0; badBioLength[lengthOffset+1]=60;
            expect(Kind.BAD_FORMAT, () -> Header.decode(badBioLength), "invalid biometric metadata length rejected");
            byte[] changedAliasHeader = bioHeader.encode(); changedAliasHeader[aliasOffset+1]='o';
            Header aliasTampered = Header.decode(changedAliasHeader);
            byte[] aliasBlob = aliasTampered.biometricBlob(); BiometricBlob aliasParsed = VaultCrypto.parseBiometricBlob(aliasBlob);
            Cipher aliasDec = Cipher.getInstance("AES/GCM/NoPadding"); aliasDec.init(Cipher.DECRYPT_MODE,new SecretKeySpec(bioAes,"AES"),aliasParsed.gcmSpec());
            expect(Kind.AUTH_FAILED, () -> VaultCrypto.openVaultKeyBiometric(aliasDec,aliasTampered.biometricAlias(),aliasBlob), "tampered biometric alias authenticated");
            byte[] changedBlob = blob.clone(); changedBlob[changedBlob.length-1]^=1;
            Cipher blobDec = Cipher.getInstance("AES/GCM/NoPadding"); blobDec.init(Cipher.DECRYPT_MODE,new SecretKeySpec(bioAes,"AES"),VaultCrypto.parseBiometricBlob(changedBlob).gcmSpec());
            expect(Kind.AUTH_FAILED, () -> VaultCrypto.openVaultKeyBiometric(blobDec,"bio.alias",changedBlob), "tampered biometric blob authenticated");
            expect(Kind.BAD_FORMAT, () -> VaultCrypto.parseBiometricBlob(new byte[60]), "bad biometric length");
            Cipher wrongAliasCipher = Cipher.getInstance("AES/GCM/NoPadding");
            BiometricBlob bparsed = VaultCrypto.parseBiometricBlob(blob);
            wrongAliasCipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(bioAes,"AES"),bparsed.gcmSpec());
            expect(Kind.AUTH_FAILED, () -> VaultCrypto.openVaultKeyBiometric(wrongAliasCipher,"other.alias",blob), "alias bound to AAD");
            byte[] callerKey = keyBytes.clone(); VaultKey copied = VaultKey.fromBytes(callerKey); Arrays.fill(callerKey,(byte)0);
            check(!copied.isClosed(), "fromBytes owns copy"); copied.close();
        }
        try (VaultKey closed = VaultKey.fromBytes(keyBytes)) { closed.close(); check(closed.isClosed(), "key close"); }
        check(!nv.key.isClosed(), "new vault key remains caller-owned"); nv.key.close();
        expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.createVault(new char[0],100000), "empty password rejected");
        expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.createVault(new char[]{'\ud800'},100000), "malformed Unicode password rejected");
        expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.createVault("x".toCharArray(),99999), "iteration bound");
        expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.pbkdf2HmacSha256(p,s,10_000_001,32), "PBKDF2 iteration upper bound");
        expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.pbkdf2HmacSha256(p,s,99_999,32), "PBKDF2 iteration lower bound");
        expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.pbkdf2HmacSha256(p,s,100_000,15), "PBKDF2 derived key lower bound");
        expect(Kind.INVALID_ARGUMENT, () -> VaultCrypto.pbkdf2HmacSha256(p,s,100_000,65), "PBKDF2 derived key upper bound");
        VaultKey closed = VaultKey.fromBytes(keyBytes); closed.close();
        expectIllegalState(() -> VaultCrypto.encryptNote(closed,"id",new byte[0]), "closed key cannot encrypt");
        System.out.println("VaultCryptoTest: " + passed + " checks passed");
    }
}
