package client.ui;

import client.util.Theme;
import java.awt.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;

public class HomeFrame extends JFrame {
    public JButton btnTrangChu, btnDoCongNghe, btnDongHo, btnNgheThuat, btnTaiSan, btnMonitor, btnLogout;
    public JButton btnExploreTech;
    public JLabel lblUserInfo, lblWallet;

    private String currentUser = "—";
    private String currentServer = "localhost:8888";
    private String currentConn = "Chưa kết nối";

    public HomeFrame() {
        setTitle("AuctionHub - Trang chủ");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1100, 680);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());
        getContentPane().setBackground(Theme.BG_LIGHT);

        add(createTopNav(), BorderLayout.NORTH);
        add(createMainContent(), BorderLayout.CENTER);
        add(createBottomStatus(), BorderLayout.SOUTH);

        wireNavigation();
    }

    private JPanel createTopNav() {
        JPanel nav = new JPanel(new BorderLayout(16, 0));
        nav.setBackground(Color.WHITE);
        nav.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                new EmptyBorder(12, 24, 12, 24)
        ));

        // Logo (không dùng emoji lỗi font)
        JPanel logoPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        logoPanel.setBackground(Color.WHITE);

        JLabel logoIcon = new JLabel("A", SwingConstants.CENTER);
        logoIcon.setFont(new Font("Segoe UI", Font.BOLD, 16));
        logoIcon.setOpaque(true);
        logoIcon.setBackground(Theme.PRIMARY);
        logoIcon.setForeground(Color.WHITE);
        logoIcon.setPreferredSize(new Dimension(28, 28));

        JLabel logoText = new JLabel("AuctionHub");
        logoText.setFont(new Font("Segoe UI", Font.BOLD, 17));
        logoText.setForeground(Theme.PRIMARY);

        logoPanel.add(logoIcon);
        logoPanel.add(logoText);
        nav.add(logoPanel, BorderLayout.WEST);

        // Menu căn đều ở giữa
        JPanel menu = new JPanel(new GridLayout(1, 6, 8, 0));
        menu.setBackground(Color.WHITE);
        btnTrangChu = createNavBtn("Trang chủ", true);
        btnDoCongNghe = createNavBtn("Đồ công nghệ", false);
        btnDongHo = createNavBtn("Đồng hồ & Trang sức", false);
        btnNgheThuat = createNavBtn("Nghệ thuật & Sưu tầm", false);
        btnTaiSan = createNavBtn("Tài sản & Biển số", false);
        btnMonitor = createNavBtn("Giám sát Server", false);

        menu.add(btnTrangChu);
        menu.add(btnDoCongNghe);
        menu.add(btnDongHo);
        menu.add(btnNgheThuat);
        menu.add(btnTaiSan);
        menu.add(btnMonitor);
        nav.add(menu, BorderLayout.CENTER);

        // Nút đăng xuất bên phải
        btnLogout = new JButton("Đăng xuất");
        btnLogout.setFont(Theme.FONT_NORMAL);
        btnLogout.setBackground(Color.WHITE);
        btnLogout.setForeground(Theme.PRIMARY);
        btnLogout.setOpaque(true);
        btnLogout.setBorder(new LineBorder(Theme.PRIMARY, 1, true));
        btnLogout.setPreferredSize(new Dimension(96, 32));
        btnLogout.setFocusPainted(false);
        btnLogout.setCursor(new Cursor(Cursor.HAND_CURSOR));
        nav.add(btnLogout, BorderLayout.EAST);

        return nav;
    }

    private JButton createNavBtn(String text, boolean active) {
        JButton b = new JButton(text);
        b.setFont(new Font("Segoe UI", active ? Font.BOLD : Font.PLAIN, 13));
        b.setForeground(active ? Theme.PRIMARY : Theme.TEXT_DARK);
        b.setBorderPainted(false);
        b.setContentAreaFilled(false);
        b.setFocusPainted(false);
        b.setHorizontalAlignment(SwingConstants.CENTER);
        b.setMargin(new Insets(4, 4, 4, 4));
        b.setCursor(new Cursor(Cursor.HAND_CURSOR));
        return b;
    }

    private JPanel createMainContent() {
        JPanel wrapper = new JPanel();
        wrapper.setLayout(new BoxLayout(wrapper, BoxLayout.Y_AXIS));
        wrapper.setBackground(Theme.BG_LIGHT);
        wrapper.setBorder(new EmptyBorder(24, 28, 24, 28));

        // Banner
        JPanel banner = new JPanel(new GridLayout(1, 2, 24, 0));
        banner.setBackground(Color.WHITE);
        banner.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(28, 28, 28, 28)
        ));
        banner.setMaximumSize(new Dimension(Integer.MAX_VALUE, 270));

        JPanel left = new JPanel();
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        left.setBackground(Color.WHITE);

        JLabel badge = new JLabel("  Hệ thống Đấu giá Phân tán Trực tuyến  ");
        badge.setFont(new Font("Segoe UI", Font.BOLD, 11));
        badge.setOpaque(true);
        badge.setBackground(new Color(225, 245, 232));
        badge.setForeground(Theme.SUCCESS_TEXT);
        badge.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel heading = new JLabel("<html>Đấu giá minh bạch theo thời<br>gian thực qua TCP Socket</html>");
        heading.setFont(new Font("Segoe UI", Font.BOLD, 24));
        heading.setForeground(Theme.TEXT_DARK);
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel desc = new JLabel("<html>Chào mừng bạn đến với AuctionHub. Chọn một danh mục trên thanh điều hướng để xem các phiên đang mở, theo dõi thời gian thực từ Server và tham gia đặt giá.</html>");
        desc.setFont(Theme.FONT_NORMAL);
        desc.setForeground(Theme.TEXT_MUTED);
        desc.setAlignmentX(Component.LEFT_ALIGNMENT);

        // Nút Khám phá Đồ công nghệ (sửa lỗi tàng hình)
        btnExploreTech = new JButton("Khám phá Đồ công nghệ");
        btnExploreTech.setFont(Theme.FONT_SUBTITLE);
        btnExploreTech.setBackground(Theme.PRIMARY);
        btnExploreTech.setForeground(Color.WHITE);
        btnExploreTech.setOpaque(true);
        btnExploreTech.setContentAreaFilled(true);
        btnExploreTech.setBorderPainted(false);
        btnExploreTech.setFocusPainted(false);
        btnExploreTech.setCursor(new Cursor(Cursor.HAND_CURSOR));
        btnExploreTech.setPreferredSize(new Dimension(210, 38));
        btnExploreTech.setMaximumSize(new Dimension(210, 38));
        btnExploreTech.setAlignmentX(Component.LEFT_ALIGNMENT);

        left.add(badge);
        left.add(Box.createVerticalStrut(12));
        left.add(heading);
        left.add(Box.createVerticalStrut(10));
        left.add(desc);
        left.add(Box.createVerticalStrut(18));
        left.add(btnExploreTech);

        JPanel right = new JPanel();
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        right.setBackground(Theme.PRIMARY_LIGHT);
        right.setBorder(new EmptyBorder(18, 20, 18, 20));

        JLabel guideTitle = new JLabel("Quy trình tham gia nhanh");
        guideTitle.setFont(Theme.FONT_SUBTITLE);
        guideTitle.setForeground(Theme.TEXT_DARK);
        guideTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(guideTitle);
        right.add(Box.createVerticalStrut(10));

        JTextArea guideText = new JTextArea(
                "1. Chọn loại sản phẩm muốn đấu giá trên thanh điều hướng phía trên.\n\n"
                + "2. Kiểm tra mã sản phẩm, giá hiện tại, thời gian còn lại và bấm Vào phòng.\n\n"
                + "3. Theo dõi đồng hồ đếm ngược, lịch sử trả giá và đặt giá cao hơn để thắng phiên."
        );
        guideText.setFont(Theme.FONT_NORMAL);
        guideText.setForeground(Theme.TEXT_DARK);
        guideText.setBackground(Theme.PRIMARY_LIGHT);
        guideText.setLineWrap(true);
        guideText.setWrapStyleWord(true);
        guideText.setEditable(false);
        guideText.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(guideText);

        banner.add(left);
        banner.add(right);

        wrapper.add(banner);
        wrapper.add(Box.createVerticalStrut(22));

        // 3 Feature Cards
        JPanel cards = new JPanel(new GridLayout(1, 3, 18, 0));
        cards.setBackground(Theme.BG_LIGHT);
        cards.setMaximumSize(new Dimension(Integer.MAX_VALUE, 160));
        cards.add(createFeatureCard("Cập nhật đa luồng Real-time",
                "Mọi lượt trả giá và đồng hồ đếm ngược được đồng bộ tức thì từ Server tới toàn bộ người tham gia trong phòng."));
        cards.add(createFeatureCard("Chống xung đột đặt giá",
                "Cơ chế khóa đồng thời đảm bảo tính công bằng tuyệt đối khi nhiều người dùng bấm đặt giá tại cùng một thời điểm."));
        cards.add(createFeatureCard("Lịch sử minh bạch",
                "Toàn bộ lịch sử trả giá, người giữ giá cao nhất và kết quả phiên đấu giá được ghi nhận rõ ràng theo từng giây."));
        wrapper.add(cards);

        return wrapper;
    }

    private JPanel createFeatureCard(String title, String body) {
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setBackground(Color.WHITE);
        p.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(18, 18, 18, 18)
        ));
        JLabel t = new JLabel(title);
        t.setFont(Theme.FONT_SUBTITLE);
        t.setForeground(Theme.TEXT_DARK);

        JTextArea b = new JTextArea(body);
        b.setFont(Theme.FONT_SMALL);
        b.setForeground(Theme.TEXT_MUTED);
        b.setBackground(Color.WHITE);
        b.setLineWrap(true);
        b.setWrapStyleWord(true);
        b.setEditable(false);

        p.add(t, BorderLayout.NORTH);
        p.add(b, BorderLayout.CENTER);
        return p;
    }

    private JPanel createBottomStatus() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBackground(Color.WHITE);
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER),
                new EmptyBorder(8, 24, 8, 24)
        ));
        lblUserInfo = new JLabel("Người dùng: —    |    Server: localhost:8888 (Chưa kết nối)");
        lblUserInfo.setFont(Theme.FONT_SMALL);
        lblUserInfo.setForeground(Theme.TEXT_DARK);

        lblWallet = new JLabel("Số dư ví: —");
        lblWallet.setFont(new Font("Segoe UI", Font.BOLD, 12));
        lblWallet.setForeground(Theme.SUCCESS_TEXT);

        bar.add(lblUserInfo, BorderLayout.WEST);
        bar.add(lblWallet, BorderLayout.EAST);
        return bar;
    }

    private void wireNavigation() {
        btnDoCongNghe.addActionListener(e -> openCatalog("Đồ công nghệ"));
        btnExploreTech.addActionListener(e -> openCatalog("Đồ công nghệ"));
        btnDongHo.addActionListener(e -> openCatalog("Đồng hồ & Trang sức"));
        btnNgheThuat.addActionListener(e -> openCatalog("Nghệ thuật & Sưu tầm"));
        btnTaiSan.addActionListener(e -> openCatalog("Tài sản & Biển số"));
        btnMonitor.addActionListener(e -> new ServerMonitorFrame().setVisible(true));
        btnLogout.addActionListener(e -> {
            new LoginFrame().setVisible(true);
            dispose();
        });
    }

    private void openCatalog(String category) {
        CatalogFrame cat = new CatalogFrame(category);
        cat.setUserStatus(currentUser, currentServer, currentConn);
        cat.setVisible(true);
        dispose();
    }

    // Hook cho Backend
    public void setUserStatus(String username, String server, String status) {
        this.currentUser = username;
        this.currentServer = server;
        this.currentConn = status;
        lblUserInfo.setText("Người dùng: " + username + "    |    Server: " + server + " (" + status + ")");
    }

    public void setWalletBalance(String balanceText) {
        lblWallet.setText("Số dư ví: " + balanceText);
    }
}