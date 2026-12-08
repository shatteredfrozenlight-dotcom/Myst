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

/** Push-to-talk is the main screen; chat slides open from the bottom; everything else lives in the side drawer (like the Android app). */
final class MainWindow extends JFrame {
    // Colours read from the Android app: dark navy surfaces, sky-blue accent, red transmit, green "someone is speaking".
    static final Color BG = new Color(0x07080D), BAR = new Color(0x13151E), PANEL = new Color(0x13151E), SHEET2 = new Color(0x10121A), FG = Color.WHITE, DIM = new Color(0x94A3B8),
        ACCENT = new Color(0x38BDF8), GREEN = new Color(0x7CFC00), SPEAK = new Color(0x00FF66), RED = new Color(0xE11D48), DANGER = new Color(0xFF6B6B), WARN = new Color(0xFBBF24),
        BTN = new Color(0x181822), PTT_IDLE = new Color(0x181822), LINE = new Color(0x27272A),
        PRIMARY = new Color(0xD0BCFF), ON_PRIMARY = new Color(0x381E72), LIGHT = new Color(0xCCCCCC), GRAY = new Color(0x888888);
    static final Font MONO = new Font(Font.MONOSPACED, Font.PLAIN, 12);

    private final MystSession s;
    private final DesktopRuntime runtime;
    private final String voiceMode;

    private final JLabel title = label("", 17, FG, true), sub = label("", 13, ACCENT, false), status = label(" ", 14, WARN, false), foot = label("Heard once, never stored.", 12, DIM, false);
    private final PttButton ptt = new PttButton();
    private final JButton chatBtn = outlineButton("OPEN CHAT");
    private final JLabel badge = new JLabel("", SwingConstants.CENTER) {
        { setForeground(BG); setFont(getFont().deriveFont(Font.BOLD, 11f)); setVisible(false); }
        @Override protected void paintComponent(Graphics g0) { Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(ACCENT); g.fillRoundRect(0, 0, getWidth(), getHeight(), 20, 20); g.dispose(); super.paintComponent(g0); }
    };
    private final JPanel center = new JPanel(new GridBagLayout());
    private final JPanel chat = new JPanel(new BorderLayout());
    private final JPanel msgList = new JPanel();
    private final JScrollPane msgScroll = new JScrollPane(msgList);
    private final JTextField input = new JTextField();
    private final JLabel chatNote = label(" ", 11, WARN, false);
    private final JPanel relayPanel = new JPanel();
    private final JLabel relayInfo = label("", 14, GREEN, false);
    private JDialog drawer;
    private boolean chatOpen, talking, spaceDown;
    private String problem = "";
    private volatile boolean refreshQueued;
    private final Timer ticker;

    MainWindow(MystSession session, DesktopRuntime runtime, String voiceMode) {
        super("Myst 1.3");
        this.s = session; this.runtime = runtime; this.voiceMode = voiceMode;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() { @Override public void windowClosing(WindowEvent e) { quit(); } });
        getContentPane().setBackground(BG);
        setLayout(new BorderLayout());
        setMinimumSize(new Dimension(380, 560));
        // Fit the screen: on a 768-pixel-high laptop a 760-pixel window pushes the title bar (and its close button) off the top.
        Rectangle area = usableScreen();
        setSize(Math.min(430, area.width), Math.min(780, area.height - 40));

