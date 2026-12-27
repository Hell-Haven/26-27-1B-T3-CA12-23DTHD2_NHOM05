package client.ui;

import client.util.Theme;
import java.awt.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.table.DefaultTableModel;

public class ServerMonitorFrame extends JFrame {
    public JTable tblServers;
    public DefaultTableModel serverModel;
    public JTextArea txtSystemLog;
    public JButton btnRefresh, btnClearLog;

    public ServerMonitorFrame() {
        setTitle("Giám sát Hệ thống Auction Server Phân tán");
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setSize(820, 500);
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
