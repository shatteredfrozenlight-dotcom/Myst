package myst.desktop;

import java.awt.*;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import myst.session.MystSession;
import myst.session.Ports;

/** Myst for Linux. Options: --port N, --no-save (nothing is written, identity changes every run), --data-dir DIR. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        int port = 47770; boolean noSave = false, loopback = false; Path dir = defaultDir(); List<Integer> peerPorts = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port": port = Integer.parseInt(args[++i]); break;
                case "--no-save": noSave = true; break;
                case "--data-dir": dir = Paths.get(args[++i]); break;
                // development only: lets two copies on one machine find each other over 127.0.0.1
                case "--dev-loopback-peer": loopback = true; peerPorts.add(Integer.parseInt(args[++i])); break;
                case "--help": System.out.println("myst [--port N] [--no-save] [--data-dir DIR]"); return;
                default: System.err.println("unknown option " + args[i]); System.exit(2);
            }
        }
        try { UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName()); } catch (Exception ignored) { }
        UIManager.put("OptionPane.background", MainWindow.DIALOG); UIManager.put("Panel.background", MainWindow.DIALOG);
        UIManager.put("OptionPane.messageForeground", MainWindow.FG); UIManager.put("Label.foreground", MainWindow.FG);

        final Path vaultFile = dir.resolve("vault.bin");
        Ports.IdentityStorage idStore; Ports.ChannelStorage chStore;
        if (noSave) { Memory m = new Memory(); idStore = m; chStore = m; }
        else {
            Vault v = unlock(vaultFile);
            if (v == null) { Memory m = new Memory(); idStore = m; chStore = m; } else { idStore = v; chStore = v; }
        }

        boolean aac = FfmpegAac.available();
        AudioIo audio = new AudioIo(aac);
        MystSession session = new MystSession(idStore, chStore, audio.sendCodec());
        session.setAudio(audio);
        DesktopRuntime rt = new DesktopRuntime(session, port, loopback, peerPorts);
        try { rt.start(); }
        catch (java.net.SocketException e) {
            JOptionPane.showMessageDialog(null, "Network port " + port + " is already in use (is Myst already running?).", "Myst", JOptionPane.ERROR_MESSAGE);
            return;
        }
        final String mode = aac ? "AAC (phone-compatible)" : "ADPCM (desktops only; install ffmpeg for phones)";
        SwingUtilities.invokeLater(() -> new MainWindow(session, rt, mode).setVisible(true));
    }

    /** Ask for the passphrase. Returns null for "don't save anything". Exits if the user cancels. */
    private static Vault unlock(Path file) throws Exception {
        if (Vault.exists(file)) {
            while (true) {
                JPasswordField pf = new JPasswordField(24);
                int r = JOptionPane.showConfirmDialog(null, new Object[] {"Passphrase for Myst:", pf}, "Unlock Myst", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
                if (r != JOptionPane.OK_OPTION) System.exit(0);
                char[] pw = pf.getPassword();
                try { return Vault.open(file, pw); }
                catch (Vault.WrongPassphraseException e) { JOptionPane.showMessageDialog(null, e.getMessage(), "Myst", JOptionPane.ERROR_MESSAGE); }
                finally { java.util.Arrays.fill(pw, ' '); }
            }
        }
        while (true) {
            JPasswordField a = new JPasswordField(24), b = new JPasswordField(24);
            int r = JOptionPane.showConfirmDialog(null, new Object[] {
                "<html>Choose a passphrase. It protects your identity and channel key on this computer.<br>If you forget it, nothing can be recovered.<br>Leave blank to save nothing (new identity every run).</html>",
                "Passphrase:", a, "Again:", b}, "Set up Myst", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (r != JOptionPane.OK_OPTION) System.exit(0);
            char[] p1 = a.getPassword(), p2 = b.getPassword();
            try {
                if (!java.util.Arrays.equals(p1, p2)) { JOptionPane.showMessageDialog(null, "The two entries differ.", "Myst", JOptionPane.ERROR_MESSAGE); continue; }
                if (p1.length == 0) return null;
                if (p1.length < 8) { JOptionPane.showMessageDialog(null, "Use at least 8 characters.", "Myst", JOptionPane.ERROR_MESSAGE); continue; }
                return Vault.create(file, p1, Vault.DEFAULT_ITERATIONS);
            } finally { java.util.Arrays.fill(p1, ' '); java.util.Arrays.fill(p2, ' '); }
        }
    }

    static Path defaultDir() {
        String app = System.getenv("APPDATA");
        if (System.getProperty("os.name", "").toLowerCase().contains("win") && app != null && !app.isEmpty()) return Paths.get(app, "Myst");
        String x = System.getenv("XDG_DATA_HOME");
        Path base = x != null && !x.isEmpty() ? Paths.get(x) : Paths.get(System.getProperty("user.home"), ".local", "share");
        return base.resolve("myst");
    }

    /** Nothing saved: identity and channel live only in memory. */
    private static final class Memory implements Ports.IdentityStorage, Ports.ChannelStorage {
        private myst.crypto.MystIdentity id; private byte[] ch;
        public synchronized myst.crypto.MystIdentity loadOrCreate() { if (id == null) id = myst.crypto.MystIdentity.generate(); return myst.crypto.MystIdentity.fromPrivate(id.exportPrivate()); }
        public synchronized byte[] load() { return ch == null ? null : ch.clone(); }
        public synchronized void save(byte[] d) { ch = d.clone(); }
        public synchronized void wipe() { id = null; ch = null; }
    }
}
