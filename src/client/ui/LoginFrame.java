package client.ui;

import client.util.Theme;
import java.awt.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;

public class LoginFrame extends JFrame {
    public JTextField txtUsername;
    public JPasswordField txtPassword;
    public JTextField txtServerIP;
    public JTextField txtPort;
    public JButton btnRegister;
    public JButton btnLogin;

    public LoginFrame() {
        setTitle("Đăng nhập - Phòng Đấu Giá Phân Tán");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(440, 520);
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
        card.setPreferredSize(new Dimension(380, 440));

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
        txtServerIP = new JTextField("localhost");
        txtPort = new JTextField("8888");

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

        btnRegister.addActionListener(e -> JOptionPane.showMessageDialog(
                this,
                "Chức năng đăng ký sẽ được kết nối với TCP Server ở phần Backend.",
                "Thông báo",
                JOptionPane.INFORMATION_MESSAGE
        ));
    }

    private void handleLogin() {
        String user = txtUsername.getText().trim();
        String pass = new String(txtPassword.getPassword()).trim();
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

        // TODO Backend: Gửi yêu cầu LOGIN qua TCP Socket tới ip:port trước khi mở HomeFrame
        // Đoạn này được thêm vào ngay trước khi mở HomeFrame:
        final String MOCK_USER = "admin";
        final String MOCK_PASS = "123456";

        if (!user.equals(MOCK_USER) || !pass.equals(MOCK_PASS)) {
            JOptionPane.showMessageDialog(this,
                    "Sai tên đăng nhập hoặc mật khẩu!\n(Tài khoản test: admin / 123456)",
                    "Đăng nhập thất bại",
                    JOptionPane.ERROR_MESSAGE);
            txtPassword.setText("");
            txtPassword.requestFocus();
            return;
        }
        // --- Hết đoạn thêm ---

        HomeFrame home = new HomeFrame();
        home.setUserStatus(user, ip + ":" + port, "Chế độ test UI");
        home.setVisible(true);
        dispose();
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