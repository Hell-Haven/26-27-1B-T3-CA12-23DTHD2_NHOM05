package vn.nhom05.auction.client;

import vn.nhom05.auction.common.*;
import vn.nhom05.auction.server.PriceMulticast;
import vn.nhom05.auction.client.ui.Theme;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.net.*;
import java.nio.file.Path;
import java.util.*;

/** Bảng giá chỉ nhận UDP đã xác minh; không có kết nối đặt giá hay đăng nhập. */
public final class PriceBoardApp extends JFrame {
    private final JLabel health=new JLabel("Đang chờ gói Multicast có chữ ký hợp lệ…");
    private final JPanel grid=new JPanel(new GridLayout(0,2,16,16));
    private final Map<String,Tile> auctions=new LinkedHashMap<>();
    private long lastPacket=System.nanoTime();
    private final MulticastSocket socket;
    private boolean fullscreen;
    private boolean receivedAny;
    private long latestTime = Long.MIN_VALUE;

    private PriceBoardApp(Config config,Tls tls) throws Exception {
        super("Nhóm 05 • Bảng giá trực tiếp • F11 toàn màn hình");
        socket=PriceMulticast.join(config);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE); setSize(1200,800); setLocationRelativeTo(null);
        health.setBorder(BorderFactory.createEmptyBorder(14,18,14,18)); health.setFont(Theme.font(Font.BOLD,18));
        grid.setBorder(BorderFactory.createEmptyBorder(16,16,16,16)); grid.setBackground(Theme.BACKGROUND);
        add(health,BorderLayout.NORTH); add(new JScrollPane(grid),BorderLayout.CENTER);
        javax.swing.Timer timer=new javax.swing.Timer(200,e -> {
            boolean stale=System.nanoTime()-lastPacket>5_000_000_000L;
            health.setText(stale?"MẤT TÍN HIỆU: quá 5 giây không nhận gói hợp lệ • giá có thể đã cũ":receivedAny?"UDP Multicast • Chữ ký hợp lệ • F11 toàn màn hình":"Đang chờ gói Multicast có chữ ký hợp lệ…");
            health.setForeground(stale?Theme.DANGER:Theme.PRIMARY); auctions.values().forEach(Tile::tick);
        }); timer.start();
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("F11"),"fullscreen");
        getRootPane().getActionMap().put("fullscreen",new AbstractAction(){ public void actionPerformed(ActionEvent e){
            fullscreen=!fullscreen; dispose(); setUndecorated(fullscreen); setExtendedState(fullscreen?MAXIMIZED_BOTH:NORMAL); setVisible(true);
        }});
        addWindowListener(new WindowAdapter(){ public void windowClosing(WindowEvent e){ timer.stop(); socket.close(); }});
        Thread receiver=new Thread(() -> {
            byte[] bytes=new byte[65507];
            while(!socket.isClosed()) {
                try {
                    DatagramPacket packet=new DatagramPacket(bytes,bytes.length); socket.receive(packet);
                    Message m=PriceMulticast.open(bytes,packet.getLength(),tls.certificate.getPublicKey());
                    if(m==null || !m.type.equals("PRICE")) continue;
                    // Kiểm tra số trước khi chuyển sang EDT để gói sai không phá vòng nhận.
                    m.num("version"); m.num("price"); m.num("remainMs"); m.num("startsInMs"); m.num("time");
                    SwingUtilities.invokeLater(() -> accept(m));
                } catch(Exception e){ if(socket.isClosed()) return; }
            }
        },"bang-gia-udp"); receiver.setDaemon(true); receiver.start();
    }

    private void accept(Message m) {
        long time=m.num("time");
        Tile tile=auctions.get(m.get("id"));
        // Cho phép UDP đảo thứ tự giữa các phiên trong 5 giây, nhưng không nhận lại cùng gói của một phiên.
        if(receivedAny && time < latestTime-5000) return;
        if(tile!=null && (time<=tile.time || m.num("version")<tile.message.num("version"))) return;
        if(time>latestTime) { latestTime=time; lastPacket=System.nanoTime(); receivedAny=true; }
        if(tile==null){ tile=new Tile(); auctions.put(m.get("id"),tile); grid.add(tile); grid.revalidate(); }
        tile.message=m; tile.time=time; tile.received=System.nanoTime(); tile.name.setText(m.get("name"));
        tile.price.setText(Theme.money(m.num("price"))); tile.bidder.setText("Dẫn đầu: "+(m.get("leader").isEmpty()?"Chưa có":m.get("leader"))+" • "+m.get("bids")+" lượt"); tile.tick();
    }

    private static final class Tile extends JPanel {
        final JLabel name=new JLabel(),price=new JLabel(),bidder=new JLabel(),clock=new JLabel();
        Message message; long received, time;
        Tile(){
            setLayout(new GridLayout(4,1,0,12)); setBorder(Theme.card()); setBackground(Theme.SURFACE);
            name.setFont(Theme.font(Font.BOLD,24)); price.setFont(Theme.font(Font.BOLD,42)); price.setForeground(Theme.PRIMARY);
            bidder.setFont(Theme.font(Font.PLAIN,17)); clock.setFont(Theme.font(Font.BOLD,24));
            for(JLabel label:new JLabel[]{name,price,bidder,clock}) label.setBorder(BorderFactory.createEmptyBorder(0,0,0,4));
            add(name); add(price); add(bidder); add(clock);
        }
        void tick(){
            if(message==null)return;
            long elapsed=(System.nanoTime()-received)/1_000_000;
            String state=message.get("state"); long remain=Math.max(0,message.num("remainMs")-elapsed);
            clock.setForeground(remain<60000?Theme.WARNING:Theme.TEXT);
            clock.setText(switch(state){
                case "ENDED" -> "ĐÃ KẾT THÚC"; case "CANCELLED" -> "ĐÃ HỦY";
                case "WAITING" -> "Bắt đầu sau "+Theme.duration(Math.max(0,message.num("startsInMs")-elapsed));
                default -> remain==0?"Đang chốt kết quả…":"Còn "+Theme.duration(remain);
            });
        }
    }

    public static void main(String[] args){
        Theme.install(); SwingUtilities.invokeLater(() -> { try {
            Config config=Config.load(Path.of(args.length>0?args[0]:"config/client.properties"));
            new PriceBoardApp(config,Tls.forClient(config.dir.resolve("server.crt"))).setVisible(true);
        } catch(Exception e){ JOptionPane.showMessageDialog(null,"Không mở được bảng giá: "+e.getMessage()); }});
    }
}
