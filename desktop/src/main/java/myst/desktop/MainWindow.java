package myst.desktop;

import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.List;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import myst.core.EphemeralMessageStore;
import myst.core.FloorControl;
import myst.crypto.MystIdentity;
import myst.session.MystSession;

/**
 * Push-to-talk is the main screen; chat is a bottom sheet; everything else is in the side drawer.
 * Layout, colours, sizes and wording follow the Android app's MainActivity.kt.
 */
final class MainWindow extends JFrame {
    // Colours from MainActivity.kt
    static final Color SKY = new Color(0x38BDF8), CYAN = new Color(0x00F2FE), SURFACE = new Color(0x13151E), SHEET = new Color(0x10121A), DIVIDER = new Color(0x27272A),
        MUTED = new Color(0x94A3B8), FAINT = new Color(0x64748B), FOOTER = new Color(0x71717A), AMBER = new Color(0xFBBF24), LIME = new Color(0x7CFC00), SIGNAL = new Color(0x00FF66),
        CORAL = new Color(0xFF6B6B), ROSE = new Color(0xE11D48), TRACK = new Color(0x1E3A8A);
    // Material 3 dark defaults (the app uses darkColorScheme()) for dialogs and the default button
    static final Color DIALOG = new Color(0x2B2930), ON_DIALOG = new Color(0xCAC4D0), TITLE = new Color(0xE6E0E9), PRIMARY = new Color(0xD0BCFF), ON_PRIMARY = new Color(0x381E72);
    // Names the dialogs use
    static final Color BG = new Color(0x070B14), PANEL = DIALOG, FG = Color.WHITE, DIM = MUTED, GREEN = LIME, WARN = AMBER, BTN = new Color(0x3A3640), RED = ROSE;
    static final Font MONO = new Font(Font.MONOSPACED, Font.PLAIN, 12);

    private final MystSession s;
    private final DesktopRuntime runtime;
    private final String voiceMode;

    private final JLabel status = mono("", 14, AMBER), foot = mono("zero logs · encrypted · ephemeral", 11, FAINT), chipText = label("", 11, SKY, false), chatNote = label(" ", 11, AMBER, false);
    private final Dot dot = new Dot();
    private final PttButton ptt = new PttButton();
    private final JButton chatBtn = pill("OPEN CHAT", SURFACE, SKY);
    private final JLabel badge = new JLabel("", SwingConstants.CENTER) {
        { setForeground(new Color(0x601410)); setFont(getFont().deriveFont(Font.BOLD, 11f)); setVisible(false); }
        @Override protected void paintComponent(Graphics g0) { Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(new Color(0xF2B8B5)); g.fillRoundRect(0, 0, getWidth(), getHeight(), 20, 20); g.dispose(); super.paintComponent(g0); }
    };
    private final JPanel chat = new JPanel(new BorderLayout());
    private final JPanel msgList = new JPanel();
    private final JScrollPane msgScroll = new JScrollPane(msgList);
    private final JTextField input = new JTextField();
    private final JButton sendBtn = pill("Send", PRIMARY, ON_PRIMARY);
    private final JPanel center = new JPanel(new GridBagLayout());
    private final JPanel relayPanel = new JPanel();
    private final JLabel relayInfo = mono("", 14, LIME);
    private JDialog drawer;
    private boolean chatOpen, talking, keyDown;
    private int talkKey = KeyEvent.VK_SPACE;
    private int searchPhase;
    private long phaseAt = System.currentTimeMillis();
    private String problem = "";
    private volatile boolean refreshQueued;
    private final Timer ticker;

    MainWindow(MystSession session, DesktopRuntime runtime, String voiceMode) {
        super("Myst 1.4");
        this.s = session; this.runtime = runtime; this.voiceMode = voiceMode;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() { @Override public void windowClosing(WindowEvent e) { quit(); } });
        setMinimumSize(new Dimension(400, 580));
        Rectangle area = usableScreen();   // never taller than the screen: the title bar (and close button) must stay reachable
        setSize(Math.min(440, area.width), Math.min(800, area.height - 40));

