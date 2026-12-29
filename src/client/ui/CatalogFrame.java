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
    public JLabel lblCategoryTitle, lblUserInfo;
    public JButton btnRefresh, btnJoinRoom;
    public JTable tblAuctions;
    public DefaultTableModel tableModel;

    private String currentCategory;
    private String currentUser = "—";
    private String currentServer = "Chưa chọn server";
    private String currentConn = "Chưa kết nối";

    private final HubSession session;
    public final JButton btnCreate=new JButton("Đăng phiên");
    public CatalogFrame(String categoryName) { this(HubSession.defaults(),categoryName); }
    public CatalogFrame(HubSession session,String categoryName) {
        this.session=session;
        this.currentCategory = categoryName;
        setTitle("AuctionHub - Danh mục: " + categoryName);
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setSize(1280, 740);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());
        getContentPane().setBackground(Theme.BG_LIGHT);

        add(createTopNav(), BorderLayout.NORTH);
        add(createCenter(categoryName), BorderLayout.CENTER);
        add(createBottomStatus(), BorderLayout.SOUTH);

        wireNavigation();

        session.bind(this,m -> refreshAuctions());
    }

    private void refreshAuctions() {
        String selected=tblAuctions.getSelectedRow()<0?"":String.valueOf(tblAuctions.getValueAt(tblAuctions.getSelectedRow(),0));
        java.util.List<java.util.Map<String,String>> rows=session.auctions.values().stream()
            .filter(a -> currentCategory.equals("Tất cả phiên") || currentCategory.equals(a.getOrDefault("category","Khác"))).toList();
        boolean same=rows.size()==tableModel.getRowCount();
        for(int i=0;same && i<rows.size();i++) same=rows.get(i).get("id").equals(tableModel.getValueAt(i,0));
        if(!same) tableModel.setRowCount(0);
        for(int i=0;i<rows.size();i++) {
            var a=rows.get(i); String id=a.get("id");
            Object[] values={id,a.get("name"),a.containsKey("startPrice")?HubSession.money(HubSession.num(a,"startPrice")):"—",HubSession.money(HubSession.num(a,"price")),HubSession.duration(session.remaining(id)),session.state(id)};
            if(!same) tableModel.addRow(values); else for(int col=0;col<values.length;col++) if(!values[col].equals(tableModel.getValueAt(i,col))) tableModel.setValueAt(values[col],i,col);
            if(id.equals(selected)) tblAuctions.setRowSelectionInterval(i,i);
        }
        lblUserInfo.setText(session.footer()); btnCreate.setEnabled(session.online());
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

        JPanel menu = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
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

        actions.add(btnCreate);
        actions.add(btnRefresh);
        actions.add(btnJoinRoom);

        header.add(titleBox, BorderLayout.CENTER);
        header.add(actions, BorderLayout.EAST);

        // Bảng không chứa dữ liệu giả (0 dòng)
        String[] cols = {"Mã sản phẩm", "Tên sản phẩm", "Giá khởi điểm (VNĐ)", "Giá hiện tại (VNĐ)", "Thời gian còn lại", "Trạng thái"};
        tableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        tblAuctions = new JTable(tableModel) {
            public String getToolTipText(java.awt.event.MouseEvent e) {
                int row=rowAtPoint(e.getPoint()), col=columnAtPoint(e.getPoint());
                return row<0 || col<0 ? null : String.valueOf(getValueAt(row,col));
            }
        };
        int[] widths={90,340,180,180,150,160};
        for(int i=0;i<widths.length;i++) tblAuctions.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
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
        lblUserInfo = new JLabel("Người dùng: —    |    Server: Chưa chọn server (Chưa kết nối)");
        lblUserInfo.setFont(Theme.FONT_SMALL);
        lblUserInfo.setForeground(Theme.TEXT_DARK);

        bar.add(lblUserInfo, BorderLayout.WEST);

        return bar;
    }

    private void wireNavigation() {
        btnTrangChu.addActionListener(e -> session.home(this));
        btnDoCongNghe.addActionListener(e -> session.catalog(this,"Đồ công nghệ"));
        btnDongHo.addActionListener(e -> session.catalog(this,"Đồng hồ & Trang sức"));
        btnNgheThuat.addActionListener(e -> session.catalog(this,"Nghệ thuật & Sưu tầm"));
        btnTaiSan.addActionListener(e -> session.catalog(this,"Tài sản & Biển số"));
        btnMonitor.setVisible(session.client!=null && "ADMIN".equals(session.client.role()));
        btnMonitor.addActionListener(e -> session.openMonitor());
        btnLogout.addActionListener(e -> session.logout(this));
        btnRefresh.addActionListener(e -> session.load());
        btnCreate.addActionListener(e -> new CreateAuctionDialog(this,session).setVisible(true));
        btnJoinRoom.setEnabled(false);
        tblAuctions.getSelectionModel().addListSelectionListener(e -> btnJoinRoom.setEnabled(tblAuctions.getSelectedRow()>=0));
        btnJoinRoom.addActionListener(e -> {
            int row=tblAuctions.getSelectedRow(); if(row<0) return;
            session.room(this,String.valueOf(tblAuctions.getValueAt(row,0)),currentCategory);
        });
    }

    // Các hàm hook cho Backend gọi
    public void setUserStatus(String username, String server, String status) {
        this.currentUser = username;
        this.currentServer = server;
        this.currentConn = status;
        lblUserInfo.setText("Người dùng: " + username + "    |    Server: " + server + " (" + status + ")");
    }



    public void clearAuctions() {
        tableModel.setRowCount(0);
    }

    public void addAuctionRow(String id, String name, String startPrice, String currentPrice, String remaining, String status) {
        tableModel.addRow(new Object[]{id, name, startPrice, currentPrice, remaining, status});
    }
}
