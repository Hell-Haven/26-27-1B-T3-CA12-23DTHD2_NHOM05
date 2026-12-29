package client.ui;

import client.util.Theme;
import vn.nhom05.auction.common.Message;
import javax.swing.*;
import java.awt.*;

/** Giữ các giới hạn của server ở cạnh ô nhập; server vẫn duyệt lại toàn bộ lệnh. */
public final class CreateAuctionDialog extends JDialog {
    public final JTextField name=new JTextField(28), start=new JTextField("100000"), step=new JTextField("10000"), duration=new JTextField("30"), delay=new JTextField("0");
    public final JTextArea description=new JTextArea(3,28);
    public final JComboBox<String> category=new JComboBox<>(HubSession.CATEGORIES);
    public final JButton submit=new JButton("Đăng phiên"), cancel=new JButton("Hủy");
    public final JLabel error=new JLabel(" ");
    public CreateAuctionDialog(JFrame owner,HubSession session) {
        super(owner,"Đăng phiên đấu giá",true); JPanel form=new JPanel(new GridBagLayout()); form.setBackground(Color.WHITE); form.setBorder(BorderFactory.createEmptyBorder(18,22,18,22));
        description.setLineWrap(true); description.setWrapStyleWord(true);
        String[] labels={"Tên sản phẩm", "Danh mục", "Mô tả", "Giá khởi điểm (đ)", "Bước giá (đ)", "Thời lượng (phút)", "Bắt đầu sau (phút)"};
        JComponent[] inputs={name,category,new JScrollPane(description),start,step,duration,delay};
        GridBagConstraints g=new GridBagConstraints(); g.gridx=0; g.fill=GridBagConstraints.HORIZONTAL; g.weightx=1;
        for(int i=0;i<labels.length;i++) {
            JLabel label=new JLabel(labels[i]); label.setFont(Theme.FONT_SMALL); label.setLabelFor(inputs[i]); g.gridy=i*2; g.insets=new Insets(i==0?0:9,0,4,0); form.add(label,g);
            inputs[i].setFont(Theme.FONT_NORMAL); inputs[i].setPreferredSize(new Dimension(430,i==2?68:34)); g.gridy++; g.insets=new Insets(0,0,0,0); form.add(inputs[i],g);
        }
        error.setForeground(Theme.DANGER_TEXT); error.setFont(Theme.FONT_SMALL); g.gridy++; form.add(error,g);
        JPanel buttons=new JPanel(new FlowLayout(FlowLayout.RIGHT)); buttons.setOpaque(false); submit.setBackground(Theme.PRIMARY); submit.setForeground(Color.WHITE); submit.setOpaque(true); submit.setContentAreaFilled(true); submit.setBorderPainted(false); submit.setFont(Theme.FONT_SUBTITLE); buttons.add(cancel); buttons.add(submit); g.gridy++; form.add(buttons,g);
        cancel.addActionListener(e -> dispose()); submit.addActionListener(e -> {
            try {
                String title=name.getText().trim(), desc=description.getText().trim();
                if(title.isEmpty() || title.length()>100) throw new IllegalArgumentException("Tên sản phẩm cần 1–100 ký tự.");
                if(desc.length()>1000) throw new IllegalArgumentException("Mô tả tối đa 1000 ký tự.");
                long price=HubSession.amount(start.getText()), increment=HubSession.amount(step.getText()), minutes=Long.parseLong(duration.getText().trim()), wait=Long.parseLong(delay.getText().trim());
                if(price<1 || price>1_000_000_000_000L || increment<1 || increment>1_000_000_000_000L) throw new IllegalArgumentException("Giá và bước giá từ 1 đến 1.000.000.000.000 đ.");
                if(minutes<1 || minutes>43200 || wait<0 || wait>43200) throw new IllegalArgumentException("Thời lượng 1–43.200 phút; chờ 0–43.200 phút.");
                Message command=Message.of("CREATE","name",title,"desc",desc,"category",category.getSelectedItem(),"startPrice",price,"step",increment,"durationSec",minutes*60,"delaySec",wait*60);
                submit.setEnabled(false); submit.setText("Đang gửi…"); error.setText(" ");
                session.run(() -> session.client.command(command), m -> { session.note("","Đã đăng phiên: "+title); dispose(); }, ex -> { error.setText(HubSession.error(ex)); error.setToolTipText(error.getText()); submit.setEnabled(true); submit.setText("Đăng phiên"); });
            } catch(NumberFormatException ex) { error.setText("Các giá trị tiền và thời gian phải là số nguyên."); }
            catch(IllegalArgumentException ex) { error.setText(ex.getMessage()); }
        });
        add(form); getRootPane().setDefaultButton(submit); pack(); setResizable(false); setLocationRelativeTo(owner);
    }
}
