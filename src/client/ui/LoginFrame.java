package client.ui;

import client.util.Theme;
import java.awt.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;

public class LoginFrame extends JFrame {
    private final HubSession session;
    public final JLabel lblError = new JLabel(" ");
    public JTextField txtUsername;
    public JPasswordField txtPassword;
    public JTextField txtServerIP;
    public JTextField txtPort;
    public JButton btnRegister;
    public JButton btnLogin;

    public LoginFrame() { this(HubSession.defaults()); }
    public LoginFrame(HubSession session) {
        this.session=session;
        setTitle("Đăng nhập - Phòng Đấu Giá Phân Tán");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(480, 590);
        setLocationRelativeTo(null);
        setResizable(false);
        getContentPane().setBackground(Theme.BG_LIGHT);
        setLayout(new GridBagLayout());

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(Theme.CARD_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(30, 30, 25, 30)
        ));
        card.setPreferredSize(new Dimension(420, 510));

        // Header
        JLabel lblIcon = new JLabel("⚖", SwingConstants.CENTER);
        lblIcon.setFont(new Font("Segoe UI Emoji", Font.BOLD, 28));
        lblIcon.setOpaque(true);
        lblIcon.setBackground(Theme.PRIMARY);
        lblIcon.setForeground(Color.WHITE);
        lblIcon.setPreferredSize(new Dimension(52, 52));
        lblIcon.setMaximumSize(new Dimension(52, 52));
        lblIcon.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel lblTitle = new JLabel("PHÒNG ĐẤU GIÁ PHÂN TÁN");
        lblTitle.setFont(new Font("Segoe UI", Font.BOLD, 18));
        lblTitle.setForeground(Theme.TEXT_DARK);
        lblTitle.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel lblSub = new JLabel("Đăng nhập tài khoản và cấu hình kết nối TCP Socket");
        lblSub.setFont(Theme.FONT_SMALL);
        lblSub.setForeground(Theme.TEXT_MUTED);
        lblSub.setAlignmentX(Component.CENTER_ALIGNMENT);

        card.add(lblIcon);
        card.add(Box.createVerticalStrut(12));
        card.add(lblTitle);
        card.add(Box.createVerticalStrut(4));
        card.add(lblSub);
        card.add(Box.createVerticalStrut(24));

        // Form fields
        txtUsername = new JTextField();
        txtPassword = new JPasswordField();
        var node=session.config.nodes.values().iterator().next();
        txtServerIP = new JTextField(node.host());
        txtPort = new JTextField(Integer.toString(node.clientPort()));

        card.add(createFieldPanel("Tên đăng nhập (Username)", txtUsername));
        card.add(Box.createVerticalStrut(12));
        card.add(createFieldPanel("Mật khẩu (Password)", txtPassword));
        card.add(Box.createVerticalStrut(12));

        JPanel netPanel = new JPanel(new GridLayout(1, 2, 10, 0));
        netPanel.setBackground(Theme.CARD_BG);
        netPanel.add(createFieldPanel("IP Server", txtServerIP));
        netPanel.add(createFieldPanel("Port", txtPort));
        card.add(netPanel);
        card.add(Box.createVerticalStrut(22));

