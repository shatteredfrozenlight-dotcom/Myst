package myst.desktop;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import myst.crypto.MystIdentity;
import myst.session.Ports;

/**
 * The only thing the desktop app saves: your identity key and your channel, in ONE file encrypted with a key derived from
 * your passphrase (PBKDF2-HMAC-SHA256, 600,000 rounds, AES-256-GCM). Linux has no hardware keystore to lean on, so the
 * passphrase is the protection: without it the file is useless, and nothing is recoverable if you forget it.
 * File: [magic "MYSTV1"][salt 16][iterations u32][iv 12][ciphertext+tag]; permissions 0600. Messages and audio are never saved.
 * Plaintext layout: [identityPriv 32][channelLen u32][channel bytes].
 */
public final class Vault implements Ports.IdentityStorage, Ports.ChannelStorage {
    private static final byte[] MAGIC = "MYSTV1".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    public static final int DEFAULT_ITERATIONS = 600_000;
    private static final SecureRandom RNG = new SecureRandom();

    public static final class WrongPassphraseException extends Exception {
        public WrongPassphraseException() { super("Wrong passphrase, or the file is damaged"); }
    }

    private final Path file;
    private final int iterations;
    private final byte[] salt;
    private byte[] key;                       // derived AES key, kept in memory while the app runs
    private byte[] identityPriv;              // 32 bytes or null
    private byte[] channel;                   // or null

    private Vault(Path file, int iterations, byte[] salt, byte[] key) { this.file = file; this.iterations = iterations; this.salt = salt; this.key = key; }

    public static boolean exists(Path file) { return Files.isRegularFile(file); }

    /** Create a new empty vault (nothing is written until something is saved). */
    public static Vault create(Path file, char[] passphrase, int iterations) throws GeneralSecurityException {
        byte[] salt = new byte[16]; RNG.nextBytes(salt);
        return new Vault(file, iterations, salt, derive(passphrase, salt, iterations));
    }

    public static Vault open(Path file, char[] passphrase) throws IOException, WrongPassphraseException, GeneralSecurityException {
        byte[] blob = Files.readAllBytes(file);
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob));
            byte[] m = new byte[MAGIC.length]; in.readFully(m);
            if (!Arrays.equals(m, MAGIC)) throw new WrongPassphraseException();
            byte[] salt = new byte[16]; in.readFully(salt);
            int iter = in.readInt();
            if (iter < 10_000 || iter > 10_000_000) throw new WrongPassphraseException();
            byte[] iv = new byte[12]; in.readFully(iv);
            byte[] ct = new byte[in.available()]; in.readFully(ct);
            byte[] key = derive(passphrase, salt, iter);
            byte[] plain;
            try { plain = crypt(Cipher.DECRYPT_MODE, key, iv, ct); }
            catch (GeneralSecurityException e) { Arrays.fill(key, (byte) 0); throw new WrongPassphraseException(); }
            Vault v = new Vault(file, iter, salt, key);
            DataInputStream p = new DataInputStream(new ByteArrayInputStream(plain));
            v.identityPriv = new byte[32]; p.readFully(v.identityPriv);
            int len = p.readInt();
            if (len < 0 || len > 1 << 20) throw new WrongPassphraseException();
            if (len > 0) { v.channel = new byte[len]; p.readFully(v.channel); }
            Arrays.fill(plain, (byte) 0);
            return v;
        } catch (java.io.EOFException e) { throw new WrongPassphraseException(); }
    }

    // ---- ports ----

    @Override public synchronized MystIdentity loadOrCreate() {
        if (identityPriv != null) return MystIdentity.fromPrivate(identityPriv);
        MystIdentity id = MystIdentity.generate();
        identityPriv = id.exportPrivate();
        persist();
        return id;
    }

    @Override public synchronized byte[] load() { return channel == null ? null : channel.clone(); }

    @Override public synchronized void save(byte[] data) { channel = data.clone(); persist(); }

    /** Panic wipe of everything on disk: overwrite with random bytes, delete, forget the in-memory copies. */
    @Override public synchronized void wipe() { channel = null; identityPriv = null; destroyFile(); }

    /** Called for the channel part of a panic wipe (the identity wipe already removed the file). */
    public synchronized void close() { if (key != null) Arrays.fill(key, (byte) 0); key = null; }

    // ---- internals ----

    private void persist() {
        try {
            ByteArrayOutputStream pl = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(pl);
            d.write(identityPriv == null ? new byte[32] : identityPriv);
            d.writeInt(channel == null ? 0 : channel.length);
            if (channel != null) d.write(channel);
            byte[] plain = pl.toByteArray();
            byte[] iv = new byte[12]; RNG.nextBytes(iv);
            byte[] ct = crypt(Cipher.ENCRYPT_MODE, key, iv, plain);
            Arrays.fill(plain, (byte) 0);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(out);
            o.write(MAGIC); o.write(salt); o.writeInt(iterations); o.write(iv); o.write(ct);
            Path dir = file.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            Path tmp = dir.resolve(file.getFileName() + ".tmp");
            Files.deleteIfExists(tmp);
            try { Files.createFile(tmp, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))); }
            catch (UnsupportedOperationException e) { Files.createFile(tmp); }
            Files.write(tmp, out.toByteArray());
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("could not save: " + e.getMessage(), e);   // callers treat this as "keep running in memory"
        }
    }

    private void destroyFile() {
        try {
            if (Files.isRegularFile(file)) {
                long n = Files.size(file);
                byte[] junk = new byte[(int) Math.min(n, 1 << 20)]; RNG.nextBytes(junk);
                Files.write(file, junk);
                Files.delete(file);
            }
        } catch (IOException e) { /* best effort; the key material was random-wrapped anyway */ }
    }

    private static byte[] derive(char[] pass, byte[] salt, int iter) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(pass, salt, iter, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        finally { spec.clearPassword(); }
    }

    private static byte[] crypt(int mode, byte[] key, byte[] iv, byte[] in) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(MAGIC);
        return c.doFinal(in);
    }
}