        JPanel root = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setPaint(new LinearGradientPaint(0, 0, 0, getHeight(), new float[] {0f, 0.5f, 1f}, new Color[] {new Color(0x0F172A), new Color(0x070B14), new Color(0x02040A)}));
                g.fillRect(0, 0, getWidth(), getHeight()); g.dispose();
            }
        };
        root.setBorder(new EmptyBorder(20, 20, 20, 20));
        setContentPane(root);

        // top bar: menu, lock, "Myst", status chip
        JPanel top = new JPanel(new BorderLayout()); top.setOpaque(false);
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0)); left.setOpaque(false);
        Hamburger burger = new Hamburger(); burger.addMouseListener(new MouseAdapter() { @Override public void mouseClicked(MouseEvent e) { openDrawer(); } });
        JLabel name = mono("Myst", 16, Color.WHITE);
        left.add(burger); left.add(new Lock(18)); left.add(name);
        JPanel chip = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 0)) {
            @Override protected void paintComponent(Graphics g0) { Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(SURFACE); g.fillRoundRect(0, 0, getWidth(), getHeight(), 24, 24); g.dispose(); }
        };
        chip.setOpaque(false); chip.setBorder(new EmptyBorder(6, 12, 6, 12)); chip.add(dot); chip.add(chipText);
        JPanel cw = new JPanel(new GridBagLayout()); cw.setOpaque(false); cw.add(chip);
        top.add(left, BorderLayout.WEST); top.add(cw, BorderLayout.EAST);
        root.add(top, BorderLayout.NORTH);

        // centre: status, button, footer
        center.setOpaque(false);
        JPanel col = new JPanel(); col.setOpaque(false); col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[] {status, ptt, foot}) c.setAlignmentX(CENTER_ALIGNMENT);
        col.add(status); col.add(Box.createVerticalStrut(18)); col.add(ptt); col.add(Box.createVerticalStrut(18)); col.add(foot);
        center.add(col);
        relayPanel.setOpaque(false); relayPanel.setLayout(new BoxLayout(relayPanel, BoxLayout.Y_AXIS)); relayPanel.setVisible(false);
        JLabel rt = label("RELAY MODE", 28, Color.WHITE, false); rt.setAlignmentX(CENTER_ALIGNMENT); relayInfo.setAlignmentX(CENTER_ALIGNMENT);
        JLabel rd = label("<html><div style='text-align:center;width:300px'>This computer forwards other people's encrypted traffic and cannot read it. Nothing is stored or shown.</div></html>", 12, Color.GRAY, false);
        rd.setAlignmentX(CENTER_ALIGNMENT);
        JButton stop = outlined("STOP RELAYING"); stop.setAlignmentX(CENTER_ALIGNMENT); stop.addActionListener(e -> s.setRelayMode(false));
        relayPanel.add(rt); relayPanel.add(Box.createVerticalStrut(12)); relayPanel.add(relayInfo); relayPanel.add(Box.createVerticalStrut(12)); relayPanel.add(rd); relayPanel.add(Box.createVerticalStrut(24)); relayPanel.add(stop);
        center.add(relayPanel);
        root.add(center, BorderLayout.CENTER);

        // bottom: chat sheet, then OPEN CHAT (with unread badge) and HOLD TO WIPE
        msgList.setLayout(new BoxLayout(msgList, BoxLayout.Y_AXIS)); msgList.setBackground(SHEET);
        msgScroll.setBorder(null); msgScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER); msgScroll.getViewport().setBackground(SHEET); msgScroll.setPreferredSize(new Dimension(100, 220));
        JLabel rule = label("<html>Messages vanish 30 seconds after you read them, and at 15 minutes at the latest.</html>", 11, Color.GRAY, false);
        JPanel handle = new JPanel() { @Override protected void paintComponent(Graphics g) { super.paintComponent(g); g.setColor(new Color(0x49454F)); g.fillRoundRect(getWidth() / 2 - 16, 8, 32, 4, 4, 4); } };
        handle.setBackground(SHEET); handle.setPreferredSize(new Dimension(100, 20));
        JPanel head = new JPanel(new BorderLayout()); head.setOpaque(false); head.setBorder(new EmptyBorder(0, 16, 6, 16)); head.add(rule, BorderLayout.CENTER);
        JPanel sheetTop = new JPanel(new BorderLayout()); sheetTop.setOpaque(false); sheetTop.add(handle, BorderLayout.NORTH); sheetTop.add(head, BorderLayout.CENTER);
        input.setBackground(new Color(0x1B1E27)); input.setForeground(Color.WHITE); input.setCaretColor(Color.WHITE);
        input.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(0x938F99), 1, true), new EmptyBorder(12, 14, 12, 14)));
        JPanel send = new JPanel(new BorderLayout(8, 0)); send.setOpaque(false); send.setBorder(new EmptyBorder(6, 16, 16, 16));
        send.add(input, BorderLayout.CENTER); send.add(sendBtn, BorderLayout.EAST);
        JPanel noteWrap = new JPanel(new BorderLayout()); noteWrap.setOpaque(false); noteWrap.setBorder(new EmptyBorder(0, 16, 0, 16)); noteWrap.add(chatNote);
        JPanel bottomOfSheet = new JPanel(new BorderLayout()); bottomOfSheet.setOpaque(false); bottomOfSheet.add(noteWrap, BorderLayout.NORTH); bottomOfSheet.add(send, BorderLayout.SOUTH);
        chat.setBackground(SHEET); chat.add(sheetTop, BorderLayout.NORTH); chat.add(msgScroll, BorderLayout.CENTER); chat.add(bottomOfSheet, BorderLayout.SOUTH); chat.setVisible(false);
        sendBtn.setEnabled(false);
        input.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            void ch() { sendBtn.setEnabled(!input.getText().trim().isEmpty()); }
            public void insertUpdate(javax.swing.event.DocumentEvent e) { ch(); } public void removeUpdate(javax.swing.event.DocumentEvent e) { ch(); } public void changedUpdate(javax.swing.event.DocumentEvent e) { ch(); }
        });

        JPanel wrap = new JPanel(null) {
            @Override public Dimension getPreferredSize() { Dimension d = chatBtn.getPreferredSize(); return new Dimension(d.width + 12, d.height + 10); }
            @Override public void doLayout() { Dimension d = chatBtn.getPreferredSize(); chatBtn.setBounds(0, 10, d.width, d.height); badge.setBounds(d.width - 14, 0, 26, 20); }
        };
        wrap.setOpaque(false); wrap.add(badge); wrap.add(chatBtn);
        JPanel bar = new JPanel(new BorderLayout()); bar.setOpaque(false); bar.add(wrap, BorderLayout.WEST); bar.add(wipe(), BorderLayout.EAST);
        JPanel south = new JPanel(new BorderLayout()); south.setOpaque(false); south.add(chat, BorderLayout.CENTER); south.add(bar, BorderLayout.SOUTH);
        root.add(south, BorderLayout.SOUTH);

        chatBtn.addActionListener(e -> { chatOpen = !chatOpen; chat.setVisible(chatOpen); ptt.compact(chatOpen); chatBtn.setText(chatOpen ? "CLOSE CHAT" : "OPEN CHAT"); if (chatOpen) input.requestFocusInWindow(); refresh(); revalidate(); });
        sendBtn.addActionListener(e -> sendChat());
        input.addActionListener(e -> sendChat());

        ptt.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { if (SwingUtilities.isLeftMouseButton(e)) beginTalk(); }
            @Override public void mouseReleased(MouseEvent e) { endTalk(); }
        });
        installKeys();

        s.setOnChange(this::queueRefresh);
        ticker = new Timer(500, e -> refresh());
        ticker.start();
        refresh();
        setLocationRelativeTo(null);
        Point at = getLocation(); Rectangle a = usableScreen();
        setLocation(Math.max(a.x, at.x), Math.max(a.y, at.y));
    }

    private void installKeys() {
        JRootPane rp = getRootPane();
        int menuMask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        InputMap im = rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Q, menuMask), "quit");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_M, menuMask), "menu");
        rp.getActionMap().put("quit", new AbstractAction() { public void actionPerformed(ActionEvent e) { quit(); } });
        rp.getActionMap().put("menu", new AbstractAction() { public void actionPerformed(ActionEvent e) { openDrawer(); } });
        // The talk key (Space unless remapped) is read through a key dispatcher so remapping needs no re-registration.
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(ev -> {
            if (!isActive() || ev.getKeyCode() != talkKey || keyMapping != null) return false;
            if (getFocusOwner() instanceof javax.swing.text.JTextComponent) return false;
            if (ev.getID() == KeyEvent.KEY_PRESSED && !keyDown) { keyDown = true; beginTalk(); return true; }
            if (ev.getID() == KeyEvent.KEY_RELEASED && keyDown) { keyDown = false; endTalk(); return true; }
            return ev.getID() != KeyEvent.KEY_TYPED && keyDown;
        });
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

    // ---------- drawer ----------

    private JDialog keyMapping;

    void openDrawer() {
        if (drawer != null && drawer.isShowing()) return;
        JDialog d = new JDialog(this); d.setUndecorated(true); drawer = d;
        JPanel p = new JPanel(); p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS)); p.setBackground(SHEET); p.setBorder(new EmptyBorder(24, 24, 16, 24));
        JPanel logo = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0)); logo.setOpaque(false); logo.setAlignmentX(LEFT_ALIGNMENT); logo.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        logo.add(new Lock(24)); logo.add(mono("MYST", 24, SKY));
        p.add(logo); p.add(Box.createVerticalStrut(12));
        JLabel cn = label(s.channelName(), 16, Color.WHITE, false); cn.setAlignmentX(LEFT_ALIGNMENT); p.add(cn); p.add(Box.createVerticalStrut(4));
        JLabel id = mono("ID: " + MystIdentity.pretty(s.fingerprint()).substring(0, 16), 11, MUTED); id.setAlignmentX(LEFT_ALIGNMENT); p.add(id);
        p.add(divider(20));
        int req = s.joinRequests().size();
        p.add(item("People & Members", req > 0 ? String.valueOf(req) : null, () -> Dialogs.people(this, s, runtime::addDevice)));
        p.add(Box.createVerticalStrut(8)); p.add(item("Invite to Channel", null, () -> Dialogs.invite(this, s.channelName(), s.inviteUri())));
        p.add(Box.createVerticalStrut(8)); p.add(item("Join Channel", null, () -> Dialogs.join(this, s)));
        p.add(Box.createVerticalStrut(8)); p.add(item("Map Hardware PTT Button", null, this::mapKey));
        p.add(Box.createVerticalStrut(8)); p.add(item("Join / Configure Relay", null, this::relayDialog));
        p.add(Box.createVerticalStrut(8)); p.add(item("Create New Channel", null, () -> Dialogs.createChannel(this, s)));
        p.add(divider(16));
        p.add(switchRow("VOX Voice Activation", "Transmit automatically on speech", false, false, true));
        p.add(Box.createVerticalStrut(12));
        JLabel tr = label("Transports (WLAN → Wi-Fi Direct → BLE)", 11, SKY, false); tr.setAlignmentX(LEFT_ALIGNMENT); p.add(tr); p.add(Box.createVerticalStrut(6));
        p.add(switchRow("WLAN / LAN", null, true, false, false));
        p.add(switchRow("Wi-Fi Direct / Aware", null, false, false, false));
        p.add(switchRow("Bluetooth LE (BLE)", null, false, false, false));
        JLabel note = label("<html>Voice: " + escape(voiceMode) + ". On a computer only LAN is available; VOX and the other radios are phone features.</html>", 10, FOOTER, false); note.setAlignmentX(LEFT_ALIGNMENT); note.setBorder(new EmptyBorder(8, 12, 0, 0)); p.add(note);
        p.add(Box.createVerticalGlue());
        JLabel ft = label("Secure · Offline · Zero Logs", 11, FOOTER, false); ft.setAlignmentX(LEFT_ALIGNMENT); p.add(ft);
        p.add(Box.createVerticalStrut(6));
        JButton q = new JButton("Quit"); q.setContentAreaFilled(false); q.setBorder(new EmptyBorder(4, 0, 0, 0)); q.setForeground(FOOTER); q.setFocusable(false); q.setAlignmentX(LEFT_ALIGNMENT); q.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        q.addActionListener(e -> { d.dispose(); quit(); }); p.add(q);
        d.setContentPane(p);
        d.setSize(Math.min(300, getWidth() - 40), getHeight() - getInsets().top);
        Point o = getLocationOnScreen(); d.setLocation(o.x, o.y + getInsets().top);
        d.addWindowFocusListener(new WindowAdapter() { @Override public void windowLostFocus(WindowEvent e) { d.dispose(); } });
        d.getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
        d.getRootPane().getActionMap().put("close", new AbstractAction() { public void actionPerformed(ActionEvent e) { d.dispose(); } });
        d.setVisible(true); d.requestFocus();
    }

    private static JComponent divider(int vgap) {
        JPanel w = new JPanel(new BorderLayout()); w.setOpaque(false); w.setBorder(new EmptyBorder(vgap, 0, vgap, 0)); w.setAlignmentX(LEFT_ALIGNMENT); w.setMaximumSize(new Dimension(Integer.MAX_VALUE, 2 * vgap + 1));
        JPanel l = new JPanel(); l.setBackground(DIVIDER); l.setPreferredSize(new Dimension(10, 1)); w.add(l); return w;
    }

    private JComponent item(String text, String badgeText, Runnable action) {
        JPanel row = new JPanel(new BorderLayout()); row.setOpaque(false); row.setAlignmentX(LEFT_ALIGNMENT); row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48)); row.setBorder(new EmptyBorder(0, 16, 0, 16));
        JLabel l = label(text, 14, new Color(0xE6E0E9), false); row.add(l, BorderLayout.CENTER);
        if (badgeText != null) { JLabel b = label(badgeText, 11, new Color(0x601410), true); b.setOpaque(true); b.setBackground(new Color(0xF2B8B5)); b.setBorder(new EmptyBorder(1, 7, 1, 7)); row.add(b, BorderLayout.EAST); }
        row.setPreferredSize(new Dimension(10, 46)); row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        row.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { if (drawer != null) drawer.dispose(); SwingUtilities.invokeLater(action); }
            @Override public void mouseEntered(MouseEvent e) { row.setOpaque(true); row.setBackground(new Color(0x1B1E2A)); row.repaint(); }
            @Override public void mouseExited(MouseEvent e) { row.setOpaque(false); row.repaint(); }
        });
        return row;
    }

    private JComponent switchRow(String text, String sub, boolean on, boolean unused, boolean big) {
        JPanel row = new JPanel(new BorderLayout(8, 0)); row.setOpaque(false); row.setAlignmentX(LEFT_ALIGNMENT); row.setBorder(new EmptyBorder(big ? 4 : 2, 12, big ? 4 : 2, 12)); row.setMaximumSize(new Dimension(Integer.MAX_VALUE, big ? 56 : 36));
        JPanel t = new JPanel(); t.setOpaque(false); t.setLayout(new BoxLayout(t, BoxLayout.Y_AXIS));
        t.add(label(text, big ? 14 : 12, Color.WHITE, false));
        if (sub != null) t.add(label(sub, 11, MUTED, false));
        row.add(t, BorderLayout.CENTER); row.add(new Switch(on), BorderLayout.EAST);
        return row;
    }

    // ---------- relay and hardware key dialogs ----------

    private void relayDialog() {
        JDialog d = new JDialog(this, "Join & Configure Relay", true);
        JPanel p = new JPanel(); p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS)); p.setBackground(DIALOG); p.setBorder(new EmptyBorder(24, 24, 16, 24));
        JLabel t = label("Join & Configure Relay", 22, TITLE, false); t.setAlignmentX(LEFT_ALIGNMENT);
        JLabel b = label("<html><div style='width:300px'>Extend communication range by relaying encrypted packets. Offline local relays are recommended; online relays are used at your own risk.</div></html>", 12, MUTED, false); b.setAlignmentX(LEFT_ALIGNMENT);
        JTextField ip = new JTextField(22); ip.setAlignmentX(LEFT_ALIGNMENT); ip.setBackground(DIALOG); ip.setForeground(Color.WHITE); ip.setCaretColor(Color.WHITE);
        ip.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(DIVIDER, 1, true), new EmptyBorder(12, 14, 12, 14)));
        JLabel hint = label("Relay IP:Port (e.g. 192.168.1.50:7777)", 11, MUTED, false); hint.setAlignmentX(LEFT_ALIGNMENT);
        JLabel err = label(" ", 11, CORAL, false); err.setAlignmentX(LEFT_ALIGNMENT);
        p.add(t); p.add(Box.createVerticalStrut(16)); p.add(b); p.add(Box.createVerticalStrut(12)); p.add(ip); p.add(Box.createVerticalStrut(4)); p.add(hint); p.add(err);
        JPanel bs = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0)); bs.setOpaque(false); bs.setAlignmentX(LEFT_ALIGNMENT);
        JButton stop = textButton("Stop Relay"), go = textButton("Connect & Relay");
        stop.addActionListener(e -> { s.setRelayMode(false); d.dispose(); });
        go.addActionListener(e -> {
            String h = ip.getText().trim(); int c = h.indexOf(':'); if (c > 0) h = h.substring(0, c);
            if (!h.isEmpty() && !runtime.addDevice(h)) { err.setText("Enter a local address like 192.168.1.50."); return; }
            s.setRelayMode(true); d.dispose();
        });
        bs.add(stop); bs.add(go); p.add(bs);
        d.setContentPane(p); d.getRootPane().setDefaultButton(go); d.pack(); d.setLocationRelativeTo(this);
        d.getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
        d.getRootPane().getActionMap().put("close", new AbstractAction() { public void actionPerformed(ActionEvent e) { d.dispose(); } });
        d.setVisible(true);
    }

    private void mapKey() {
        JDialog d = new JDialog(this, "Map Hardware PTT Button", true); keyMapping = d;
        JPanel p = new JPanel(); p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS)); p.setBackground(DIALOG); p.setBorder(new EmptyBorder(24, 24, 16, 24));
        JLabel t = label("Map Hardware PTT Button", 22, TITLE, false); t.setAlignmentX(LEFT_ALIGNMENT);
        JLabel cur = label("Current key: " + KeyEvent.getKeyText(talkKey), 14, Color.WHITE, false); cur.setAlignmentX(LEFT_ALIGNMENT);
        JLabel b = label("<html><div style='width:300px'>Press any key on your keyboard now to map it as your push-to-talk trigger. Escape cancels.</div></html>", 12, MUTED, false); b.setAlignmentX(LEFT_ALIGNMENT);
        p.add(t); p.add(Box.createVerticalStrut(16)); p.add(cur); p.add(Box.createVerticalStrut(12)); p.add(b); p.add(Box.createVerticalStrut(16));
        JButton done = textButton("Done"); done.setAlignmentX(RIGHT_ALIGNMENT); done.addActionListener(e -> d.dispose()); p.add(done);
        d.setContentPane(p); d.pack(); d.setLocationRelativeTo(this);
        d.addKeyListener(new KeyAdapter() { @Override public void keyPressed(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.VK_ESCAPE) { d.dispose(); return; }
            if (e.getKeyCode() == KeyEvent.VK_SHIFT || e.getKeyCode() == KeyEvent.VK_CONTROL || e.getKeyCode() == KeyEvent.VK_ALT) return;
            talkKey = e.getKeyCode(); cur.setText("Current key: " + KeyEvent.getKeyText(talkKey));
        } });
        d.addWindowListener(new WindowAdapter() { @Override public void windowClosed(WindowEvent e) { keyMapping = null; } });
        d.setFocusable(true); d.setVisible(true);
    }

    // ---------- talking and chat ----------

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
        if (t.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > myst.crypto.SecureText.MAX_BYTES) { chatNote.setText("Too long (max 1024 bytes)."); return; }
        int near = s.sendChat(t);
        chatNote.setText(near > 0 ? "Sent to " + near + " nearby" : "Nobody in range: not delivered");
        input.setText("");
        refresh();
    }

    void refresh() {
        boolean relay = s.relayMode();
        int nearby = s.nearby();
        if (nearby == 0) { long now = System.currentTimeMillis(); if (now - phaseAt > 12000) { phaseAt = now; searchPhase = (searchPhase + 1) % 3; } } else phaseAt = System.currentTimeMillis();
        String search = searchPhase == 0 ? "LAN · Searching" : searchPhase == 1 ? "Wi-Fi Direct · Off" : "BLE · Off";
        chipText.setText(nearby > 0 ? nearby + " nearby · Active" : search);
        dot.setColor(nearby > 0 ? SIGNAL : SKY);
        center.getComponent(0).setVisible(!relay); relayPanel.setVisible(relay);
        int unread = s.store.snapshot().size();
        chatBtn.setEnabled(!relay);
        badge.setText(String.valueOf(unread)); badge.setVisible(unread > 0 && !chatOpen);
        if (relay) { chatOpen = false; chat.setVisible(false); msgList.removeAll(); relayInfo.setText(nearby + " nearby  ·  " + runtime.relayedCount() + " passed on"); return; }

        boolean speaking = s.floor.state().kind == FloorControl.Kind.RECEIVING;
        status.setText(speaking ? "◈ incoming transmission..." : !problem.isEmpty() ? problem : " ");
        status.setForeground(speaking ? CYAN : AMBER);
        String bid = s.lastBurstId();
        MystSession.Delivery dl0 = bid == null ? null : s.deliveryOf(bid);
        foot.setText(dl0 != null && dl0.heard > 0 ? "Heard by " + dl0.heard : "zero logs · encrypted · ephemeral");

        if (chatOpen) {
            msgList.removeAll();
            List<EphemeralMessageStore.Message> msgs = s.store.snapshot();
            if (msgs.isEmpty()) msgList.add(pad(label("Nothing here.", 13, Color.GRAY, false)));
            for (EphemeralMessageStore.Message m : msgs) {
                s.markRead(m.id);                                           // on screen = read
                long left = s.store.msUntilDeleted(m.id);
                MystSession.Delivery dl = m.from.equals("me") ? s.deliveryOf(m.id) : null;
                String ticks = dl == null ? "" : dl.read > 0 ? "  ✓✓ read " + dl.read : dl.received > 0 ? "  ✓✓ received " + dl.received : "  ✓ sent";
                String text = m.from + ": " + m.text + ticks + (left >= 0 ? "  (" + (left + 999) / 1000 + "s)" : "");
                JLabel l = label("<html><div style='width:340px'>" + escape(text) + "</div></html>", 13, LIME, false);
                l.setFont(MONO.deriveFont(13f)); msgList.add(pad(l));
            }
            msgList.revalidate(); msgList.repaint();
            JScrollBar sb = msgScroll.getVerticalScrollBar(); sb.setValue(sb.getMaximum());
        }
    }

    private static JComponent pad(JComponent c) { JPanel p = new JPanel(new BorderLayout()); p.setOpaque(false); p.setBorder(new EmptyBorder(3, 16, 3, 16)); p.add(c); p.setAlignmentX(LEFT_ALIGNMENT); return p; }

    static String escape(String t) { return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    // ---------- small widgets and helpers ----------

    static JLabel label(String t, int size, Color c, boolean bold) {
        JLabel l = new JLabel(t); l.setForeground(c); l.setFont(l.getFont().deriveFont(bold ? Font.BOLD : Font.PLAIN, (float) size)); return l;
    }

    static JLabel mono(String t, int size, Color c) {
        JLabel l = new JLabel(t); l.setForeground(c); l.setFont(MONO.deriveFont((float) size)); return l;
    }

    /** Material "TextButton": no fill, lavender text. Used in dialogs. */
    static JButton textButton(String t) {
        JButton b = new JButton(t); b.setForeground(PRIMARY); b.setContentAreaFilled(false); b.setOpaque(false); b.setFocusPainted(false); b.setFocusable(false);
        b.setBorder(new EmptyBorder(8, 12, 8, 12)); b.setFont(b.getFont().deriveFont(Font.BOLD, 13f)); b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); return b;
    }

    static JButton button(String t) { return textButton(t); }

    static JButton outlined(String t) {
        JButton b = new JButton(t); b.setForeground(PRIMARY); b.setContentAreaFilled(false); b.setOpaque(false); b.setFocusPainted(false); b.setFocusable(false);
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(0x938F99), 1, true), new EmptyBorder(10, 24, 10, 24))); b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); return b;
    }

    /** A fully rounded filled button (Material Button with RoundedCornerShape(24.dp)). */
    static JButton pill(String t, Color bg, Color fg) {
        JButton b = new JButton(t) {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(isEnabled() ? bg : new Color(0x1D1B20)); g.fillRoundRect(0, 0, getWidth(), getHeight(), 48, 48); g.dispose(); super.paintComponent(g0);
            }
        };
        b.setForeground(fg); b.setFont(b.getFont().deriveFont(Font.BOLD, 14f)); b.setFocusPainted(false); b.setFocusable(false); b.setContentAreaFilled(false); b.setOpaque(false);
        b.setBorder(new EmptyBorder(11, 24, 11, 24)); b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); return b;
    }

    /** HOLD TO WIPE: long press (half a second), like the phone. */
    private JComponent wipe() {
        JLabel l = label("HOLD TO WIPE", 12, CORAL, true); l.setBorder(new EmptyBorder(12, 12, 12, 12)); l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        Timer t = new Timer(500, e -> { s.panicWipe(); l.setText("WIPED"); refresh(); Timer back = new Timer(2000, x -> l.setText("HOLD TO WIPE")); back.setRepeats(false); back.start(); });
        t.setRepeats(false);
        l.addMouseListener(new MouseAdapter() { @Override public void mousePressed(MouseEvent e) { t.start(); } @Override public void mouseReleased(MouseEvent e) { t.stop(); } @Override public void mouseExited(MouseEvent e) { t.stop(); } });
        JPanel w = new JPanel(new GridBagLayout()); w.setOpaque(false); w.add(l); return w;
    }

    private static final class Dot extends JComponent {
        private Color c = SKY;
        Dot() { setPreferredSize(new Dimension(8, 8)); }
        void setColor(Color c) { this.c = c; repaint(); }
        @Override protected void paintComponent(Graphics g0) { Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(c); g.fillOval(0, 0, 8, 8); g.dispose(); }
    }

    /** Material "Lock" icon. */
    private static final class Lock extends JComponent {
        private final int n;
        Lock(int n) { this.n = n; setPreferredSize(new Dimension(n, n)); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(SKY);
            double k = n / 24.0;
            g.fill(new RoundRectangle2D.Double(4 * k, 10 * k, 16 * k, 12 * k, 3 * k, 3 * k));
            g.setStroke(new BasicStroke((float) (2.2 * k))); g.draw(new Arc2D.Double(7 * k, 2.5 * k, 10 * k, 12 * k, 0, 180, Arc2D.OPEN));
            g.setColor(new Color(0x10121A)); g.fill(new Ellipse2D.Double(10.8 * k, 14 * k, 2.4 * k, 2.4 * k));
            g.dispose();
        }
    }

    private static final class Hamburger extends JComponent {
        Hamburger() { setPreferredSize(new Dimension(40, 32)); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); setToolTipText("Menu (Ctrl+M)"); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(SKY);
            for (int i = 0; i < 3; i++) g.fillRoundRect(8, 9 + i * 6, 24, 2, 2, 2);
            g.dispose();
        }
    }

    /** Material 3 switch. Greyed when the feature does not exist on a computer. */
    private static final class Switch extends JComponent {
        private final boolean on;
        Switch(boolean on) { this.on = on; setPreferredSize(new Dimension(52, 32)); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int y = (getHeight() - 32) / 2;
            if (on) { g.setColor(TRACK); g.fillRoundRect(0, y, 52, 32, 32, 32); g.setColor(SKY); g.fillOval(24, y + 4, 24, 24); }
            else { g.setColor(new Color(0x36343B)); g.fillRoundRect(0, y, 52, 32, 32, 32); g.setColor(new Color(0x49454F)); g.drawRoundRect(0, y, 51, 31, 32, 32); g.setColor(new Color(0x938F99)); g.fillOval(8, y + 8, 16, 16); }
            g.dispose();
        }
    }

    /** The big tap-and-hold button: glowing halo, gradient disc with a gradient border. Sizes follow the app (320 / 300 / 240 dp). */
    private static final class PttButton extends JComponent {
        private boolean talking;
        PttButton() { setPreferredSize(new Dimension(320, 320)); setMaximumSize(new Dimension(320, 320)); setMinimumSize(new Dimension(150, 150)); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); }
        void setTalking(boolean t) { talking = t; repaint(); }
        void compact(boolean c) { int n = c ? 190 : 320; setPreferredSize(new Dimension(n, n)); setMaximumSize(new Dimension(n, n)); revalidate(); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight(); double k = Math.min(w, h) / 320.0; float cx = w / 2f, cy = h / 2f;
            // halo (300 dp): radial gradient, strongest at the centre, fading out
            float hr = (float) (150 * k);
            Color[] halo = talking
                ? new Color[] {new Color(0xF4, 0x3F, 0x5E, 153), new Color(0xE1, 0x1D, 0x48, 51), new Color(0xE1, 0x1D, 0x48, 0)}
                : new Color[] {new Color(0x00, 0xF2, 0xFE, 128), new Color(0x38, 0xBD, 0xF8, 51), new Color(0x38, 0xBD, 0xF8, 0)};
            g.setPaint(new RadialGradientPaint(cx, cy, hr, new float[] {0f, 0.5f, 1f}, halo)); g.fill(new Ellipse2D.Float(cx - hr, cy - hr, 2 * hr, 2 * hr));
            // disc (240 dp): diagonal gradient
            float r = (float) (120 * k); Ellipse2D disc = new Ellipse2D.Float(cx - r, cy - r, 2 * r, 2 * r);
            g.setPaint(talking ? new GradientPaint(cx - r, cy - r, new Color(0xFB7185), cx + r, cy + r, new Color(0xE11D48)) : new GradientPaint(cx - r, cy - r, new Color(0x1E293B), cx + r, cy + r, new Color(0x0F172A)));
            g.fill(disc);
            // 3 dp border with its own gradient
            float bw = (float) (3 * k); g.setStroke(new BasicStroke(bw));
            g.setPaint(talking ? new GradientPaint(cx - r, cy - r, Color.WHITE, cx + r, cy + r, new Color(0xFDA4AF)) : new GradientPaint(cx - r, cy - r, new Color(0x00F2FE), cx + r, cy + r, new Color(0x38BDF8)));
            g.draw(new Ellipse2D.Float(cx - r + bw / 2, cy - r + bw / 2, 2 * r - bw, 2 * r - bw));
            // text: titleLarge (22 sp) and labelMedium (12 sp), both monospace
            String big = talking ? "TRANSMITTING" : "TAP & HOLD", small = talking ? "SECURE STREAM" : "PUSH TO TALK";
            g.setColor(Color.WHITE); g.setFont(MONO.deriveFont((float) (22 * Math.max(0.7, k)))); FontMetrics fm = g.getFontMetrics();
            g.drawString(big, cx - fm.stringWidth(big) / 2f, cy + fm.getAscent() / 2f - 6);
            g.setColor(talking ? new Color(255, 255, 255, 230) : CYAN); g.setFont(MONO.deriveFont((float) (12 * Math.max(0.7, k)))); fm = g.getFontMetrics();
            g.drawString(small, cx - fm.stringWidth(small) / 2f, cy + fm.getAscent() / 2f + 16);
            g.dispose();
        }
    }
}
