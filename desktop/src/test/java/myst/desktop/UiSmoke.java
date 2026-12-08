package myst.desktop;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.*;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.*;
import myst.core.VoicePacket;
import myst.crypto.MystIdentity;
import myst.session.MystSession;
import myst.session.Ports;

/** Not a unit test: builds two real windows in one JVM, joins them, exchanges messages, writes PNG screenshots. Run under Xvfb. */
public final class UiSmoke {
    static final class Mem implements Ports.IdentityStorage, Ports.ChannelStorage {
        MystIdentity id; byte[] ch;
        public MystIdentity loadOrCreate() { if (id == null) id = MystIdentity.generate(); return id; }
        public byte[] load() { return ch == null ? null : ch.clone(); } public void save(byte[] d) { ch = d.clone(); } public void wipe() { ch = null; id = null; }
    }
    static final class Mute implements Ports.Audio {
        public boolean startCapture(Consumer<byte[]> f) { return true; } public void stopCapture() { }
        public void play(VoicePacket.Codec c, List<byte[]> f) { } public void shutdown() { }
    }

    static void shot(JFrame f, String name) throws Exception {
        SwingUtilities.invokeAndWait(() -> { f.doLayout(); f.validate(); });
        Thread.sleep(300);
        BufferedImage img = new BufferedImage(f.getWidth(), f.getHeight(), BufferedImage.TYPE_INT_RGB);
        SwingUtilities.invokeAndWait(() -> f.paint(img.getGraphics()));
        ImageIO.write(img, "png", new File(name));
    }

    public static void main(String[] a) throws Exception {
        String out = a[0];
        MystSession A = new MystSession(new Mem(), new Mem(), VoicePacket.Codec.ADPCM_16K_MONO), B = new MystSession(new Mem(), new Mem(), VoicePacket.Codec.ADPCM_16K_MONO);
        A.setAudio(new Mute()); B.setAudio(new Mute());
        A.setOutbound(new Ports.Outbound() { public void send(int t, byte[] p) { B.onMeshPacket(t, p, "a"); } public int nearby() { return 1; } });
        B.setOutbound(new Ports.Outbound() { public void send(int t, byte[] p) { A.onMeshPacket(t, p, "b"); } public int nearby() { return 1; } });
        B.joinInvite(A.inviteUri());
        A.approve(A.joinRequests().get(0).fingerprint);
        final MainWindow[] w = new MainWindow[2];
        SwingUtilities.invokeAndWait(() -> {
            w[0] = new MainWindow(A, new DesktopRuntime(A, 0, false, new ArrayList<>()), "ADPCM");
            w[1] = new MainWindow(B, new DesktopRuntime(B, 0, false, new ArrayList<>()), "AAC (works with the phone app)");
            w[0].setLocation(20, 20); w[1].setLocation(540, 20); w[0].setVisible(true); w[1].setVisible(true);
        });
        Thread.sleep(500);
        shot(w[0], out + "/1-main.png");
        java.awt.Component pb = null; for (java.awt.Component x : all(w[0])) if (x.getClass().getSimpleName().equals("PttButton")) pb = x;
        final java.awt.Component ptt = pb;
        SwingUtilities.invokeAndWait(() -> { for (java.awt.event.MouseListener ml : ptt.getMouseListeners()) ml.mousePressed(new java.awt.event.MouseEvent(ptt, 0, 0, 0, 5, 5, 1, false, java.awt.event.MouseEvent.BUTTON1)); });
        Thread.sleep(600);
        shot(w[0], out + "/1b-talking.png");
        SwingUtilities.invokeAndWait(() -> { for (java.awt.event.MouseListener ml : ptt.getMouseListeners()) ml.mouseReleased(new java.awt.event.MouseEvent(ptt, 0, 0, 0, 5, 5, 1, false, java.awt.event.MouseEvent.BUTTON1)); });
        SwingUtilities.invokeAndWait(() -> w[0].openDrawer());
        Thread.sleep(500);
        for (java.awt.Window dw : java.awt.Window.getWindows()) if (dw instanceof JDialog && dw.isShowing()) {
            BufferedImage di = new BufferedImage(dw.getWidth(), dw.getHeight(), BufferedImage.TYPE_INT_RGB); SwingUtilities.invokeAndWait(() -> dw.paint(di.getGraphics())); ImageIO.write(di, "png", new File(out + "/1c-drawer.png")); SwingUtilities.invokeAndWait(dw::dispose);
        }
        A.sendChat("meet at the bridge at 6"); B.sendChat("on my way");
        SwingUtilities.invokeAndWait(() -> { for (JButton b : buttons(w[0])) if (b.getText().startsWith("OPEN CHAT")) b.doClick(); for (JButton b : buttons(w[1])) if (b.getText().startsWith("OPEN CHAT")) b.doClick(); });
        Thread.sleep(1200);
        shot(w[0], out + "/2-chat-A.png"); shot(w[1], out + "/3-chat-B.png");
        SwingUtilities.invokeAndWait(() -> A.setRelayMode(true));
        Thread.sleep(700);
        shot(w[0], out + "/4-relay.png");
        System.out.println("done");
        System.exit(0);
    }

    static List<java.awt.Component> all(java.awt.Container c) {
        List<java.awt.Component> r = new ArrayList<>();
        for (java.awt.Component x : c.getComponents()) { r.add(x); if (x instanceof java.awt.Container) r.addAll(all((java.awt.Container) x)); }
        return r;
    }

    static List<JButton> buttons(java.awt.Container c) {
        List<JButton> r = new ArrayList<>();
        for (java.awt.Component x : c.getComponents()) { if (x instanceof JButton) r.add((JButton) x); if (x instanceof java.awt.Container) r.addAll(buttons((java.awt.Container) x)); }
        return r;
    }
}
