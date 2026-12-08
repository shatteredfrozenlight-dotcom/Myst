package myst.desktop;

import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.util.List;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import myst.core.EphemeralMessageStore;
import myst.core.FloorControl;
import myst.crypto.MystIdentity;
import myst.session.MystSession;

/** Push-to-talk is the main screen; chat slides open from the bottom. */
final class MainWindow extends JFrame {
    static final Color BG = new Color(0x0B0B0B), PANEL = new Color(0x141414), FG = new Color(0xEDEDED), DIM = new Color(0x8A8A8A),
        GREEN = new Color(0x7CFC00), RED = new Color(0xB00020), WARN = new Color(0xFFD54F), BTN = new Color(0x2A2A2A);

    private final MystSession s;
    private final DesktopRuntime runtime;
    private final String voiceMode;

    private final JLabel title = label("", 16, FG, true), sub = label("", 11, DIM, false), sub2 = label("", 11, DIM, false), status = label(" ", 14, WARN, false), foot = label("Heard once, never stored.", 12, DIM, false);
    private final PttButton ptt = new PttButton();
    private final JButton quitBtn = button("QUIT"), chatBtn = button("CHAT"), inviteBtn = button("INVITE"), joinBtn = button("JOIN"), peopleBtn = button("PEOPLE"), wipeBtn = button("WIPE");
    private final JPanel center = new JPanel(new GridBagLayout());
    private final JPanel chat = new JPanel(new BorderLayout());
    private final JPanel msgList = new JPanel();
    private final JScrollPane msgScroll = new JScrollPane(msgList);
    private final JTextField input = new JTextField();
    private final JLabel chatNote = label(" ", 11, WARN, false);
    private final JPanel relayPanel = new JPanel();
    private final JLabel relayInfo = label("", 14, GREEN, false);
    private boolean chatOpen, talking, spaceDown;
    private String problem = "";
    private volatile boolean refreshQueued;
    private final Timer ticker;

    MainWindow(MystSession session, DesktopRuntime runtime, String voiceMode) {
        super("Myst 0.4");
        this.s = session; this.runtime = runtime; this.voiceMode = voiceMode;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() { @Override public void windowClosing(WindowEvent e) { quit(); } });
        getContentPane().setBackground(BG);
        setLayout(new BorderLayout());
        setMinimumSize(new Dimension(420, 560));
        // Fit the screen: on a 768-pixel-high laptop a 760-pixel window pushes the title bar (and its close button) off the top.
        Rectangle area = usableScreen();
        setSize(Math.min(480, area.width), Math.min(760, area.height - 40));

