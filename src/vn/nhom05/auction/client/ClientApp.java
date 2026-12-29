package vn.nhom05.auction.client;

import vn.nhom05.auction.common.*;
import client.ui.*;
import java.nio.file.Path;
import javax.swing.*;

public final class ClientApp {
    public static void main(String[] args) {
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch(Exception ignored) {}
        try {
            Config config = Config.load(Path.of(args.length > 0 ? args[0] : "config/client.properties"));
            Tls tls = Tls.forClient(Path.of(args.length > 1 ? args[1] : "config/server.crt"));
            int preferred = args.length > 2 ? Integer.parseInt(args[2]) : 0;
            SwingUtilities.invokeLater(() -> {
                HubSession session=new HubSession(config,tls); LoginFrame login=new LoginFrame(session);
                Config.Node node=config.nodes.get(preferred);
                if(node!=null) { login.txtServerIP.setText(node.host()); login.txtPort.setText(Integer.toString(node.clientPort())); }
                login.setVisible(true);
            });
        } catch (Exception e) {
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(null,
                "Không mở được cấu hình hoặc chứng chỉ. Hãy kiểm tra đường dẫn.", "Đấu giá trực tuyến", JOptionPane.ERROR_MESSAGE));
        }
    }
}