        // Buttons (Đăng nhập bên trái, Đăng ký bên phải)
        JPanel btnPanel = new JPanel(new GridLayout(1, 2, 12, 0));
        btnPanel.setBackground(Theme.CARD_BG);
        btnPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));

        btnLogin = new JButton("Đăng nhập");
        btnLogin.setFont(Theme.FONT_SUBTITLE);
        btnLogin.setBackground(Theme.PRIMARY);
        btnLogin.setForeground(Color.WHITE);
        btnLogin.setOpaque(true);
        btnLogin.setContentAreaFilled(true);
        btnLogin.setBorderPainted(false);
        btnLogin.setFocusPainted(false);
        btnLogin.setCursor(new Cursor(Cursor.HAND_CURSOR));

        btnRegister = new JButton("Đăng ký");
        btnRegister.setFont(Theme.FONT_SUBTITLE);
        btnRegister.setBackground(Color.WHITE);
        btnRegister.setForeground(Theme.TEXT_DARK);
        btnRegister.setOpaque(true);
        btnRegister.setBorder(new LineBorder(Theme.BORDER, 1, true));
        btnRegister.setFocusPainted(false);
        btnRegister.setCursor(new Cursor(Cursor.HAND_CURSOR));

        // Thêm Đăng nhập trước -> nằm bên trái
        btnPanel.add(btnLogin);
        btnPanel.add(btnRegister);
        card.add(btnPanel);
        lblError.setFont(Theme.FONT_SMALL); lblError.setForeground(Theme.DANGER_TEXT); lblError.setAlignmentX(Component.CENTER_ALIGNMENT); card.add(lblError);
        card.add(Box.createVerticalStrut(18));

        // Footer
        JLabel lblFooter = new JLabel("Cảm ơn các bạn đã đến với phòng đấu giá của chúng tôi");
        lblFooter.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        lblFooter.setForeground(Theme.TEXT_MUTED);
        lblFooter.setAlignmentX(Component.CENTER_ALIGNMENT);
        card.add(lblFooter);

        add(card);

        // Nhấn Enter để đăng nhập nhanh
        getRootPane().setDefaultButton(btnLogin);

        // Ràng buộc dữ liệu trước khi cho vào HomeFrame
        btnLogin.addActionListener(e -> handleLogin());

        btnRegister.addActionListener(e -> authenticate(true));
        session.bind(this, m -> {});
        addWindowListener(new java.awt.event.WindowAdapter() { public void windowOpened(java.awt.event.WindowEvent e) { txtUsername.requestFocusInWindow(); } });
    }

    private void handleLogin() {
        authenticate(false);
    }
    private void authenticate(boolean register) {
        String user = txtUsername.getText().trim();
        char[] chars=txtPassword.getPassword(); String pass=new String(chars); java.util.Arrays.fill(chars,'\0');
        String ip = txtServerIP.getText().trim();
        String portStr = txtPort.getText().trim();

        if (user.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập Tên đăng nhập (Username)!", "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
            txtUsername.requestFocus();
            return;
        }
        if (pass.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập Mật khẩu (Password)!", "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
            txtPassword.requestFocus();
            return;
        }
        if (ip.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập IP Server!", "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
            txtServerIP.requestFocus();
            return;
        }
        if (portStr.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập Port!", "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
            txtPort.requestFocus();
            return;
        }

        int port;
        try {
            port = Integer.parseInt(portStr);
            if (port < 1 || port > 65535) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Port phải là số nguyên từ 1 đến 65535!", "Sai định dạng", JOptionPane.ERROR_MESSAGE);
            txtPort.requestFocus();
            return;
        }

        session.connect(ip,port); btnLogin.setEnabled(false); btnRegister.setEnabled(false); lblError.setText("Đang gửi…");
        session.run(() -> { if(register) session.client.register(user,pass); else session.client.login(user,pass); return true; }, ok -> {
            btnLogin.setEnabled(true); btnRegister.setEnabled(true); txtPassword.setText("");
            if(register) lblError.setText("Đăng ký thành công. Bạn có thể đăng nhập.");
            else { session.load(); session.home(this); }
        }, e -> { btnLogin.setEnabled(true); btnRegister.setEnabled(true); lblError.setText(HubSession.error(e)); lblError.setToolTipText(lblError.getText()); });
    }

    private JPanel createFieldPanel(String labelText, JTextField field) {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setBackground(Theme.CARD_BG);
        JLabel lbl = new JLabel(labelText);
        lbl.setFont(Theme.FONT_SMALL);
        lbl.setForeground(Theme.TEXT_DARK);
        field.setFont(Theme.FONT_NORMAL);
        field.setPreferredSize(new Dimension(100, 34));
        field.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(4, 8, 4, 8)
        ));
        p.add(lbl, BorderLayout.NORTH);
        p.add(field, BorderLayout.CENTER);
        return p;
    }

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {}
        SwingUtilities.invokeLater(() -> new LoginFrame().setVisible(true));
    }
}
