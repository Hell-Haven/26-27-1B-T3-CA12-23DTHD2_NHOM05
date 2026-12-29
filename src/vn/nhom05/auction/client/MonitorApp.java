package vn.nhom05.auction.client;

import vn.nhom05.auction.common.*;
import vn.nhom05.auction.client.ui.Theme;
import javax.swing.*;
import javax.swing.text.*;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

/** Mỗi server có luồng hỏi riêng để một máy mất mạng không chặn hai máy còn lại. */
public final class MonitorApp extends JFrame {
    private final JTextPane events = new JTextPane();
    private final JLabel health = new JLabel("Đang kết nối tới cụm…");
    private final Map<Integer, Card> cards = new TreeMap<>();
    private final List<AuctionClient> clients = new ArrayList<>();
    private final ScheduledExecutorService polls = Executors.newScheduledThreadPool(3);
    private int primary;
    private long primaryTerm;
    private final javax.swing.Timer samples;

    private MonitorApp(Config config, Tls tls, String user, String password) {
        super("Nhóm 05 • Giám sát cụm đấu giá");
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setSize(1160, 840); setMinimumSize(new Dimension(1080, 820)); setLocationRelativeTo(null);
        JPanel servers = new JPanel(new GridLayout(1, 3, 12, 12));
        servers.setBorder(BorderFactory.createEmptyBorder(16,16,16,16));
        for (Config.Node node : config.nodes.values()) {
            Card card = new Card(node.id()); cards.put(node.id(), card); servers.add(card);
            Config single = Config.of(config.dir, List.of(node), Map.of());
            AuctionClient client = new AuctionClient(single, tls, node.id(), null);
            clients.add(client); client.start();
            polls.scheduleWithFixedDelay(() -> {
                try {
                    if (client.user() == null || client.user().isEmpty()) client.login(user, password);
                    Message status = client.request(new Message("STATUS"));
                    SwingUtilities.invokeLater(() -> update(node.id(), status));
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> {
                        if (card.online) event("Mất kết nối Server " + node.id(), Theme.DANGER);
                        if (card.online || card.lostAt.isEmpty()) card.lostAt = LocalTime.now().withNano(0).toString();
                        card.online = false; card.badge("TẮT", Theme.DANGER);
                        for (JLabel value : card.values) value.setText("—");
                        boolean auth = e instanceof AuctionClient.ServerException se && Set.of("BAD_LOGIN", "FORBIDDEN", "LOCKED").contains(se.code);
                        card.notice.setText(auth ? "Kiểm tra tài khoản và mật khẩu ADMIN" : "Mất kết nối từ " + card.lostAt);
                        card.sync.setText("Không đồng bộ"); card.chart.setVisible(true);
                        card.latency = -1;
                        updateHealth();
                    });
                }
            }, 0, 1, TimeUnit.SECONDS);
        }
        events.setEditable(false); events.setFont(Theme.font(Font.PLAIN, 14));
        health.setFont(Theme.font(Font.BOLD, 25));
        health.setBorder(BorderFactory.createEmptyBorder(18, 18, 0, 18));
        add(health, BorderLayout.NORTH); add(servers, BorderLayout.CENTER);
        JScrollPane eventPane = new JScrollPane(events); eventPane.setPreferredSize(new Dimension(100, 150));
        eventPane.setBorder(BorderFactory.createTitledBorder("Nhật ký sự kiện • mới nhất ở trên"));
        add(eventPane, BorderLayout.SOUTH);
        samples = new javax.swing.Timer(1000, e -> cards.values().forEach(c -> c.chart.add(c.latency)));
        samples.start();
        addWindowListener(new WindowAdapter() { public void windowClosed(WindowEvent e) {
            samples.stop(); polls.shutdownNow(); clients.forEach(AuctionClient::close);
        }});
    }

    private void update(int id, Message m) {
        Card card = cards.get(id);
        if (!card.online) event("Server " + id + " đã kết nối", Theme.PRIMARY);
        card.online = true; card.lostAt = ""; card.notice.setText("Kết nối trực tiếp • cập nhật mỗi giây");
        String role = switch (m.get("role")) { case "PRIMARY" -> "CHỦ"; case "CANDIDATE" -> "ĐANG BẦU"; default -> "PHỤ"; };
        String previousRole = card.role;
        card.role = m.get("role");
        if (!card.role.equals("PRIMARY") && previousRole.equals("PRIMARY")) {
            card.sync.setText("Đang chờ số liệu từ Server chủ"); card.latency = -1; card.chart.values.clear();
        }
        card.badge(role, role.equals("CHỦ") ? Theme.PRIMARY : role.equals("ĐANG BẦU") ? Theme.WARNING : Theme.MUTED);
        String[] values = {m.get("term"), m.get("lastIndex"), m.get("commitIndex"), m.get("clients"), Theme.duration(m.num("uptimeMs"))};
        for (int i = 0; i < values.length; i++) card.values[i].setText(values[i]);
        int leader = Integer.parseInt(m.get("primary"));
        long term = m.num("term");
        if (leader > 0 && term >= primaryTerm && (leader != primary || term > primaryTerm)) {
            event("Server " + leader + " trở thành Server chủ (nhiệm kỳ " + term + ")", Theme.WARNING);
            primary = leader; primaryTerm = term;
        }
        card.chart.setVisible(!card.role.equals("PRIMARY"));
        if (!m.rows.isEmpty()) {
            for (Map<String,String> peer : m.rows) {
                Card target = cards.get(Integer.parseInt(peer.get("id")));
                if (target == null) continue;
                double latency = Double.parseDouble(peer.get("latencyMs"));
                boolean reachable = Boolean.parseBoolean(peer.get("online"));
                target.sync.setText(reachable && target.online ? "Đồng bộ: " + String.format(Locale.ROOT,"%.1f",latency) + " ms • thiếu " + peer.get("lag") + " dòng" : "Không đồng bộ");
                target.latency = reachable && target.online ? latency : -1;
            }
            long connected = m.rows.stream().filter(row -> Boolean.parseBoolean(row.get("online"))).count();
            card.sync.setText("Đang phát nhật ký cho " + connected + " server phụ"); card.latency = -1;
        }
        updateHealth();
    }

    private void updateHealth() {
        long count = cards.values().stream().filter(c -> c.online).count();
        boolean leader = cards.values().stream().anyMatch(c -> c.online && c.role.equals("PRIMARY"));
        if (!leader) cards.values().stream().filter(c -> c.online).forEach(c -> { c.sync.setText("Đang chờ Server chủ"); c.latency = -1; });
        health.setForeground(count < 2 ? Theme.DANGER : count < 3 || !leader ? Theme.WARNING : Theme.PRIMARY);
        health.setText(count == 0 ? "Không liên lạc được server nào (0/3)" : count == 1 ? "Chỉ còn 1/3 server, tạm ngừng nhận đặt giá" : !leader ? "Đang bầu Server chủ" : count == 2 ? "Còn 2/3 server, vẫn nhận đặt giá" : "Cụm hoạt động bình thường (3/3)");
    }

    private void event(String text, Color color) {
        SimpleAttributeSet style = new SimpleAttributeSet();
        StyleConstants.setForeground(style, color); StyleConstants.setBold(style, !color.equals(Theme.PRIMARY));
        try {
            StyledDocument doc = events.getStyledDocument();
            doc.insertString(0, LocalTime.now().withNano(0) + "  " + text + "\n", style);
            if (doc.getLength() > 20000) doc.remove(15000, doc.getLength() - 15000);
            events.setCaretPosition(0);
        } catch (BadLocationException e) { throw new IllegalStateException(e); }
    }

    private static final class Card extends JPanel {
        final JLabel title = new JLabel(), badge = new JLabel("ĐANG NỐI"), notice = new JLabel("Đang lấy trạng thái…"), sync = new JLabel("Chưa có số liệu đồng bộ");
        final JLabel[] values = new JLabel[5];
        final Chart chart = new Chart(); boolean online; double latency = -1; String role = "", lostAt = "";
        Card(int id) {
            setLayout(new BorderLayout()); setBorder(Theme.card()); setBackground(Theme.SURFACE);
            JPanel content = new JPanel(); content.setOpaque(false); content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
            JPanel heading = new JPanel(new BorderLayout(8,0)); heading.setOpaque(false);
            title.setText("Server " + id); title.setFont(Theme.font(Font.BOLD,21));
            badge.setFont(Theme.font(Font.BOLD,13)); badge.setBorder(BorderFactory.createEmptyBorder(5,8,5,8)); badge.setOpaque(true);
            badge("ĐANG NỐI", Theme.MUTED); heading.add(title,BorderLayout.WEST); heading.add(badge,BorderLayout.EAST);
            heading.setMaximumSize(new Dimension(Integer.MAX_VALUE,36)); content.add(heading); content.add(Box.createVerticalStrut(18));
            JPanel table = new JPanel(new GridLayout(5,2,10,12)); table.setOpaque(false);
            String[] labels = {"Nhiệm kỳ", "Nhật ký", "Đã xác nhận", "Client", "Thời gian chạy"};
            for(int i=0;i<labels.length;i++) {
                JLabel label = new JLabel(labels[i]); label.setForeground(Theme.MUTED); label.setFont(Theme.font(Font.PLAIN,16));
                values[i]=new JLabel("—",SwingConstants.RIGHT); values[i].setFont(Theme.font(Font.BOLD,17)); table.add(label); table.add(values[i]);
            }
            table.setMaximumSize(new Dimension(Integer.MAX_VALUE,170)); content.add(table); content.add(Box.createVerticalStrut(16));
            notice.setFont(Theme.font(Font.PLAIN,13)); notice.setForeground(Theme.MUTED);
            notice.setBorder(BorderFactory.createEmptyBorder(0,0,0,4));
            notice.setMaximumSize(new Dimension(Integer.MAX_VALUE,30)); content.add(notice); content.add(Box.createVerticalStrut(24));
            sync.setFont(Theme.font(Font.BOLD,14)); sync.setBorder(BorderFactory.createEmptyBorder(0,0,0,4));
            sync.setMaximumSize(new Dimension(Integer.MAX_VALUE,30)); content.add(sync); content.add(Box.createVerticalStrut(10));
            chart.setMaximumSize(new Dimension(Integer.MAX_VALUE,180)); content.add(chart);
            for(Component component:content.getComponents()) if(component instanceof JComponent jc) jc.setAlignmentX(Component.LEFT_ALIGNMENT);
            add(content,BorderLayout.NORTH);
        }
        void badge(String text, Color color) { badge.setText(text); badge.setBackground(color); badge.setForeground(Color.WHITE); }
    }

    private static final class Chart extends JPanel {
        final ArrayDeque<Double> values = new ArrayDeque<>();
        Chart() { setPreferredSize(new Dimension(270,180)); setBackground(Theme.BACKGROUND); }
        void add(double value) { values.add(value); while(values.size()>60) values.remove(); repaint(); }
        protected void paintComponent(Graphics g) {
            super.paintComponent(g); Graphics2D line=(Graphics2D)g.create();
            line.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            int left=32,top=22,w=getWidth()-44,h=getHeight()-52;
            line.setColor(Theme.LINE); line.drawRect(left,top,w,h);
            double max=10; for(double v:values) max=Math.max(max,v);
            line.setColor(Theme.MUTED); line.drawString("ms",5,15); line.drawString(""+(int)Math.ceil(max),3,top+5); line.drawString("0",17,top+h);
            line.drawString("60 giây trước",left,getHeight()-8); line.drawString("Hiện tại",getWidth()-65,getHeight()-8);
            int i=60-values.size(),px=-1,py=0; line.setColor(Theme.PRIMARY); line.setStroke(new BasicStroke(2));
            for(double v:values) { int x=left+i++*w/59,y=top+h-(int)(Math.max(0,v)*h/max); if(v>=0 && px>=0) line.drawLine(px,py,x,y); px=v<0?-1:x; py=y; }
            line.dispose();
        }
    }

    public static void main(String[] args) {
        Theme.install();
        SwingUtilities.invokeLater(() -> {
            try {
                Path file=Path.of(args.length>0?args[0]:"config/client.properties");
                Config config=Config.load(file); Tls tls=Tls.forClient(config.dir.resolve("server.crt"));
                JTextField user=new JTextField("admin"); JPasswordField password=new JPasswordField();
                if(JOptionPane.showConfirmDialog(null,new Object[]{"Tài khoản ADMIN",user,"Mật khẩu",password},"Đăng nhập giám sát",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION) return;
                char[] secret=password.getPassword(); String value=new String(secret); Arrays.fill(secret,'\0'); password.setText("");
                new MonitorApp(config,tls,user.getText().trim(),value).setVisible(true);
            } catch(Exception e) { JOptionPane.showMessageDialog(null,"Không mở được cấu hình hoặc chứng chỉ: "+e.getMessage()); }
        });
    }
}
