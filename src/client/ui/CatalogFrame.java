package client.ui;

import client.util.Theme;
import java.awt.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.table.DefaultTableModel;

public class CatalogFrame extends JFrame {
    // Nav header (đồng bộ với HomeFrame)
    public JButton btnTrangChu, btnDoCongNghe, btnDongHo, btnNgheThuat, btnTaiSan, btnMonitor, btnLogout;

    // Nội dung Catalog
    public JLabel lblCategoryTitle, lblUserInfo, lblWallet;
    public JButton btnRefresh, btnJoinRoom;
    public JTable tblAuctions;
    public DefaultTableModel tableModel;

    private String currentCategory;
    private String currentUser = "—";
    private String currentServer = "localhost:8888";
    private String currentConn = "Chưa kết nối";

    public CatalogFrame(String categoryName) {
        this.currentCategory = categoryName;
        setTitle("AuctionHub - Danh mục: " + categoryName);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1100, 680);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());
        getContentPane().setBackground(Theme.BG_LIGHT);

        add(createTopNav(), BorderLayout.NORTH);
        add(createCenter(categoryName), BorderLayout.CENTER);
        add(createBottomStatus(), BorderLayout.SOUTH);

        wireNavigation();

        // Thêm 1 sản phẩm mẫu để test giao diện (sau này Backend sẽ xóa đoạn này và gọi từ Server)
        if ("Tài sản & Biển số".equals(categoryName)) {
            addAuctionRow(
                "TS001",
                "Biển số xe 51K - 888.88",
                "500.000.000",
                "650.000.000",
                "02:30",
                "Đang diễn ra"
            );
        }
    }

    // Thanh Nav giống hệt HomeFrame & AuctionRoomFrame
    private JPanel createTopNav() {
        JPanel nav = new JPanel(new BorderLayout(16, 0));
        nav.setBackground(Color.WHITE);
        nav.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                new EmptyBorder(12, 24, 12, 24)
        ));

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

        JPanel menu = new JPanel(new GridLayout(1, 6, 8, 0));
        menu.setBackground(Color.WHITE);
        btnTrangChu = createNavBtn("Trang chủ", false);
        btnDoCongNghe = createNavBtn("Đồ công nghệ", "Đồ công nghệ".equals(currentCategory));
        btnDongHo = createNavBtn("Đồng hồ & Trang sức", "Đồng hồ & Trang sức".equals(currentCategory));
        btnNgheThuat = createNavBtn("Nghệ thuật & Sưu tầm", "Nghệ thuật & Sưu tầm".equals(currentCategory));
        btnTaiSan = createNavBtn("Tài sản & Biển số", "Tài sản & Biển số".equals(currentCategory));
        btnMonitor = createNavBtn("Giám sát Server", false);

        menu.add(btnTrangChu);
        menu.add(btnDoCongNghe);
        menu.add(btnDongHo);
        menu.add(btnNgheThuat);
        menu.add(btnTaiSan);
        menu.add(btnMonitor);
        nav.add(menu, BorderLayout.CENTER);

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

    private JPanel createCenter(String categoryName) {
        JPanel panel = new JPanel(new BorderLayout(0, 14));
        panel.setBackground(Theme.BG_LIGHT);
        panel.setBorder(new EmptyBorder(20, 26, 20, 26));

        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(Theme.BG_LIGHT);
        JPanel titleBox = new JPanel(new GridLayout(2, 1, 0, 2));
        titleBox.setBackground(Theme.BG_LIGHT);

        lblCategoryTitle = new JLabel("Danh mục: " + categoryName);
        lblCategoryTitle.setFont(Theme.FONT_TITLE);
        lblCategoryTitle.setForeground(Theme.TEXT_DARK);

        JLabel sub = new JLabel("Chọn một phiên trong bảng và nhấn Vào phòng để tham gia đấu giá trực tiếp");
        sub.setFont(Theme.FONT_SMALL);
        sub.setForeground(Theme.TEXT_MUTED);
        titleBox.add(lblCategoryTitle);
        titleBox.add(sub);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        actions.setBackground(Theme.BG_LIGHT);

        btnRefresh = new JButton("Làm mới");
        btnRefresh.setFont(Theme.FONT_NORMAL);
        btnRefresh.setBackground(Color.WHITE);
        btnRefresh.setForeground(Theme.TEXT_DARK);
        btnRefresh.setOpaque(true);
        btnRefresh.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(6, 14, 6, 14)
        ));
        btnRefresh.setFocusPainted(false);
        btnRefresh.setCursor(new Cursor(Cursor.HAND_CURSOR));

        btnJoinRoom = new JButton("Vào phòng");
        btnJoinRoom.setFont(Theme.FONT_SUBTITLE);
        btnJoinRoom.setBackground(Theme.PRIMARY);
        btnJoinRoom.setForeground(Color.WHITE);
        btnJoinRoom.setOpaque(true);
        btnJoinRoom.setContentAreaFilled(true);
        btnJoinRoom.setBorderPainted(false);
        btnJoinRoom.setPreferredSize(new Dimension(115, 34));
        btnJoinRoom.setFocusPainted(false);
        btnJoinRoom.setCursor(new Cursor(Cursor.HAND_CURSOR));

        actions.add(btnRefresh);
        actions.add(btnJoinRoom);

        header.add(titleBox, BorderLayout.WEST);
        header.add(actions, BorderLayout.EAST);

        // Bảng không chứa dữ liệu giả (0 dòng)
        String[] cols = {"Mã sản phẩm", "Tên sản phẩm", "Giá khởi điểm (VNĐ)", "Giá hiện tại (VNĐ)", "Thời gian còn lại", "Trạng thái"};
        tableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        tblAuctions = new JTable(tableModel);
        tblAuctions.setRowHeight(34);
        tblAuctions.setFont(Theme.FONT_NORMAL);
        tblAuctions.getTableHeader().setFont(Theme.FONT_SUBTITLE);
        tblAuctions.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        JScrollPane scroll = new JScrollPane(tblAuctions);
        scroll.setBorder(new LineBorder(Theme.BORDER, 1));
        scroll.getViewport().setBackground(Color.WHITE);

        panel.add(header, BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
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
        btnTrangChu.addActionListener(e -> {
            HomeFrame home = new HomeFrame();
            home.setUserStatus(currentUser, currentServer, currentConn);
            home.setVisible(true);
            dispose();
        });
        btnDoCongNghe.addActionListener(e -> openCatalog("Đồ công nghệ"));
        btnDongHo.addActionListener(e -> openCatalog("Đồng hồ & Trang sức"));
        btnNgheThuat.addActionListener(e -> openCatalog("Nghệ thuật & Sưu tầm"));
        btnTaiSan.addActionListener(e -> openCatalog("Tài sản & Biển số"));
        btnMonitor.addActionListener(e -> new ServerMonitorFrame().setVisible(true));
        btnLogout.addActionListener(e -> {
            new LoginFrame().setVisible(true);
            dispose();
        });
        btnJoinRoom.addActionListener(e -> {
            AuctionRoomFrame room = new AuctionRoomFrame();
            room.setUserStatus(currentUser, currentServer, currentConn);
            int row = tblAuctions.getSelectedRow();
            if (row >= 0) {
                Object id = tblAuctions.getValueAt(row, 0);
                Object status = tblAuctions.getValueAt(row, 5);
                room.setRoomHeader(String.valueOf(id), String.valueOf(status));
            }
            room.setVisible(true);
            dispose();
        });
    }

    private void openCatalog(String category) {
        if (category.equals(currentCategory)) return;
        CatalogFrame cat = new CatalogFrame(category);
        cat.setUserStatus(currentUser, currentServer, currentConn);
        cat.setVisible(true);
        dispose();
    }

    // Các hàm hook cho Backend gọi
    public void setUserStatus(String username, String server, String status) {
        this.currentUser = username;
        this.currentServer = server;
        this.currentConn = status;
        lblUserInfo.setText("Người dùng: " + username + "    |    Server: " + server + " (" + status + ")");
    }

    public void setWalletBalance(String balanceText) {
        lblWallet.setText("Số dư ví: " + balanceText);
    }

    public void clearAuctions() {
        tableModel.setRowCount(0);
    }

    public void addAuctionRow(String id, String name, String startPrice, String currentPrice, String remaining, String status) {
        tableModel.addRow(new Object[]{id, name, startPrice, currentPrice, remaining, status});
    }
}