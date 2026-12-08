package myst.desktop;

import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.util.List;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import myst.session.MystSession;

final class Dialogs {
    private Dialogs() {}

    static void invite(Frame owner, String channel, String uri) {
        JDialog d = new JDialog(owner, "Invite to " + channel, true);
        JPanel p = new JPanel(new BorderLayout(0, 8)); p.setBorder(new EmptyBorder(14, 14, 14, 14)); p.setBackground(MainWindow.PANEL);
        p.add(MainWindow.label("<html>Anyone with this link can read and talk on the channel.<br>Share it only in person.</html>", 12, MainWindow.FG, false), BorderLayout.NORTH);
        JPanel mid = new JPanel(new BorderLayout(0, 8)); mid.setOpaque(false);
        try {
            JLabel qr = new JLabel(new ImageIcon(QrEncoder.toImage(QrEncoder.encode(uri), 5))); qr.setHorizontalAlignment(SwingConstants.CENTER);
            mid.add(qr, BorderLayout.NORTH);
            mid.add(MainWindow.label("<html><div style='text-align:center'>Scan with the phone's camera app: it opens Myst and asks to join.<br>(Myst on the phone must be updated for this.)</div></html>", 11, MainWindow.DIM, false), BorderLayout.CENTER);
        } catch (IllegalArgumentException e) { /* too long for a QR code: the link below still works */ }
        JTextArea t = new JTextArea(uri, 3, 40); t.setLineWrap(true); t.setEditable(false); t.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        mid.add(new JScrollPane(t), BorderLayout.SOUTH);
        p.add(mid, BorderLayout.CENTER);
        JPanel b = new JPanel(new FlowLayout(FlowLayout.RIGHT)); b.setOpaque(false);
        JButton copy = MainWindow.button("Copy"), done = MainWindow.button("Done");
        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(uri), null));
        done.addActionListener(e -> d.dispose());
        b.add(copy); b.add(done); p.add(b, BorderLayout.SOUTH);
        escapeCloses(d); d.setContentPane(p); d.pack(); d.setLocationRelativeTo(owner); d.setVisible(true);
    }

    static void join(Frame owner, MystSession s) {
        JDialog d = new JDialog(owner, "Join a channel", true);
        JPanel p = new JPanel(new BorderLayout(0, 8)); p.setBorder(new EmptyBorder(14, 14, 14, 14)); p.setBackground(MainWindow.PANEL);
        p.add(MainWindow.label("Join a channel: paste an invite link (myst://join/...)", 12, MainWindow.FG, false), BorderLayout.NORTH);
        JTextField f = new JTextField(44);
        JLabel err = MainWindow.label(" ", 11, Color.RED, false);
        JPanel mid = new JPanel(new BorderLayout()); mid.setOpaque(false); mid.add(f, BorderLayout.CENTER); mid.add(err, BorderLayout.SOUTH);
        p.add(mid, BorderLayout.CENTER);
        JPanel b = new JPanel(new FlowLayout(FlowLayout.RIGHT)); b.setOpaque(false);
        JButton paste = MainWindow.button("Paste"), join = MainWindow.button("Join"), cancel = MainWindow.button("Cancel");
        paste.addActionListener(e -> { try { f.setText((String) Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor)); } catch (Exception ex) { err.setText("Clipboard is empty."); } });
        join.addActionListener(e -> { if (s.joinInvite(f.getText())) d.dispose(); else err.setText("Not a valid invite."); });
        cancel.addActionListener(e -> d.dispose());
        b.add(paste); b.add(cancel); b.add(join); p.add(b, BorderLayout.SOUTH);
        escapeCloses(d); d.setContentPane(p); d.getRootPane().setDefaultButton(join); d.pack(); d.setLocationRelativeTo(owner); d.setVisible(true);
    }

    static void people(Frame owner, MystSession s, java.util.function.Predicate<String> addDevice) {
        JDialog d = new JDialog(owner, "People", true);
        JPanel root = new JPanel(); root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS)); root.setBorder(new EmptyBorder(14, 14, 14, 14)); root.setBackground(MainWindow.PANEL);
        Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            root.removeAll();
            root.add(MainWindow.label(s.channelName(), 16, MainWindow.FG, true));
            root.add(MainWindow.label(s.isOwner() ? "You own this channel. Only you can remove people." : "You joined this channel. Only its owner can remove people.", 11, MainWindow.DIM, false));
            root.add(Box.createVerticalStrut(10));
            List<MystSession.Person> req = s.joinRequests();
            if (s.isOwner() && !req.isEmpty()) {
                root.add(MainWindow.label("Wants to join", 13, MainWindow.WARN, false));
                for (MystSession.Person p : req) root.add(row(p.label, MainWindow.GREEN, "ALLOW", () -> { s.approve(p.fingerprint); rebuild[0].run(); }, "DECLINE", () -> { s.decline(p.fingerprint); rebuild[0].run(); }));
                root.add(MainWindow.label("Check that the ID matches what the person shows you before allowing.", 11, MainWindow.DIM, false));
                root.add(Box.createVerticalStrut(10));
            }
            if (s.isOwner()) {
                root.add(MainWindow.label("In this channel (" + s.members().size() + ")", 13, MainWindow.FG, false));
                if (s.members().isEmpty()) root.add(MainWindow.label("Nobody yet. Use INVITE.", 12, MainWindow.DIM, false));
                for (MystSession.Person p : s.members()) root.add(row(p.label, MainWindow.GREEN, "REMOVE", () -> {
                    if (JOptionPane.showConfirmDialog(d, "The channel key will change and be sent to everyone else.\nThey will no longer be able to read anything new.\nThey keep whatever they already received.",
                        "Remove " + p.label + "?", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) { s.removeMember(p.fingerprint); rebuild[0].run(); }
                }, null, null));
            } else {
                JButton leave = MainWindow.button("LEAVE AND FORGET THIS CHANNEL"); leave.setForeground(new Color(0xFF6B6B));
                leave.addActionListener(e -> { s.leaveChannel(); rebuild[0].run(); });
                root.add(leave);
            }
            JButton create = MainWindow.button("CREATE NEW CHANNEL"); create.setAlignmentX(Component.LEFT_ALIGNMENT);
            create.addActionListener(e -> { createChannel(d, s); rebuild[0].run(); });
            root.add(Box.createVerticalStrut(8)); root.add(create);
            root.add(Box.createVerticalStrut(12));
            JCheckBox rc = new JCheckBox("Tell senders when I read or hear their messages (“received” is always sent)", s.sendReadReceipts());
            rc.setOpaque(false); rc.setForeground(MainWindow.FG); rc.addActionListener(e -> s.setSendReadReceipts(rc.isSelected()));
            JCheckBox rl = new JCheckBox("Relay only: just pass other people's encrypted traffic along to extend range. You can't chat or talk meanwhile.", s.relayMode());
            rl.setOpaque(false); rl.setForeground(MainWindow.FG); rl.addActionListener(e -> { s.setRelayMode(rl.isSelected()); if (rl.isSelected()) d.dispose(); });
            root.add(rc); root.add(rl);
            root.add(Box.createVerticalStrut(12));
            root.add(MainWindow.label("Not seeing a device? Type its Wi-Fi IP address (phone: Settings > Wi-Fi > your network).", 11, MainWindow.DIM, false));
            JPanel ipRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0)); ipRow.setOpaque(false); ipRow.setAlignmentX(Component.LEFT_ALIGNMENT);
            JTextField ip = new JTextField(14); JButton go = MainWindow.button("CONNECT"); JLabel ipMsg = MainWindow.label(" ", 11, MainWindow.DIM, false);
            go.addActionListener(e -> ipMsg.setText(addDevice.test(ip.getText()) ? "Sent. It should appear in 'nearby' within a few seconds." : "Enter a local address like 192.168.1.23."));
            ipRow.add(ip); ipRow.add(go); ipRow.add(ipMsg); root.add(ipRow);
            root.add(Box.createVerticalStrut(12));
            JButton close = MainWindow.button("Done"); close.setAlignmentX(Component.LEFT_ALIGNMENT); close.addActionListener(e -> d.dispose());
            root.add(close);
            root.revalidate(); root.repaint(); d.pack();
        };
        d.setContentPane(root); // before the first rebuild: pack() sizes the dialog to its content pane, and an empty one packs to 1x1
        rebuild[0].run();
        escapeCloses(d); d.setLocationRelativeTo(owner); d.setVisible(true);
    }

    static void createChannel(Component owner, MystSession s) {
        Object nm = JOptionPane.showInputDialog(owner, "Creating a new channel makes you the owner. You can invite others in person.\nThis leaves your current channel and clears its messages.", "Create new channel", JOptionPane.PLAIN_MESSAGE, null, null, "");
        if (nm != null && !s.createChannel(nm.toString())) JOptionPane.showMessageDialog(owner, "Enter a name between 1 and 64 characters.", "Myst", JOptionPane.WARNING_MESSAGE);
    }

    /** Esc closes any dialog. */
    private static void escapeCloses(JDialog d) {
        d.getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), "close");
        d.getRootPane().getActionMap().put("close", new AbstractAction() { public void actionPerformed(java.awt.event.ActionEvent e) { d.dispose(); } });
    }

    private static JPanel row(String text, Color c, String b1, Runnable a1, String b2, Runnable a2) {
        JPanel r = new JPanel(new BorderLayout()); r.setOpaque(false);
        JLabel l = MainWindow.label(text, 13, c, false); l.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13)); r.add(l, BorderLayout.CENTER);
        JPanel bs = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0)); bs.setOpaque(false);
        JButton x = MainWindow.button(b1); x.addActionListener(e -> a1.run()); bs.add(x);
        if (b2 != null) { JButton y = MainWindow.button(b2); y.addActionListener(e -> a2.run()); bs.add(y); }
        r.add(bs, BorderLayout.EAST); r.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        return r;
    }
}