        JPanel head = new JPanel(new BorderLayout()); head.setOpaque(false); head.setBorder(new EmptyBorder(14, 18, 6, 12));
        JPanel names = new JPanel(); names.setOpaque(false); names.setLayout(new BoxLayout(names, BoxLayout.Y_AXIS)); names.add(title); names.add(sub); names.add(sub2);
        JPanel hb = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0)); hb.setOpaque(false); hb.add(peopleBtn); hb.add(inviteBtn); hb.add(joinBtn);
        head.add(names, BorderLayout.CENTER); head.add(hb, BorderLayout.EAST);
        add(head, BorderLayout.NORTH);

        // centre: status, big button, footer
        center.setOpaque(false);
        JPanel col = new JPanel(); col.setOpaque(false); col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[] {status, ptt, foot}) c.setAlignmentX(CENTER_ALIGNMENT);
        col.add(status); col.add(Box.createVerticalStrut(18)); col.add(ptt); col.add(Box.createVerticalStrut(18)); col.add(foot);
        center.add(col);
        relayPanel.setOpaque(false); relayPanel.setLayout(new BoxLayout(relayPanel, BoxLayout.Y_AXIS)); relayPanel.setVisible(false);
        JLabel rt = label("RELAY MODE", 24, FG, true); rt.setAlignmentX(CENTER_ALIGNMENT); relayInfo.setAlignmentX(CENTER_ALIGNMENT);
        JLabel rd = label("<html><div style='text-align:center;width:300px'>This computer forwards other people's encrypted traffic and cannot read it. Nothing is stored or shown.</div></html>", 12, DIM, false);
        rd.setAlignmentX(CENTER_ALIGNMENT);
        JButton stopRelay = button("STOP RELAYING"); stopRelay.setAlignmentX(CENTER_ALIGNMENT); stopRelay.addActionListener(e -> s.setRelayMode(false));
        relayPanel.add(rt); relayPanel.add(Box.createVerticalStrut(10)); relayPanel.add(relayInfo); relayPanel.add(Box.createVerticalStrut(10)); relayPanel.add(rd); relayPanel.add(Box.createVerticalStrut(18)); relayPanel.add(stopRelay);
        center.add(relayPanel);
        add(center, BorderLayout.CENTER);

        // bottom: chat drawer + bar
        msgList.setLayout(new BoxLayout(msgList, BoxLayout.Y_AXIS)); msgList.setBackground(PANEL);
        msgScroll.setBorder(null); msgScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER); msgScroll.getViewport().setBackground(PANEL); msgScroll.setPreferredSize(new Dimension(100, 220));
        JLabel rule = label("Messages vanish 30 seconds after you read them, and at 15 minutes at the latest.", 11, DIM, false);
        rule.setBorder(new EmptyBorder(6, 12, 4, 12));
        JPanel send = new JPanel(new BorderLayout(8, 0)); send.setOpaque(false); send.setBorder(new EmptyBorder(6, 12, 10, 12));
        JButton sendBtn = button("Send");
        input.setBackground(BTN); input.setForeground(FG); input.setCaretColor(FG); input.setBorder(new EmptyBorder(8, 10, 8, 10));
        send.add(input, BorderLayout.CENTER); send.add(sendBtn, BorderLayout.EAST);
        JPanel top = new JPanel(new BorderLayout()); top.setOpaque(false); top.add(rule, BorderLayout.NORTH); top.add(chatNote, BorderLayout.SOUTH);
        chat.setBackground(PANEL); chat.add(top, BorderLayout.NORTH); chat.add(msgScroll, BorderLayout.CENTER); chat.add(send, BorderLayout.SOUTH); chat.setVisible(false);

        JPanel bar = new JPanel(new BorderLayout()); bar.setOpaque(false); bar.setBorder(new EmptyBorder(8, 14, 12, 14));
        bar.add(chatBtn, BorderLayout.WEST); bar.add(quitBtn, BorderLayout.CENTER); bar.add(wipeBtn, BorderLayout.EAST);
        JPanel south = new JPanel(new BorderLayout()); south.setBackground(BG); south.add(chat, BorderLayout.CENTER); south.add(bar, BorderLayout.SOUTH);
        add(south, BorderLayout.SOUTH);

        // actions
        chatBtn.addActionListener(e -> { chatOpen = !chatOpen; chat.setVisible(chatOpen); if (chatOpen) input.requestFocusInWindow(); refresh(); revalidate(); });
        quitBtn.addActionListener(e -> quit());
        sendBtn.addActionListener(e -> sendChat());
        input.addActionListener(e -> sendChat());
        inviteBtn.addActionListener(e -> Dialogs.invite(this, s.channelName(), s.inviteUri()));
        joinBtn.addActionListener(e -> Dialogs.join(this, s));
        peopleBtn.addActionListener(e -> Dialogs.people(this, s, runtime::addDevice));
        wipeBtn.addActionListener(e -> {
            if (JOptionPane.showConfirmDialog(this, "Erase your identity, channel key and all messages from this computer?\nThis cannot be undone.", "Panic wipe",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION) { s.panicWipe(); refresh(); }
        });

        // push to talk: mouse hold or Space (when not typing)
        ptt.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { if (SwingUtilities.isLeftMouseButton(e)) beginTalk(); }
            @Override public void mouseReleased(MouseEvent e) { endTalk(); }
        });
        JRootPane rp = getRootPane();
        int menuMask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_Q, menuMask), "quit");
        rp.getActionMap().put("quit", new AbstractAction() { public void actionPerformed(ActionEvent e) { quit(); } });
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, false), "talk-down");
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, true), "talk-up");
        rp.getActionMap().put("talk-down", new AbstractAction() { public void actionPerformed(ActionEvent e) { if (!spaceDown && !(getFocusOwner() instanceof javax.swing.text.JTextComponent)) { spaceDown = true; beginTalk(); } } });
        rp.getActionMap().put("talk-up", new AbstractAction() { public void actionPerformed(ActionEvent e) { if (spaceDown) { spaceDown = false; endTalk(); } } });

        s.setOnChange(this::queueRefresh);
        ticker = new Timer(500, e -> refresh());
        ticker.start();
        refresh();
        setLocationRelativeTo(null);
        // Never let the title bar start off-screen.
        Point at = getLocation(); Rectangle a = usableScreen();
        setLocation(Math.max(a.x, at.x), Math.max(a.y, at.y));
    }

    private static Rectangle usableScreen() {
        GraphicsConfiguration gc = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration();
        Rectangle b = gc.getBounds(); Insets in = Toolkit.getDefaultToolkit().getScreenInsets(gc);
        return new Rectangle(b.x + in.left, b.y + in.top, b.width - in.left - in.right, b.height - in.top - in.bottom);
    }

    /** Close the window and stop. If anything stalls during shutdown, exit anyway after two seconds. */
    private void quit() {
        setVisible(false);
        Thread killer = new Thread(() -> { try { Thread.sleep(2000); } catch (InterruptedException ignored) { } Runtime.getRuntime().halt(0); }, "myst-quit-failsafe");
        killer.setDaemon(true); killer.start();
        try { ticker.stop(); runtime.stop(); } catch (RuntimeException ignored) { }
        System.exit(0);
    }

    private void queueRefresh() { if (!refreshQueued) { refreshQueued = true; SwingUtilities.invokeLater(() -> { refreshQueued = false; refresh(); }); } }

    private void beginTalk() {
        if (talking || s.relayMode()) return;
        talking = true; problem = ""; ptt.setTalking(true);
        new Thread(() -> {
            boolean ok = s.startTalking();
            if (!ok) SwingUtilities.invokeLater(() -> { talking = false; ptt.setTalking(false); problem = s.floor.state().kind == FloorControl.Kind.RECEIVING ? "Channel busy" : "No microphone available"; refresh(); });
        }, "myst-ptt-start").start();
    }

    private void endTalk() {
        if (!talking) return;
        talking = false; ptt.setTalking(false);
        new Thread(() -> s.stopTalking(), "myst-ptt-stop").start();
    }

    private void sendChat() {
        String t = input.getText().trim();
        if (t.isEmpty()) return;
        if (t.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > myst.crypto.SecureText.MAX_BYTES) { chatNote.setText("  Too long (max 1024 bytes)."); return; }
        int near = s.sendChat(t);
        chatNote.setText(near > 0 ? "  Sent to " + near + " nearby" : "  Nobody in range: not delivered");
        input.setText("");
        refresh();
    }

    void refresh() {
        boolean relay = s.relayMode();
        title.setText(s.channelName());
        sub.setText("ID " + MystIdentity.pretty(s.fingerprint()).substring(0, 19) + "  ·  " + s.nearby() + " nearby");
        sub2.setText("LAN  ·  voice: " + voiceMode);
        center.getComponent(0).setVisible(!relay); relayPanel.setVisible(relay);
        chatBtn.setEnabled(!relay); inviteBtn.setEnabled(!relay);
        int unread = 0; for (EphemeralMessageStore.Message m : s.store.snapshot()) if (m.from.equals("someone")) unread++;
        chatBtn.setText(chatOpen ? "CLOSE CHAT" : unread > 0 ? "CHAT  (" + unread + ")" : "CHAT");
        peopleBtn.setText(s.joinRequests().isEmpty() ? "PEOPLE" : "PEOPLE (" + s.joinRequests().size() + ")");
        if (relay) { chatOpen = false; chat.setVisible(false); msgList.removeAll(); relayInfo.setText(s.nearby() + " nearby  ·  " + runtime.relayedCount() + " passed on"); return; }

        boolean speaking = s.floor.state().kind == FloorControl.Kind.RECEIVING;
        status.setText(speaking ? "● someone is speaking" : !problem.isEmpty() ? problem : " ");
        status.setForeground(speaking ? GREEN : WARN);
        String bid = s.lastBurstId();
        MystSession.Delivery d = bid == null ? null : s.deliveryOf(bid);
        foot.setText(d != null && d.heard > 0 ? "Heard by " + d.heard : "Heard once, never stored.");

        if (chatOpen) {
            msgList.removeAll();
            List<EphemeralMessageStore.Message> msgs = s.store.snapshot();
            if (msgs.isEmpty()) msgList.add(label("  Nothing here.", 12, DIM, false));
            for (EphemeralMessageStore.Message m : msgs) {
                s.markRead(m.id);                                           // on screen = read
                long left = s.store.msUntilDeleted(m.id);
                MystSession.Delivery dl = m.from.equals("me") ? s.deliveryOf(m.id) : null;
                String ticks = dl == null ? "" : dl.read > 0 ? "   ✓✓ read " + dl.read : dl.received > 0 ? "   ✓✓ received " + dl.received : "   ✓ sent";
                String text = m.from + ": " + m.text + ticks + (left >= 0 ? "   (" + (left + 999) / 1000 + "s)" : "");
                JLabel l = label("<html><div style='width:340px'>" + escape(text) + "</div></html>", 13, m.from.equals("me") ? FG : GREEN, false);
                l.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13)); l.setBorder(new EmptyBorder(3, 12, 3, 12));
                msgList.add(l);
            }
            msgList.revalidate(); msgList.repaint();
            JScrollBar sb = msgScroll.getVerticalScrollBar(); sb.setValue(sb.getMaximum());
        }
    }

    static String escape(String t) { return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    static JLabel label(String t, int size, Color c, boolean bold) {
        JLabel l = new JLabel(t); l.setForeground(c); l.setFont(l.getFont().deriveFont(bold ? Font.BOLD : Font.PLAIN, (float) size)); return l;
    }

    static JButton button(String t) {
        JButton b = new JButton(t); b.setBackground(BTN); b.setForeground(FG); b.setFocusPainted(false); b.setBorder(new EmptyBorder(8, 14, 8, 14)); b.setFocusable(false);
        b.setContentAreaFilled(true); b.setOpaque(true); return b;
    }

    /** The big round hold-to-talk button. */
    private static final class PttButton extends JComponent {
        private boolean talking;
        PttButton() { setPreferredSize(new Dimension(240, 240)); setMaximumSize(new Dimension(240, 240)); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); }
        void setTalking(boolean t) { talking = t; repaint(); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(talking ? RED : BTN); g.fillOval(4, 4, getWidth() - 8, getHeight() - 8);
            g.setColor(FG); g.setFont(getFont().deriveFont(Font.BOLD, 20f));
            String t = talking ? "TALKING" : "HOLD TO TALK";
            FontMetrics fm = g.getFontMetrics();
            g.drawString(t, (getWidth() - fm.stringWidth(t)) / 2, getHeight() / 2 + fm.getAscent() / 2 - 4);
            if (!talking) { g.setColor(DIM); g.setFont(getFont().deriveFont(Font.PLAIN, 11f)); String h = "or hold Space"; g.drawString(h, (getWidth() - g.getFontMetrics().stringWidth(h)) / 2, getHeight() / 2 + 28); }
            g.dispose();
        }
    }
}
