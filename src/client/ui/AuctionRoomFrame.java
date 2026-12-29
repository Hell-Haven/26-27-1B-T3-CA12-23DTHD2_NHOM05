package client.ui;

import client.util.Theme;
import java.awt.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.table.DefaultTableModel;

public class AuctionRoomFrame extends JFrame {
    // Nav header (giống HomeFrame)
    public JButton btnTrangChu, btnDoCongNghe, btnDongHo, btnNgheThuat, btnTaiSan, btnMonitor, btnLogout;

    // Room controls
    public JButton btnLeaveRoom, btnPlus50k, btnPlus100k, btnPlus500k, btnPlaceBid;
    public JLabel lblRoomTitle, lblRoomStatus;
    public JLabel lblProductName, lblStartPrice, lblBidStep;
    public JTextArea txtProductDesc, txtNotifications;
    public JLabel lblCountdown, lblCurrentPrice, lblHighestBidder;
    public JTextField txtBidAmount;
    public JTable tblBidHistory;
    public DefaultTableModel historyModel;

    private String currentUser = "—";
    private String currentServer = "Chưa chọn server";
    private String currentConn = "Chưa kết nối";

    private final HubSession session;
    private final String auctionId, returnCategory;
    public final JLabel lblConnection=new JLabel(), lblMinimum=new JLabel(" "), lblError=new JLabel(" ");
    public final JButton btnCancel=new JButton("Hủy phiên");
    private boolean adjusting,dirty,sending;
    private java.util.List<java.util.Map<String,String>> shownHistory;
    public AuctionRoomFrame() { this(HubSession.defaults(),"","Tất cả phiên"); }
    public AuctionRoomFrame(HubSession session,String auctionId,String returnCategory) {
        this.session=session; this.auctionId=auctionId; this.returnCategory=returnCategory;
        setTitle("AuctionHub - Phòng đấu giá trực tiếp");
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setSize(1280, 760);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());
        getContentPane().setBackground(Theme.BG_LIGHT);

        // Gom Header Nav (trên) + Thanh thông tin phòng (dưới) vào vùng NORTH
        JPanel northContainer = new JPanel(new BorderLayout());
        northContainer.add(createTopNav(), BorderLayout.NORTH);
        northContainer.add(createRoomSubHeader(), BorderLayout.SOUTH);

        add(northContainer, BorderLayout.NORTH);
        add(createBody(), BorderLayout.CENTER);

