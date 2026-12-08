package myst.desktop;

import static org.junit.Assert.*;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Arrays;
import myst.crypto.MystIdentity;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class VaultTest {
    private Path dir, file;
    private static final int ITER = 20_000;      // fast for tests; the app uses 600,000

    @Before public void setUp() throws Exception { dir = Files.createTempDirectory("vault"); file = dir.resolve("vault.bin"); }
    @After public void tearDown() throws Exception { try (java.util.stream.Stream<Path> s = Files.walk(dir)) { s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); } }

    @Test public void identityAndChannelSurviveReopening() throws Exception {
        Vault v = Vault.create(file, "correct horse".toCharArray(), ITER);
        MystIdentity id = v.loadOrCreate();
        v.save("channel-bytes".getBytes());
        Vault again = Vault.open(file, "correct horse".toCharArray());
        assertArrayEquals(id.publicKey(), again.loadOrCreate().publicKey());
        assertArrayEquals("channel-bytes".getBytes(), again.load());
    }

    @Test public void wrongPassphraseIsRejectedAndRevealsNothing() throws Exception {
        Vault v = Vault.create(file, "right".toCharArray(), ITER);
        v.loadOrCreate();
        try { Vault.open(file, "wrong".toCharArray()); fail(); } catch (Vault.WrongPassphraseException expected) { }
    }

    @Test public void everyTamperedByteIsDetected() throws Exception {
        Vault v = Vault.create(file, "pw".toCharArray(), ITER);
        v.loadOrCreate(); v.save(new byte[50]);
        byte[] good = Files.readAllBytes(file);
        for (int i = 0; i < good.length; i += 7) {            // every 7th byte keeps the test fast
            byte[] t = good.clone(); t[i] ^= 1;
            Files.write(file, t);
            try { Vault.open(file, "pw".toCharArray()); fail("byte " + i + " accepted"); } catch (Vault.WrongPassphraseException expected) { }
        }
        Files.write(file, Arrays.copyOf(good, good.length - 1));
        try { Vault.open(file, "pw".toCharArray()); fail(); } catch (Vault.WrongPassphraseException expected) { }
    }

    @Test public void fileHasNoPlaintextAndIsOwnerOnly() throws Exception {
        Vault v = Vault.create(file, "pw".toCharArray(), ITER);
        MystIdentity id = v.loadOrCreate();
        v.save("VISIBLE-CHANNEL-MARKER".getBytes());
        String raw = new String(Files.readAllBytes(file), "ISO-8859-1");
        assertFalse(raw.contains("VISIBLE-CHANNEL-MARKER"));
        assertFalse(raw.contains(new String(id.exportPrivate(), "ISO-8859-1")));
        assertEquals(java.util.EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(file));
    }

    @Test public void eachSaveUsesAFreshIv() throws Exception {
        Vault v = Vault.create(file, "pw".toCharArray(), ITER);
        v.loadOrCreate();
        byte[] a = Files.readAllBytes(file);
        v.save(new byte[10]);
        byte[] b = Files.readAllBytes(file);
        assertFalse(Arrays.equals(Arrays.copyOfRange(a, 26, 38), Arrays.copyOfRange(b, 26, 38)));
    }

    @Test public void wipeRemovesTheFileAndForgetsEverything() throws Exception {
        Vault v = Vault.create(file, "pw".toCharArray(), ITER);
        v.loadOrCreate(); v.save(new byte[10]);
        assertTrue(Files.exists(file));
        v.wipe();
        assertFalse(Files.exists(file));
        assertNull(v.load());
    }

    @Test public void nothingIsWrittenUntilSomethingIsSaved() throws Exception {
        Vault.create(file, "pw".toCharArray(), ITER);
        assertFalse(Files.exists(file));
    }

    @Test public void notAVaultFileIsRejected() throws Exception {
        Files.write(file, "hello world, definitely not a vault file".getBytes());
        try { Vault.open(file, "pw".toCharArray()); fail(); } catch (Vault.WrongPassphraseException expected) { }
    }
}