        JPanel head = new JPanel(new BorderLayout(8, 0)); head.setOpaque(false); head.setBorder(new EmptyBorder(20, 20, 4, 20));
        Hamburger burger = new Hamburger(); burger.addMouseListener(new MouseAdapter() { @Override public void mouseClicked(MouseEvent e) { openDrawer(); } });
        title.setText("Myst"); title.setFont(title.getFont().deriveFont(Font.BOLD, 17f));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0)); left.setOpaque(false); left.add(burger); left.add(title);
        JPanel chip = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0)) {
            @Override protected void paintComponent(Graphics g0) { Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(BAR); g.fillRoundRect(0, 0, getWidth(), getHeight(), 24, 24); g.dispose(); }
        };
        chip.setOpaque(false); chip.setBorder(new EmptyBorder(6, 12, 6, 12)); sub.setForeground(ACCENT); sub.setFont(sub.getFont().deriveFont(Font.PLAIN, 13f)); chip.add(sub);
        JPanel cw = new JPanel(new GridBagLayout()); cw.setOpaque(false); cw.add(chip);
        head.add(left, BorderLayout.WEST); head.add(cw, BorderLayout.EAST);
        add(head, BorderLayout.NORTH);

        // centre: status, big button, footer
        center.setOpaque(false);
        JPanel col = new JPanel(); col.setOpaque(false); col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[] {status, ptt, foot}) c.setAlignmentX(CENTER_ALIGNMENT);
        col.add(status); col.add(Box.createVerticalStrut(10)); col.add(ptt); col.add(Box.createVerticalStrut(6)); col.add(foot);
        center.add(col);
        relayPanel.setOpaque(false); relayPanel.setLayout(new BoxLayout(relayPanel, BoxLayout.Y_AXIS)); relayPanel.setVisible(false);
        JLabel rt = label("RELAY MODE", 24, FG, true); rt.setAlignmentX(CENTER_ALIGNMENT); relayInfo.setAlignmentX(CENTER_ALIGNMENT);
        JLabel rd = label("<html><div style='text-align:center;width:300px'>This computer forwards other people's encrypted traffic and cannot read it. Nothing is stored or shown.</div></html>", 12, DIM, false);
        rd.setAlignmentX(CENTER_ALIGNMENT);
        JButton stopRelay = button("STOP RELAYING"); stopRelay.setAlignmentX(CENTER_ALIGNMENT); stopRelay.addActionListener(e -> s.setRelayMode(false));
        relayPanel.add(rt); relayPanel.add(Box.createVerticalStrut(10)); relayPanel.add(relayInfo); relayPanel.add(Box.createVerticalStrut(10)); relayPanel.add(rd); relayPanel.add(Box.createVerticalStrut(18)); relayPanel.add(stopRelay);
        center.add(relayPanel);
        add(center, BorderLayout.CENTER);

        // bottom: chat sheet + OPEN CHAT
        msgList.setLayout(new BoxLayout(msgList, BoxLayout.Y_AXIS)); msgList.setBackground(PANEL);
        msgScroll.setBorder(null); msgScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER); msgScroll.getViewport().setBackground(PANEL); msgScroll.setPreferredSize(new Dimension(100, 240));
        JLabel rule = label("<html>Messages vanish 30 seconds after you read them, and at 15 minutes at the latest.</html>", 11, DIM, false);
        rule.setFont(MONO.deriveFont(11f)); rule.setBorder(new EmptyBorder(2, 16, 8, 16));
        JPanel handle = new JPanel() {
            @Override protected void paintComponent(Graphics g) { super.paintComponent(g); g.setColor(LINE); g.fillRoundRect(getWidth() / 2 - 20, 8, 40, 4, 4, 4); }
        };
        handle.setBackground(PANEL); handle.setPreferredSize(new Dimension(100, 20));
        JPanel send = new JPanel(new BorderLayout(10, 0)); send.setOpaque(false); send.setBorder(new EmptyBorder(8, 16, 14, 16));
        JButton sendBtn = button("Send"); sendBtn.setBackground(ACCENT); sendBtn.setForeground(BG);
        input.setBackground(BG); input.setForeground(FG); input.setCaretColor(FG); input.setBorder(new EmptyBorder(10, 12, 10, 12));
        send.add(input, BorderLayout.CENTER); send.add(sendBtn, BorderLayout.EAST);
        JPanel top = new JPanel(new BorderLayout()); top.setOpaque(false); top.add(rule, BorderLayout.NORTH); top.add(chatNote, BorderLayout.SOUTH);
        JPanel sheetTop = new JPanel(new BorderLayout()); sheetTop.setOpaque(false); sheetTop.add(handle, BorderLayout.NORTH); sheetTop.add(top, BorderLayout.CENTER);
        chat.setBackground(PANEL); chat.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, LINE));
        chat.add(sheetTop, BorderLayout.NORTH); chat.add(msgScroll, BorderLayout.CENTER); chat.add(send, BorderLayout.SOUTH); chat.setVisible(false);

        JPanel bar = new JPanel(new BorderLayout()); bar.setOpaque(false); bar.setBorder(new EmptyBorder(8, 20, 20, 20));
        JPanel chatWrap = new JPanel(null) {
            @Override public Dimension getPreferredSize() { Dimension d = chatBtn.getPreferredSize(); return new Dimension(d.width + 12, d.height + 10); }
            @Override public void doLayout() { Dimension d = chatBtn.getPreferredSize(); chatBtn.setBounds(0, 10, d.width, d.height); badge.setBounds(d.width - 14, 0, 26, 20); }
        };
        chatWrap.setOpaque(false); chatWrap.add(badge); chatWrap.add(chatBtn);
        bar.add(chatWrap, BorderLayout.WEST); bar.add(wipeButton(), BorderLayout.EAST);
        JPanel south = new JPanel(new BorderLayout()); south.setBackground(BG); south.add(chat, BorderLayout.CENTER); south.add(bar, BorderLayout.SOUTH);
        add(south, BorderLayout.SOUTH);

        // actions
        chatBtn.addActionListener(e -> { chatOpen = !chatOpen; chat.setVisible(chatOpen); ptt.compact(chatOpen); if (chatOpen) input.requestFocusInWindow(); refresh(); revalidate(); });
        sendBtn.addActionListener(e -> sendChat());
        input.addActionListener(e -> sendChat());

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
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_M, menuMask), "menu");
        rp.getActionMap().put("menu", new AbstractAction() { public void actionPerformed(ActionEvent e) { openDrawer(); } });

        s.setOnChange(this::queueRefresh);
        ticker = new Timer(500, e -> refresh());
        ticker.start();
        refresh();
        setLocationRelativeTo(null);
        // Never let the title bar start off-screen.
        Point at = getLocation(); Rectangle a = usableScreen();
        setLocation(Math.max(a.x, at.x), Math.max(a.y, at.y));
    }

    /** The side drawer: same sections as the Android app's menu. Only things the desktop can really do are listed. */
    void openDrawer() {
        if (drawer != null && drawer.isShowing()) return;
        JDialog d = new JDialog(this); d.setUndecorated(true); drawer = d;
        JPanel p = new JPanel(); p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS)); p.setBackground(SHEET2); p.setBorder(new EmptyBorder(26, 22, 14, 22));
        JLabel app = label("MYST", 26, ACCENT, true); app.setAlignmentX(LEFT_ALIGNMENT);
        JLabel id = label("ID: " + MystIdentity.pretty(s.fingerprint()).substring(0, 19), 11, DIM, false); id.setFont(MONO.deriveFont(11f)); id.setAlignmentX(LEFT_ALIGNMENT);
        JLabel cn = label(s.channelName(), 16, FG, false); cn.setAlignmentX(LEFT_ALIGNMENT);
        p.add(app); p.add(Box.createVerticalStrut(6)); p.add(cn); p.add(Box.createVerticalStrut(2)); p.add(id); p.add(Box.createVerticalStrut(22));
        p.add(section("CHANNEL"));
        int req = s.joinRequests().size();
        p.add(item(req > 0 ? "People & Members  (" + req + " waiting)" : "People & Members", () -> Dialogs.people(this, s, runtime::addDevice)));
        p.add(item("Invite to Channel", () -> Dialogs.invite(this, s.channelName(), s.inviteUri())));
        p.add(item("Create New Channel", () -> Dialogs.createChannel(this, s)));
        p.add(item("Join Channel", () -> Dialogs.join(this, s)));
        p.add(item(s.relayMode() ? "Stop Relay Mode" : "Relay Mode (pass traffic along only)", () -> s.setRelayMode(!s.relayMode())));
        p.add(Box.createVerticalStrut(18));
        p.add(section("VOICE"));
        JLabel vm = label("<html>" + escape(voiceMode) + "</html>", 13, FG, false); vm.setAlignmentX(LEFT_ALIGNMENT); vm.setBorder(new EmptyBorder(6, 0, 6, 0)); p.add(vm);
        p.add(Box.createVerticalStrut(18));
                p.add(item("Quit", this::quit));
        p.add(Box.createVerticalGlue());
        JLabel foot2 = label("Secure · Offline · Zero Logs", 12, DIM, false); foot2.setAlignmentX(LEFT_ALIGNMENT); p.add(foot2);
        d.setContentPane(p);
        d.setSize(Math.min(300, getWidth() - 60), getHeight() - (getInsets().top));
        Point o = getLocationOnScreen(); d.setLocation(o.x, o.y + getInsets().top);
        d.addWindowFocusListener(new WindowAdapter() { @Override public void windowLostFocus(WindowEvent e) { d.dispose(); } });
        d.getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
        d.getRootPane().getActionMap().put("close", new AbstractAction() { public void actionPerformed(ActionEvent e) { d.dispose(); } });
        d.setVisible(true); d.requestFocus();
    }

    private JLabel section(String t) {
        JLabel l = label(t, 12, DIM, true); l.setAlignmentX(LEFT_ALIGNMENT); l.setBorder(new EmptyBorder(0, 0, 6, 0)); return l;
    }

    private JComponent item(String text, Runnable action) {
        JButton b = new JButton(text); b.setHorizontalAlignment(SwingConstants.LEFT); b.setContentAreaFilled(false); b.setOpaque(false); b.setFocusPainted(false); b.setFocusable(false);
        b.setForeground(FG); b.setFont(b.getFont().deriveFont(Font.PLAIN, 15f));
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, LINE), new EmptyBorder(11, 0, 11, 0)));
        b.setAlignmentX(LEFT_ALIGNMENT); b.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46)); b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> { if (drawer != null) drawer.dispose(); SwingUtilities.invokeLater(action); });
        return b;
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
        sub.setText(s.nearby() + " nearby");
        center.getComponent(0).setVisible(!relay); relayPanel.setVisible(relay);
        chatBtn.setEnabled(!relay);
        int unread = 0; for (EphemeralMessageStore.Message m : s.store.snapshot()) if (m.from.equals("someone")) unread++;
        chatBtn.setText(chatOpen ? "CLOSE CHAT" : "OPEN CHAT");
        badge.setText(String.valueOf(unread)); badge.setVisible(unread > 0 && !chatOpen);
        if (relay) { chatOpen = false; chat.setVisible(false); msgList.removeAll(); relayInfo.setText(s.nearby() + " nearby  ·  " + runtime.relayedCount() + " passed on"); return; }

        boolean speaking = s.floor.state().kind == FloorControl.Kind.RECEIVING;
        status.setText(speaking ? "● someone is speaking" : !problem.isEmpty() ? problem : " ");
        status.setForeground(speaking ? SPEAK : WARN);
        String bid = s.lastBurstId();
        MystSession.Delivery d = bid == null ? null : s.deliveryOf(bid);
        boolean live = talking || speaking;
        foot.setText(d != null && d.heard > 0 && !live ? "Heard by " + d.heard : "Heard once, never stored.");
        foot.setForeground(DIM);

        if (chatOpen) {
            msgList.removeAll();
            List<EphemeralMessageStore.Message> msgs = s.store.snapshot();
            if (msgs.isEmpty()) msgList.add(label("  Nothing here.", 12, DIM, false));
            for (EphemeralMessageStore.Message m : msgs) {
                s.markRead(m.id);                                           // on screen = read
                long left = s.store.msUntilDeleted(m.id);
                MystSession.Delivery dl = m.from.equals("me") ? s.deliveryOf(m.id) : null;
                String ticks = dl == null ? "" : dl.read > 0 ? "✓✓ read" : dl.received > 0 ? "✓✓ received" : "✓ sent";
                String timer = left >= 0 ? ((left + 999) / 1000 + "s") : "";
                String meta = (ticks.isEmpty() || timer.isEmpty()) ? ticks + timer : ticks + " · " + timer;
                JLabel l = label("<html><div style='width:340px'><span style='color:#7CFC00'>" + escape(m.from + ": ") + "</span><span style='color:#CCCCCC'>" + escape(m.text) + "</span> <span style='color:#94A3B8;font-size:9px'>"
                    + (meta.isEmpty() ? "" : "&nbsp;" + escape(meta)) + "</span></div></html>", 14, FG, false);
                l.setFont(MONO.deriveFont(14f)); l.setBorder(new EmptyBorder(4, 16, 4, 16));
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

    /** The wide accent-coloured button, like OPEN CHAT on the phone. */
    static JButton outlineButton(String t) {
        JButton b = new JButton(t) {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(isEnabled() ? PRIMARY : new Color(0x4A4458)); g.fillRoundRect(0, 0, getWidth(), getHeight(), getHeight(), getHeight()); g.dispose(); super.paintComponent(g0);
            }
        };
        b.setForeground(ON_PRIMARY); b.setFont(b.getFont().deriveFont(Font.BOLD, 14f)); b.setFocusPainted(false); b.setFocusable(false);
        b.setContentAreaFilled(false); b.setOpaque(false); b.setBorder(new EmptyBorder(11, 24, 11, 24));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return b;
    }

    /** HOLD TO WIPE: bottom right of the main screen, as on the phone. It has to be held for 1.5 seconds so it cannot be pressed by accident. */
    private JComponent wipeButton() {
        JButton b = new JButton("HOLD TO WIPE"); b.setContentAreaFilled(false); b.setOpaque(false); b.setFocusPainted(false); b.setFocusable(false); b.setBorder(new EmptyBorder(10, 8, 10, 8));
        b.setForeground(DANGER); b.setFont(b.getFont().deriveFont(Font.BOLD, 13f)); b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        Timer t = new Timer(1500, e -> { s.panicWipe(); b.setText("WIPED"); refresh(); });
        t.setRepeats(false);
        b.getModel().addChangeListener(e -> { if (b.getModel().isArmed() && b.getModel().isPressed()) { if (!t.isRunning()) t.start(); } else t.stop(); });
        JPanel w = new JPanel(new GridBagLayout()); w.setOpaque(false); w.add(b); return w;
    }

    /** Three bars, the drawer button. */
    private static final class Hamburger extends JComponent {
        Hamburger() { setPreferredSize(new Dimension(30, 24)); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); setToolTipText("Menu (Ctrl+M)"); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create(); g.setColor(FG);
            for (int i = 0; i < 3; i++) g.fillRoundRect(2, 3 + i * 8, 26, 3, 3, 3);
            g.dispose();
        }
    }

    /** The big round tap-and-hold button. Green with rings while transmitting. */
    private static final class PttButton extends JComponent {
        private boolean talking;
        PttButton() { setPreferredSize(new Dimension(300, 300)); setMaximumSize(new Dimension(300, 300)); setMinimumSize(new Dimension(150, 150)); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); }
        void setTalking(boolean t) { talking = t; repaint(); }
        void compact(boolean c) { int n = c ? 170 : 300; setPreferredSize(new Dimension(n, n)); setMaximumSize(new Dimension(n, n)); revalidate(); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2;
            double k = Math.min(w, h) / 300.0; int d = (int) (260 * k);
            if (talking) {
                g.setColor(new Color(0xE1, 0x1D, 0x48, 40)); g.fillOval(cx - (int) (144 * k), cy - (int) (144 * k), (int) (288 * k), (int) (288 * k));
                g.setColor(new Color(0xE1, 0x1D, 0x48, 70)); g.fillOval(cx - (int) (128 * k), cy - (int) (128 * k), (int) (256 * k), (int) (256 * k));
            }
            g.setColor(talking ? RED : PTT_IDLE); g.fillOval(cx - d / 2, cy - d / 2, d, d);
            if (!talking) { g.setColor(LINE); g.setStroke(new BasicStroke(2f)); g.drawOval(cx - d / 2, cy - d / 2, d, d); }
            String big = talking ? "TRANSMITTING" : "PUSH TO TALK", small = talking ? "" : "Hold & speak";
            g.setColor(FG); g.setFont(getFont().deriveFont(Font.BOLD, (float) (17 * Math.max(0.75, k))));
            FontMetrics fm = g.getFontMetrics(); g.drawString(big, cx - fm.stringWidth(big) / 2, cy + 2);
            boolean tiny = k < 0.7;
            if (!tiny && !small.isEmpty()) { g.setColor(talking ? FG : DIM); g.setFont(getFont().deriveFont(Font.PLAIN, 11f)); fm = g.getFontMetrics(); g.drawString(small, cx - fm.stringWidth(small) / 2, cy + (int) (26 * k)); }
            g.dispose();
        }
    }
}
