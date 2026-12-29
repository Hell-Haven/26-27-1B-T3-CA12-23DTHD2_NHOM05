package client.ui;

import client.util.Theme;
import java.awt.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.table.DefaultTableModel;

public class ServerMonitorFrame extends JFrame {
    private final java.util.concurrent.ScheduledExecutorService polls=java.util.concurrent.Executors.newScheduledThreadPool(3,Thread.ofVirtual().factory());
    private final java.util.Map<Integer,vn.nhom05.auction.common.Message> snapshots=new java.util.TreeMap<>();
    private final java.util.Map<Integer,String> heartbeats=new java.util.HashMap<>();
    private int primary; private long term;
    public JTable tblServers;
    public DefaultTableModel serverModel;
    public JTextArea txtSystemLog;
    public JButton btnRefresh, btnClearLog;

    public ServerMonitorFrame() {
        setTitle("Giám sát Hệ thống Auction Server Phân tán");
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setSize(1000, 560);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout(0, 12));
        getContentPane().setBackground(Theme.BG_LIGHT);

        JPanel top = new JPanel(new BorderLayout());
        top.setBackground(Color.WHITE);
        top.setBorder(new EmptyBorder(12, 18, 12, 18));
        JLabel title = new JLabel("Giám sát Trạng thái Server & Độ trễ Đồng bộ");
        title.setFont(Theme.FONT_TITLE);
        btnRefresh = new JButton("↻ Làm mới");
        top.add(title, BorderLayout.WEST);
        top.add(btnRefresh, BorderLayout.EAST);

        String[] cols = {"Server ID", "IP : Port", "Vai trò", "Trạng thái", "Độ trễ đồng bộ (ms)", "Heartbeat cuối"};
        serverModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        tblServers = new JTable(serverModel);
        tblServers.setRowHeight(28);
        tblServers.getTableHeader().setToolTipText("Heartbeat cuối là lần nhận phản hồi STATUS gần nhất của từng máy.");

        JPanel center = new JPanel(new GridLayout(2, 1, 0, 12));
        center.setBackground(Theme.BG_LIGHT);
        center.setBorder(new EmptyBorder(0, 18, 18, 18));

        JScrollPane tableScroll = new JScrollPane(tblServers);
        tableScroll.setBorder(new LineBorder(Theme.BORDER, 1));

        JPanel logPanel = new JPanel(new BorderLayout(0, 6));
        logPanel.setBackground(Color.WHITE);
        logPanel.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.BORDER, 1, true),
                new EmptyBorder(10, 10, 10, 10)
        ));
        JPanel logHeader = new JPanel(new BorderLayout());
        logHeader.setBackground(Color.WHITE);
        logHeader.add(new JLabel("Nhật ký đồng bộ & Chuyển đổi dự phòng (Failover)"), BorderLayout.WEST);
        btnClearLog = new JButton("Xóa log");
        logHeader.add(btnClearLog, BorderLayout.EAST);
        txtSystemLog = new JTextArea();
        txtSystemLog.setEditable(false);
        txtSystemLog.setFont(new Font("Consolas", Font.PLAIN, 12));

        logPanel.add(logHeader, BorderLayout.NORTH);
        logPanel.add(new JScrollPane(txtSystemLog), BorderLayout.CENTER);

        center.add(tableScroll);
        center.add(logPanel);

        add(top, BorderLayout.NORTH);
        add(center, BorderLayout.CENTER);

        btnClearLog.addActionListener(e -> txtSystemLog.setText(""));
    }
    public ServerMonitorFrame(HubSession session) {
        this();
        for(var node:session.config.nodes.values()) polls.scheduleWithFixedDelay(() -> sample(session,node),0,2,java.util.concurrent.TimeUnit.SECONDS);
        btnRefresh.addActionListener(e -> session.config.nodes.values().forEach(n -> polls.execute(() -> sample(session,n))));
        addWindowListener(new java.awt.event.WindowAdapter() { public void windowClosed(java.awt.event.WindowEvent e) { polls.shutdownNow(); } });
    }
    private void sample(HubSession session,vn.nhom05.auction.common.Config.Node node) {
        try { var m=session.client.statusAt(node); SwingUtilities.invokeLater(() -> {
            if(!isDisplayable()) return;
            if(!snapshots.containsKey(node.id())) appendLog("Đã kết nối Server "+node.id());
            snapshots.put(node.id(),m); heartbeats.put(node.id(),java.time.LocalTime.now().withNano(0).toString());
            int leader=(int)m.num("primary"); long nextTerm=m.num("term");
            if(leader>0 && nextTerm>=term && (leader!=primary || nextTerm>term)) { primary=leader; term=nextTerm; appendLog("Server "+leader+" trở thành chủ, nhiệm kỳ "+term); }
            render(session);
        }); } catch(Exception ex) { SwingUtilities.invokeLater(() -> { if(!isDisplayable()) return; if(snapshots.remove(node.id())!=null) appendLog("Mất kết nối Server "+node.id()); render(session); }); }
    }
    private void render(HubSession session) {
        serverModel.setRowCount(0);
        var leader=snapshots.values().stream().filter(m -> m.get("role").equals("PRIMARY")).findFirst().orElse(null);
        for(var node:session.config.nodes.values()) {
            var m=snapshots.get(node.id()); String latency="—";
            if(leader!=null && m!=null) for(var peer:leader.rows) if(peer.get("id").equals(Integer.toString(node.id())) && Boolean.parseBoolean(peer.get("online"))) latency=peer.get("latencyMs")+" ms · thiếu "+peer.get("lag")+" dòng";
            addServerRow(Integer.toString(node.id()),node.host()+":"+node.clientPort(),m==null?"—":m.get("role").equals("PRIMARY")?"CHỦ":m.get("role").equals("CANDIDATE")?"ĐANG BẦU":"PHỤ",m==null?"Mất kết nối":"Đang hoạt động",latency,heartbeats.getOrDefault(node.id(),"—"));
        }
    }

    // Các hàm hook cho Backend gọi
    public void clearServers() {
        serverModel.setRowCount(0);
    }

    public void addServerRow(String id, String hostPort, String role, String status, String latencyMs, String lastHeartbeat) {
        serverModel.addRow(new Object[]{id, hostPort, role, status, latencyMs, lastHeartbeat});
    }

    public void appendLog(String line) {
        txtSystemLog.append(line + "\n");
    }
}