        wireNavigation();
        session.bind(this,m -> refreshRoom()); session.watch(auctionId);
        addWindowListener(new java.awt.event.WindowAdapter() { public void windowClosed(java.awt.event.WindowEvent e) { session.leave(auctionId); } });
    }

    // Thanh Nav giống hệt HomeFrame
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

    // Thanh thông tin phòng đấu giá nằm ngay dưới Header Nav
    private JPanel createRoomSubHeader() {
        JPanel h = new JPanel(new BorderLayout());
        h.setBackground(Theme.BG_LIGHT);
        h.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                new EmptyBorder(10, 24, 10, 24)
        ));

        btnLeaveRoom = new JButton("← Rời phòng");
        btnLeaveRoom.setBackground(Color.WHITE);
        btnLeaveRoom.setForeground(Theme.TEXT_DARK);
        btnLeaveRoom.setOpaque(true);
        btnLeaveRoom.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(6, 12, 6, 12)
        ));
        btnLeaveRoom.setFocusPainted(false);
        btnLeaveRoom.setCursor(new Cursor(Cursor.HAND_CURSOR));

        JPanel center = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
        center.setBackground(Theme.BG_LIGHT);
        lblRoomTitle = new JLabel("PHÒNG ĐẤU GIÁ: —");
        lblRoomTitle.setFont(new Font("Segoe UI", Font.BOLD, 15));
        lblRoomStatus = new JLabel("  Chờ dữ liệu  ");
        lblRoomStatus.setOpaque(true);
        lblRoomStatus.setBackground(new Color(225, 245, 232));
        lblRoomStatus.setForeground(Theme.SUCCESS_TEXT);
        lblRoomStatus.setFont(Theme.FONT_SMALL);
        center.add(lblRoomTitle);
        center.add(lblRoomStatus);

        h.add(btnLeaveRoom, BorderLayout.WEST);
        h.add(center, BorderLayout.CENTER);
        h.add(lblConnection, BorderLayout.EAST);
        return h;
    }

    private JPanel createBody() {
        JPanel body = new JPanel(new GridLayout(1, 3, 16, 0));
        body.setBackground(Theme.BG_LIGHT);
        body.setBorder(new EmptyBorder(16, 20, 16, 20));

        body.add(createProductPanel());
        body.add(createBiddingPanel());
        body.add(createHistoryAndNotificationsPanel());
        return body;
    }

    private JPanel createProductPanel() {
        JPanel p = new JPanel(new BorderLayout(0, 12));
        p.setBackground(Color.WHITE);
        p.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(16, 16, 16, 16)
        ));

        JLabel title = new JLabel("Thông tin sản phẩm");
        title.setFont(Theme.FONT_SUBTITLE);
        p.add(title, BorderLayout.NORTH);

        JPanel mid = new JPanel();
        mid.setLayout(new BoxLayout(mid, BoxLayout.Y_AXIS));
        mid.setBackground(Color.WHITE);

        lblProductName = new JLabel("Tên sản phẩm: —");
        lblProductName.setFont(new Font("Segoe UI", Font.BOLD, 16));
        lblProductName.setForeground(Theme.TEXT_DARK);
        lblProductName.setAlignmentX(Component.LEFT_ALIGNMENT);
        lblProductName.setMaximumSize(new Dimension(Integer.MAX_VALUE,42));

        txtProductDesc = new JTextArea("Mô tả chi tiết sẽ được cập nhật từ Server.");
        txtProductDesc.setFont(Theme.FONT_NORMAL);
        txtProductDesc.setForeground(Theme.TEXT_MUTED);
        txtProductDesc.setLineWrap(true);
        txtProductDesc.setWrapStyleWord(true);
        txtProductDesc.setEditable(false);
        txtProductDesc.setAlignmentX(Component.LEFT_ALIGNMENT);



        mid.add(lblProductName);
        mid.add(Box.createVerticalStrut(8));
        JScrollPane descriptionScroll=new JScrollPane(txtProductDesc); descriptionScroll.setBorder(BorderFactory.createEmptyBorder()); descriptionScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        mid.add(descriptionScroll);
        p.add(mid, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new GridLayout(2, 2, 4, 4));
        bottom.setBackground(Color.WHITE);
        bottom.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER));
        bottom.add(new JLabel("Giá khởi điểm:"));
        lblStartPrice = new JLabel("—", SwingConstants.RIGHT);
        bottom.add(lblStartPrice);
        bottom.add(new JLabel("Bước giá tối thiểu:"));
        lblBidStep = new JLabel("—", SwingConstants.RIGHT);
        bottom.add(lblBidStep);
        p.add(bottom, BorderLayout.SOUTH);

        return p;
    }

    private JPanel createBiddingPanel() {
        JPanel p = new JPanel(new BorderLayout(0, 16));
        p.setBackground(Color.WHITE);
        p.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(16, 16, 16, 16)
        ));

        // Timer box
        JPanel timerBox = new JPanel(new BorderLayout(0, 4));
        timerBox.setBackground(Theme.DANGER_BG);
        timerBox.setBorder(new EmptyBorder(14, 14, 14, 14));
        JLabel tLbl = new JLabel("THỜI GIAN CÒN LẠI", SwingConstants.CENTER);
        tLbl.setFont(new Font("Segoe UI", Font.BOLD, 12));
        tLbl.setForeground(Theme.DANGER_TEXT);
        lblCountdown = new JLabel("--:--", SwingConstants.CENTER);
        lblCountdown.setFont(Theme.FONT_TIMER);
        lblCountdown.setForeground(Theme.DANGER_TEXT);
        timerBox.add(tLbl, BorderLayout.NORTH);
        timerBox.add(lblCountdown, BorderLayout.CENTER);

        // Price box
        JPanel priceBox = new JPanel();
        priceBox.setLayout(new BoxLayout(priceBox, BoxLayout.Y_AXIS));
        priceBox.setBackground(Theme.PRIMARY_LIGHT);
        priceBox.setBorder(new EmptyBorder(24, 16, 24, 16));
        JLabel pLbl = new JLabel("GIÁ CAO NHẤT HIỆN TẠI");
        pLbl.setFont(Theme.FONT_SMALL);
        pLbl.setForeground(Theme.TEXT_MUTED);
        pLbl.setAlignmentX(Component.CENTER_ALIGNMENT);

        lblCurrentPrice = new JLabel("— VNĐ");
        lblCurrentPrice.setFont(Theme.FONT_PRICE);
        lblCurrentPrice.setForeground(Theme.PRIMARY);
        lblCurrentPrice.setAlignmentX(Component.CENTER_ALIGNMENT);

        lblHighestBidder = new JLabel("Người giữ giá: —");
        lblHighestBidder.setFont(Theme.FONT_SUBTITLE);
        lblHighestBidder.setForeground(Theme.TEXT_DARK);
        lblHighestBidder.setAlignmentX(Component.CENTER_ALIGNMENT);

        priceBox.add(pLbl);
        priceBox.add(Box.createVerticalStrut(8));
        priceBox.add(lblCurrentPrice);
        priceBox.add(Box.createVerticalStrut(10));
        priceBox.add(lblHighestBidder);

        // Controls
        JPanel controls = new JPanel();
        controls.setLayout(new BoxLayout(controls, BoxLayout.Y_AXIS));
        controls.setBackground(Color.WHITE);

        JPanel quick = new JPanel(new GridLayout(1, 3, 8, 0));
        quick.setBackground(Color.WHITE);
        btnPlus50k = new JButton("+50.000");
        btnPlus100k = new JButton("+100.000");
        btnPlus500k = new JButton("+500.000");
        quick.add(btnPlus50k);
        quick.add(btnPlus100k);
        quick.add(btnPlus500k);

        JLabel amtLbl = new JLabel("Số tiền đặt giá (VNĐ)");
        amtLbl.setFont(Theme.FONT_SMALL);
        amtLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        txtBidAmount = new JTextField();
        txtBidAmount.setFont(new Font("Segoe UI", Font.BOLD, 16));
        txtBidAmount.setHorizontalAlignment(JTextField.CENTER);
        txtBidAmount.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));

        btnPlaceBid = new JButton("ĐẶT GIÁ (BID)");
        btnPlaceBid.setFont(new Font("Segoe UI", Font.BOLD, 15));
        btnPlaceBid.setBackground(Theme.PRIMARY);
        btnPlaceBid.setForeground(Color.WHITE);
        btnPlaceBid.setOpaque(true);
        btnPlaceBid.setContentAreaFilled(true);
        btnPlaceBid.setBorderPainted(false);
        btnPlaceBid.setFocusPainted(false);
        btnPlaceBid.setCursor(new Cursor(Cursor.HAND_CURSOR));
        btnPlaceBid.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
        btnPlaceBid.setAlignmentX(Component.CENTER_ALIGNMENT);

        controls.add(quick);
        controls.add(Box.createVerticalStrut(12));
        controls.add(lblMinimum);
        controls.add(amtLbl);
        controls.add(Box.createVerticalStrut(4));
        controls.add(txtBidAmount);
        controls.add(Box.createVerticalStrut(12));
        controls.add(btnPlaceBid);
        lblError.setForeground(Theme.DANGER_TEXT); controls.add(lblError); controls.add(btnCancel);

        p.add(timerBox, BorderLayout.NORTH);
        p.add(priceBox, BorderLayout.CENTER);
        p.add(controls, BorderLayout.SOUTH);
        return p;
    }

    private JPanel createHistoryAndNotificationsPanel() {
        JPanel p = new JPanel(new GridLayout(2, 1, 0, 12));
        p.setBackground(Theme.BG_LIGHT);

        // History
        JPanel histPanel = new JPanel(new BorderLayout(0, 8));
        histPanel.setBackground(Color.WHITE);
        histPanel.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(12, 12, 12, 12)
        ));
        JLabel hTitle = new JLabel("Lịch sử trả giá (Real-time)");
        hTitle.setFont(Theme.FONT_SUBTITLE);
        String[] cols = {"Thời gian", "Người trả", "Số tiền"};
        historyModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        tblBidHistory = new JTable(historyModel);
        histPanel.add(hTitle, BorderLayout.NORTH);
        histPanel.add(new JScrollPane(tblBidHistory), BorderLayout.CENTER);

        // Server không có chat; vùng này chỉ hiển thị sự kiện thật của phiên.
        JPanel chatPanel = new JPanel(new BorderLayout(0, 8));
        chatPanel.setBackground(Color.WHITE);
        chatPanel.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(12, 12, 12, 12)
        ));
        JLabel cTitle = new JLabel("Thông báo phiên");
        cTitle.setFont(Theme.FONT_SUBTITLE);
        txtNotifications = new JTextArea();
        txtNotifications.setEditable(false);
        txtNotifications.setLineWrap(true);
        txtNotifications.setWrapStyleWord(true);
        txtNotifications.setFont(Theme.FONT_SMALL);

        chatPanel.add(cTitle, BorderLayout.NORTH);
        chatPanel.add(new JScrollPane(txtNotifications), BorderLayout.CENTER);


        p.add(histPanel);
        p.add(chatPanel);
        return p;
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
        btnLeaveRoom.addActionListener(e -> session.catalog(this,returnCategory));
        btnPlus50k.addActionListener(e -> plus(50_000));
        btnPlus100k.addActionListener(e -> plus(100_000));
        btnPlus500k.addActionListener(e -> plus(500_000));
        btnPlaceBid.addActionListener(e -> placeBid()); txtBidAmount.addActionListener(e -> placeBid());
        btnCancel.addActionListener(e -> cancelAuction());
        txtBidAmount.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { if(!adjusting) dirty=true; }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { if(!adjusting) dirty=true; }
            public void changedUpdate(javax.swing.event.DocumentEvent e) {}
        });
    }

    private void refreshRoom() {
        var a=session.auctions.get(auctionId); lblConnection.setText(session.status());
        if(a==null) { btnPlaceBid.setEnabled(false); return; }
        setRoomHeader(auctionId,session.state(auctionId));
        lblProductName.setText(a.get("name")); lblProductName.setToolTipText(a.get("name")); txtProductDesc.setText(a.getOrDefault("desc",""));
        lblStartPrice.setText(HubSession.money(HubSession.num(a,"startPrice"))); lblBidStep.setText(HubSession.money(HubSession.num(a,"step")));
        lblCurrentPrice.setText(HubSession.money(HubSession.num(a,"price")));
        lblHighestBidder.setText(("ENDED".equals(a.get("state"))?"Người thắng: ":"Người giữ giá: ")+ (a.getOrDefault("leader","").isBlank()?"Chưa có":a.get("leader")));
        lblCountdown.setText(java.util.Set.of("ENDED","CANCELLED").contains(a.get("state"))?session.state(auctionId):session.remaining(auctionId)==0?"Đang chốt…":HubSession.duration(session.remaining(auctionId)));
        lblMinimum.setText("Tối thiểu: "+HubSession.money(HubSession.num(a,"minBid")));
        if(!dirty) { adjusting=true; txtBidAmount.setText(HubSession.money(HubSession.num(a,"minBid")).replace(" đ","")); adjusting=false; }
        btnPlaceBid.setEnabled(!sending && session.canBid(auctionId)); btnPlaceBid.setText(sending?"Đang gửi…":"ĐẶT GIÁ (BID)");
        btnCancel.setVisible(session.user().equals(a.get("seller"))); btnCancel.setEnabled(!sending && session.canCancel(auctionId));
        var rows=session.histories.get(auctionId);
        if(rows!=null && rows!=shownHistory) {
            shownHistory=rows; historyModel.setRowCount(0);
            for(var b:rows) historyModel.addRow(new Object[]{java.time.Instant.ofEpochMilli(HubSession.num(b,"ts")).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")),b.get("user"),HubSession.money(HubSession.num(b,"amount"))});
        }
        String notes=session.notes(auctionId); if(!txtNotifications.getText().equals(notes)) txtNotifications.setText(notes);
    }
    private void plus(long delta) {
        var a=session.auctions.get(auctionId); if(a==null) return;
        txtBidAmount.setText(HubSession.money(HubSession.num(a,"price")+delta).replace(" đ",""));
    }
    private void placeBid() {
        if(!btnPlaceBid.isEnabled()) return; long value;
        try { value=HubSession.amount(txtBidAmount.getText()); if(value<1) throw new NumberFormatException(); }
        catch(NumberFormatException e) { lblError.setText("Số tiền phải là số nguyên dương."); return; }
        sending=true; lblError.setText(" "); refreshRoom(); String submitted=txtBidAmount.getText();
        session.run(() -> session.client.command(vn.nhom05.auction.common.Message.of("BID","auction",auctionId,"amount",value)), reply -> {
            sending=false; session.bidAccepted(auctionId); if(txtBidAmount.getText().equals(submitted)) dirty=false;
            session.note(auctionId,"Server đã xác nhận lượt đặt "+HubSession.money(value)); refreshRoom();
        }, e -> { sending=false; lblError.setText(HubSession.error(e)); lblError.setToolTipText(lblError.getText()); refreshRoom(); });
    }
    private void cancelAuction() {
        if(!session.canCancel(auctionId)) return;
        if(JOptionPane.showConfirmDialog(this,"Hủy phiên chưa có người đặt giá?","Hủy phiên",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION) return;
        sending=true; refreshRoom(); session.run(() -> session.client.command(vn.nhom05.auction.common.Message.of("CANCEL","auction",auctionId)), reply -> { sending=false; session.note(auctionId,"Đã hủy phiên."); refreshRoom(); }, e -> { sending=false; lblError.setText(HubSession.error(e)); refreshRoom(); });
    }

    // Các hàm hook cho Backend gọi qua SwingUtilities.invokeLater(...)
    public void setUserStatus(String username, String server, String status) {
        this.currentUser = username;
        this.currentServer = server;
        this.currentConn = status;
    }

    public void setRoomHeader(String roomId, String status) {
        lblRoomTitle.setText("PHÒNG ĐẤU GIÁ: " + roomId);
        lblRoomStatus.setText("  " + status + "  ");
    }

    public void updateTimer(String timeText) {
        lblCountdown.setText(timeText);
    }

    public void updateHighestBid(String priceText, String bidderName) {
        lblCurrentPrice.setText(priceText);
        lblHighestBidder.setText("Người giữ giá: " + bidderName);
    }

    public void addBidHistoryRow(String time, String bidder, String amount) {
        historyModel.insertRow(0, new Object[]{time, bidder, amount});
    }


}
