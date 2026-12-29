package client.ui;

import vn.nhom05.auction.client.AuctionClient;
import vn.nhom05.auction.common.*;
import java.awt.event.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javax.swing.*;

/** Một phiên giữ kết nối và dữ liệu; các cửa sổ chỉ đăng ký hiển thị trong thời gian còn mở. */
public final class HubSession implements AutoCloseable, AuctionClient.Listener {
    public static final String[] CATEGORIES = {"Đồ công nghệ", "Đồng hồ & Trang sức", "Nghệ thuật & Sưu tầm", "Tài sản & Biển số", "Khác"};
    public final Config config; public final Tls tls;
    public AuctionClient client;
    public final Map<String, Map<String,String>> auctions = new LinkedHashMap<>();
    public final Map<String, List<Map<String,String>>> histories = new HashMap<>();
    private final Map<String,Long> received = new HashMap<>();
    private final Map<JFrame,Consumer<Message>> views = new LinkedHashMap<>();
    private final Map<String, List<String>> notices = new HashMap<>();
    private final Set<String> participated = new HashSet<>();
    private final Set<String> detailsRequested = new HashSet<>();
    private final javax.swing.Timer clock = new javax.swing.Timer(250, e -> refresh(null));
    private String endpoint = "", primary = "0", activeRoom = "";
    private ServerMonitorFrame monitor;
    private boolean closed;
    public HubSession(Config config, Tls tls) { this.config=config; this.tls=tls; clock.start(); }
    public static HubSession defaults() {
        try { Config c=Config.load(Path.of("config/client.properties")); return new HubSession(c,Tls.forClient(c.dir.resolve("server.crt"))); }
        catch(Exception e) { throw new IllegalStateException("Không đọc được cấu hình hoặc chứng chỉ.",e); }
    }
    public void connect(String host, int port) {
        String requested=host+":"+port; if(client!=null && requested.equals(endpoint)) return;
        if(client!=null) client.close();
        List<Config.Node> nodes=new ArrayList<>(config.nodes.values()); int preferred=0;
        for(Config.Node n:nodes) if(n.host().equalsIgnoreCase(host) && n.clientPort()==port) preferred=n.id();
        if(preferred==0) { preferred=nodes.stream().mapToInt(Config.Node::id).max().orElse(0)+1; nodes.add(new Config.Node(preferred,host,port,0)); }
        client=new AuctionClient(Config.of(config.dir,nodes,Map.of()),tls,preferred,this); endpoint=requested; client.start();
    }
    public void bind(JFrame frame, Consumer<Message> view) {
        views.put(frame,view); frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() { public void windowClosed(WindowEvent e) {
            views.remove(frame); if(views.isEmpty()) close();
        }}); view.accept(null);
    }
    public int viewCount() { return views.size(); }
    public void home(JFrame old) { HomeFrame next=new HomeFrame(this); next.setVisible(true); old.dispose(); }
    public void catalog(JFrame old,String category) { CatalogFrame next=new CatalogFrame(this,category); next.setVisible(true); old.dispose(); }
    public void room(JFrame old,String id,String category) { AuctionRoomFrame next=new AuctionRoomFrame(this,id,category); next.setVisible(true); old.dispose(); }
    public void logout(JFrame old) {
        HubSession next=new HubSession(config,tls); new LoginFrame(next).setVisible(true); close(); old.dispose();
    }
    public void openMonitor() {
        if(client==null || !"ADMIN".equals(client.role())) return;
        if(monitor==null || !monitor.isDisplayable()) monitor=new ServerMonitorFrame(this);
        monitor.setVisible(true); monitor.toFront();
    }
    public void load() { run(() -> client.watch("*"), this::accept, e -> note("",error(e))); }
    public void watch(String id) {
        activeRoom=id; run(() -> client.watch(id), this::accept, e -> note(id,error(e)));
    }
    public void leave(String id) {
        if(activeRoom.equals(id)) activeRoom="";
        run(() -> { client.unwatch(id); return true; }, x -> {}, e -> {});
    }
    private void accept(Message m) {
        for(Map<String,String> row:m.rows) if(row.containsKey("id") && row.containsKey("version")) merge(row);
        if(m.fields.containsKey("id") && m.fields.containsKey("version")) {
            String id=m.get("id"); Map<String,String> old=auctions.get(id);
            boolean fresh=old==null || num(m.fields,"version")>=num(old,"version");
            merge(m.fields);
            if(fresh && m.type.equals("OK")) history(id,m.rows);
        }
        refresh(m);
    }
    private void merge(Map<String,String> row) {
        String id=row.get("id"); Map<String,String> old=auctions.get(id);
        if(old!=null && num(row,"version")<num(old,"version")) return;
        Map<String,String> next=new LinkedHashMap<>(); if(old!=null) next.putAll(old); next.putAll(row);
        if(next.getOrDefault("category","").isBlank()) next.put("category","Khác"); auctions.put(id,next); received.put(id,System.nanoTime());
        // LIST không chứa giá khởi điểm/mô tả; lấy một snapshot khi lần đầu thấy phiên, không hỏi lặp theo đồng hồ.
        if(!next.containsKey("startPrice") && detailsRequested.add(id)) run(() -> client.request(Message.of("WATCH","auction",id)),this::accept,e -> detailsRequested.remove(id));
    }
    private void history(String id,List<Map<String,String>> rows) {
        List<Map<String,String>> bids=rows.stream().filter(r -> r.containsKey("amount")).map(Map::copyOf).toList();
        histories.put(id,bids); for(Map<String,String> b:bids) if(b.get("user").equals(user())) participated.add(id);
    }
    public boolean participated(String id) { return participated.contains(id); }
    public void bidAccepted(String id) { participated.add(id); }
    public long remaining(String id) {
        Map<String,String> a=auctions.get(id); if(a==null) return 0;
        long elapsed=(System.nanoTime()-received.getOrDefault(id,System.nanoTime()))/1_000_000;
        long starts=num(a,"startsInMs")-elapsed;
        return Math.max(0,"WAITING".equals(a.get("state")) && starts>0?starts:num(a,"remainMs")-elapsed);
    }
    public String state(String id) {
        Map<String,String> a=auctions.get(id); if(a==null) return "Chờ dữ liệu";
        long elapsed=(System.nanoTime()-received.getOrDefault(id,System.nanoTime()))/1_000_000;
        return switch(a.getOrDefault("state","")) { case "WAITING" -> num(a,"startsInMs")>elapsed ? "Sắp bắt đầu" : remaining(id)>0 ? "Đang diễn ra" : "Đang chốt kết quả…"; case "RUNNING" -> remaining(id)>0 ? "Đang diễn ra" : "Đang chốt kết quả…"; case "ENDED" -> "Đã kết thúc"; case "CANCELLED" -> "Đã hủy"; default -> "Chờ dữ liệu"; };
    }
    public boolean canBid(String id) {
        Map<String,String> a=auctions.get(id); return online() && a!=null && state(id).equals("Đang diễn ra") && !user().equals(a.get("seller")) && !user().equals(a.get("leader"));
    }
    public boolean canCancel(String id) {
        Map<String,String> a=auctions.get(id); return online() && a!=null && user().equals(a.get("seller")) && num(a,"bids")==0 && Set.of("RUNNING","WAITING").contains(a.get("state"));
    }
    public String user() { return client==null ? "" : client.user(); }
    public boolean online() { return client!=null && client.online(); }
    public String status() { return online() ? "Server: "+client.server()+" · Chủ: "+(primary.equals("0")?"Đang bầu chọn":primary) : "Đang nối lại…"; }
    public String footer() { return "Người dùng: "+user()+"    |    "+status(); }
    public void note(String id,String text) {
        notices.computeIfAbsent(id,k -> new ArrayList<>()).add(java.time.LocalTime.now().withNano(0)+"  "+text);
        refresh(Message.of("NOTICE","id",id,"text",text));
    }
    public String notes(String id) {
        List<String> all=new ArrayList<>(notices.getOrDefault("",List.of())); all.addAll(notices.getOrDefault(id,List.of()));
        return String.join("\n",all);
    }
    private void refresh(Message event) { for(Consumer<Message> view:List.copyOf(views.values())) view.accept(event); }
    @Override public void onMessage(Message m) { SwingUtilities.invokeLater(() -> {
        if(closed) return;
        if(m.type.equals("CLUSTER")) { if(!primary.equals(m.get("primary"))) note("","Server chủ: "+m.get("primary")); primary=m.get("primary"); }
        else if(Set.of("OUTBID","WON","LOST").contains(m.type)) {
            participated.add(m.get("id")); note(m.get("id"),(m.type.equals("OUTBID")?"Bạn đã bị vượt giá":m.type.equals("WON")?"Bạn đã thắng":"Phiên kết thúc, bạn không thắng")+" · "+m.get("name"));
        } else {
            Map<String,String> before=auctions.get(m.get("id")); long previous=before==null?-1:num(before,"version");
            if(m.type.equals("UPDATE") && num(m.fields,"version")>previous && before!=null && num(m.fields,"remainMs")>remaining(m.get("id"))+1000 && m.get("kind").equals("BID")) note(m.get("id"),"Phiên đã được gia hạn.");
            accept(m);
            if(m.type.equals("UPDATE") && m.get("id").equals(activeRoom) && m.get("kind").equals("BID") && num(m.fields,"version")>previous) {
                String id=activeRoom; long version=num(m.fields,"version");
                run(() -> client.request(Message.of("HISTORY","auction",id)), reply -> {
                    if(auctions.containsKey(id) && num(auctions.get(id),"version")==version) { history(id,reply.rows); refresh(reply); }
                }, e -> note(id,error(e)));
            }
            if(m.type.equals("UPDATE") && m.get("kind").equals("EXTENDED")) note(m.get("id"),"Phiên đã được gia hạn.");
        }
        refresh(m);
    }); }
    @Override public void onConnection(boolean online,Config.Node node) { SwingUtilities.invokeLater(() -> { if(!closed) note("",online?"Đã nối "+node:"Mất kết nối. Đang nối lại…"); }); }
    public <T> void run(Callable<T> action,Consumer<T> success,Consumer<Exception> failure) {
        new SwingWorker<T,Void>() { protected T doInBackground() throws Exception { return action.call(); }
            protected void done() { if(closed) return; try { success.accept(get()); } catch(Exception e) { Throwable cause=e.getCause(); failure.accept(cause instanceof Exception ex?ex:e); } }
        }.execute();
    }
    public static long num(Map<String,String> a,String key) { try { return Long.parseLong(a.getOrDefault(key,"0")); } catch(Exception e) { return 0; } }
    public static String money(long value) { return vn.nhom05.auction.client.ui.Theme.money(value); }
    public static String duration(long value) { return vn.nhom05.auction.client.ui.Theme.duration(value); }
    public static long amount(String value) { return Long.parseLong(value.replace(".","").replace(",","").replace(" ","").trim()); }
    public static String error(Exception e) {
        if(e instanceof AuctionClient.ServerException s) return s.reply.get("text").isBlank()?"Server từ chối yêu cầu: "+s.code:s.reply.get("text");
        return "Chưa nhận được xác nhận. Vui lòng kiểm tra kết nối.";
    }
    @Override public void close() { closed=true; clock.stop(); if(monitor!=null) monitor.dispose(); if(client!=null) client.close(); views.clear(); }
}
