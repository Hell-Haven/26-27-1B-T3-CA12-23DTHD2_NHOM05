package vn.nhom05.auction.client.ui;

import java.awt.*;
import java.awt.event.*;
import java.text.NumberFormat;
import java.util.Locale;
import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.border.AbstractBorder;
import javax.swing.plaf.*;
import javax.swing.plaf.basic.*;
import javax.swing.table.*;

/** Các cửa sổ dùng chung màu và cỡ chữ để dễ đọc khi Windows phóng to. */
public final class Theme {
    public static final Color PRIMARY = new Color(0x0B6B5D), PRIMARY_DARK = new Color(0x084E44),
        BACKGROUND = new Color(0xF3F6F5), SURFACE = Color.WHITE, TEXT = new Color(0x18352F),
        MUTED = new Color(0x62756F), LINE = new Color(0xDCE5E1), DANGER = new Color(0xB83242),
        WARNING = new Color(0xB76110), SUCCESS = new Color(0x087453);
    private Theme() {}
    public static void install() {
        UIManager.put("ButtonUI", FlatButtonUI.class.getName());
        UIManager.put("TextFieldUI", FlatTextUI.class.getName());
        UIManager.put("PasswordFieldUI", FlatPasswordUI.class.getName());
        UIManager.put("ComboBoxUI", FlatComboUI.class.getName());
        UIManager.put("ScrollBarUI", FlatScrollUI.class.getName());
        UIManager.put("ScrollPaneUI", FlatPaneUI.class.getName());
        UIManager.put("SplitPaneUI", FlatSplitUI.class.getName());
        UIManager.put("TableUI", FlatTableUI.class.getName());
        UIManager.put("defaultFont", font(Font.PLAIN, 14));
        for (Object key : UIManager.getDefaults().keySet().toArray())
            if (key.toString().endsWith(".font")) UIManager.put(key, font(Font.PLAIN, 14));
        UIManager.put("Panel.background", BACKGROUND);
        UIManager.put("Label.foreground", TEXT);
        UIManager.put("Table.background", SURFACE);
        UIManager.put("Table.foreground", TEXT);
        UIManager.put("Table.selectionBackground", new Color(0xE5F2ED));
        UIManager.put("Table.selectionForeground", TEXT);
        UIManager.put("Table.gridColor", LINE);
        UIManager.put("Table.scrollPaneBorder", new RoundBorder(8, new Insets(3, 3, 3, 3)));
        UIManager.put("TableHeader.background", new Color(0xF1F5F3));
        UIManager.put("TableHeader.foreground", MUTED);
        UIManager.put("TextField.border", new RoundBorder(8, new Insets(7, 10, 7, 10)));
        UIManager.put("PasswordField.border", new RoundBorder(8, new Insets(7, 10, 7, 10)));
        UIManager.put("TextArea.border", BorderFactory.createEmptyBorder(8, 10, 8, 10));
        UIManager.put("ScrollPane.border", new RoundBorder(8, new Insets(3, 3, 3, 3)));
        UIManager.put("ScrollPane.background", SURFACE);
        UIManager.put("Viewport.background", SURFACE);
        UIManager.put("ComboBox.background", SURFACE);
        UIManager.put("ComboBox.foreground", TEXT);
        UIManager.put("ComboBox.selectionBackground", new Color(0xE5F2ED));
        UIManager.put("ComboBox.selectionForeground", TEXT);
        UIManager.put("SplitPane.border", BorderFactory.createEmptyBorder());
        UIManager.put("SplitPaneDivider.border", BorderFactory.createEmptyBorder());
        UIManager.put("SplitPane.dividerSize", 12);
        UIManager.put("TextField.margin", new Insets(7, 9, 7, 9));
        UIManager.put("PasswordField.margin", new Insets(7, 9, 7, 9));
    }
    public static JButton primaryButton(String text) {
        JButton b = button(text); b.setBackground(PRIMARY); b.setForeground(Color.WHITE); return b;
    }
    public static JButton button(String text) {
        JButton b = new JButton(text); b.setFocusPainted(true); b.setContentAreaFilled(false); b.setOpaque(false);
        b.setBackground(SURFACE); b.setForeground(TEXT);
        b.addFocusListener(new FocusAdapter() { public void focusGained(FocusEvent e) { b.putClientProperty("keyboardFocus", e.getCause().name().startsWith("TRAVERSAL")); b.repaint(); } public void focusLost(FocusEvent e) { b.putClientProperty("keyboardFocus", false); b.repaint(); } });
        b.addKeyListener(new KeyAdapter() { public void keyPressed(KeyEvent e) { b.putClientProperty("keyboardFocus", true); b.repaint(); } });
        b.addMouseListener(new MouseAdapter() { public void mousePressed(MouseEvent e) { b.putClientProperty("keyboardFocus", false); b.repaint(); } });
        b.setBorder(new RoundBorder(8, new Insets(8, 14, 8, 14))); return b;
    }
    public static Font font(int style, float size) { return new Font("Segoe UI", style, 14).deriveFont(size); }
    public static Border card() { return new RoundBorder(8, new Insets(16, 16, 16, 16)); }
    public static JPanel surface(LayoutManager layout) {
        JPanel panel = new JPanel(layout) {
            protected void paintComponent(Graphics g) {
                Graphics2D copy = smooth(g); copy.setColor(SURFACE); copy.fillRoundRect(0, 0, getWidth(), getHeight(), 16, 16); copy.dispose();
            }
        };
        panel.setOpaque(false); panel.setBorder(card()); return panel;
    }
    private static Graphics2D smooth(Graphics g) { Graphics2D c = (Graphics2D)g.create(); c.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); return c; }
    private static void fieldBackground(Graphics g, JComponent c) { Graphics2D copy = smooth(g); copy.setColor(c.isEnabled() ? SURFACE : BACKGROUND); copy.fillRoundRect(0, 0, c.getWidth(), c.getHeight(), 16, 16); copy.dispose(); }
    public static final class RoundBorder extends AbstractBorder implements UIResource {
        private final int radius; private final Insets padding;
        public RoundBorder(int radius, Insets padding) { this.radius = radius; this.padding = padding; }
        public Insets getBorderInsets(Component c) { return (Insets)padding.clone(); }
        public Insets getBorderInsets(Component c, Insets insets) { insets.set(padding.top, padding.left, padding.bottom, padding.right); return insets; }
        public void paintBorder(Component c, Graphics g, int x, int y, int w, int h) {
            Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            boolean focused = c.hasFocus() || c instanceof Container container && focus != null && SwingUtilities.isDescendingFrom(focus, container);
            if(c instanceof AbstractButton) focused = c.hasFocus() && Boolean.TRUE.equals(((JComponent)c).getClientProperty("keyboardFocus"));
            boolean primaryButton = c instanceof AbstractButton && PRIMARY.equals(c.getBackground());
            if(primaryButton && !focused) return;
            Graphics2D copy = smooth(g); copy.setColor(focused ? primaryButton ? PRIMARY_DARK : PRIMARY : LINE); copy.setStroke(new BasicStroke(focused ? 1.5f : 1));
            copy.drawRoundRect(x + 1, y + 1, w - 3, h - 3, radius * 2, radius * 2); copy.dispose();
        }
    }
    public static class FlatButtonUI extends BasicButtonUI {
        public static ComponentUI createUI(JComponent c) { return new FlatButtonUI(); }
        protected void installDefaults(AbstractButton b) { super.installDefaults(b); b.setOpaque(false); b.setBorder(new RoundBorder(8, new Insets(8, 14, 8, 14))); }
        public void update(Graphics g, JComponent c) {
            AbstractButton b = (AbstractButton)c; Graphics2D copy = smooth(g);
            Color color = b.getBackground(); if (!b.isEnabled()) color = BACKGROUND; else if (b.getModel().isPressed()) color = color.darker();
            copy.setColor(color); copy.fillRoundRect(0, 0, c.getWidth(), c.getHeight(), 16, 16); copy.dispose(); paint(g, c);
        }
        protected void paintText(Graphics g, JComponent c, Rectangle bounds, String text) {
            AbstractButton b = (AbstractButton)c; g.setColor(b.isEnabled() ? b.getForeground() : MUTED);
            BasicGraphicsUtils.drawStringUnderlineCharAt(g, text, b.getDisplayedMnemonicIndex(), bounds.x, bounds.y + g.getFontMetrics().getAscent());
        }
    }
    public static class FlatTextUI extends BasicTextFieldUI {
        public static ComponentUI createUI(JComponent c) { return new FlatTextUI(); }
        protected void paintBackground(Graphics g) { fieldBackground(g, getComponent()); }
        public Dimension getPreferredSize(JComponent c) { Dimension size = super.getPreferredSize(c); size.height = Math.max(36, size.height); return size; }
    }
    public static class FlatPasswordUI extends BasicPasswordFieldUI {
        public static ComponentUI createUI(JComponent c) { return new FlatPasswordUI(); }
        protected void paintBackground(Graphics g) { fieldBackground(g, getComponent()); }
        public Dimension getPreferredSize(JComponent c) { Dimension size = super.getPreferredSize(c); size.height = Math.max(36, size.height); return size; }
    }
    public static class FlatComboUI extends BasicComboBoxUI {
        public static ComponentUI createUI(JComponent c) { return new FlatComboUI(); }
        protected void installDefaults() { super.installDefaults(); comboBox.setBorder(new RoundBorder(8, new Insets(5, 8, 5, 8))); comboBox.setBackground(SURFACE); }
        protected JButton createArrowButton() {
            JButton b = new JButton() { protected void paintComponent(Graphics g) {
                Graphics2D copy = smooth(g); copy.setColor(MUTED); int x = getWidth()/2, y = getHeight()/2;
                copy.setStroke(new BasicStroke(1.5f)); copy.drawLine(x-4,y-2,x,y+2); copy.drawLine(x,y+2,x+4,y-2); copy.dispose();
            }};
            b.setBorder(BorderFactory.createEmptyBorder()); b.setPreferredSize(new Dimension(22, 24)); b.setFocusable(false); return b;
        }
        public void paintCurrentValueBackground(Graphics g, Rectangle bounds, boolean focus) { g.setColor(SURFACE); g.fillRect(bounds.x, bounds.y, bounds.width, bounds.height); }
    }
    public static class FlatScrollUI extends BasicScrollBarUI {
        public static ComponentUI createUI(JComponent c) { return new FlatScrollUI(); }
        protected void configureScrollBarColors() { thumbColor = new Color(0xBCCDC6); trackColor = SURFACE; }
        public Dimension getPreferredSize(JComponent c) { return new Dimension(10, 10); }
        protected JButton createDecreaseButton(int direction) { return zero(); }
        protected JButton createIncreaseButton(int direction) { return zero(); }
        private JButton zero() { JButton b = new JButton(); b.setPreferredSize(new Dimension()); return b; }
        protected void paintThumb(Graphics g, JComponent c, Rectangle r) { Graphics2D copy = smooth(g); copy.setColor(thumbColor); copy.fillRoundRect(r.x + 2, r.y + 2, Math.max(3, r.width - 4), Math.max(3, r.height - 4), 6, 6); copy.dispose(); }
    }
    public static class FlatPaneUI extends BasicScrollPaneUI {
        public static ComponentUI createUI(JComponent c) { return new FlatPaneUI(); }
        protected void installDefaults(JScrollPane pane) { super.installDefaults(pane); pane.setBorder(new RoundBorder(8, new Insets(3, 3, 3, 3))); pane.setViewportBorder(null); pane.getViewport().setBackground(SURFACE); }
    }
    public static class FlatSplitUI extends BasicSplitPaneUI {
        public static ComponentUI createUI(JComponent c) { return new FlatSplitUI(); }
        public BasicSplitPaneDivider createDefaultDivider() { return new BasicSplitPaneDivider(this) { public void paint(Graphics g) { g.setColor(BACKGROUND); g.fillRect(0, 0, getWidth(), getHeight()); } }; }
    }
    public static class FlatTableUI extends BasicTableUI {
        public static ComponentUI createUI(JComponent c) { return new FlatTableUI(); }
        protected void installDefaults() {
            super.installDefaults(); table.setRowHeight(32); table.setShowVerticalLines(false); table.setShowHorizontalLines(true); table.setIntercellSpacing(new Dimension(0, 1));
            table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
                public Component getTableCellRendererComponent(JTable t, Object v, boolean selected, boolean focus, int row, int col) {
                    super.getTableCellRendererComponent(t, v, selected, false, row, col); setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                    setHorizontalAlignment(col == 1 ? SwingConstants.RIGHT : SwingConstants.LEFT); if(!selected) setBackground(row % 2 == 0 ? SURFACE : new Color(0xFAFCFB)); return this;
                }
            });
            table.getTableHeader().setPreferredSize(new Dimension(0, 34));
            table.getTableHeader().setDefaultRenderer(new DefaultTableCellRenderer() {
                public Component getTableCellRendererComponent(JTable t, Object v, boolean selected, boolean focus, int row, int col) {
                    super.getTableCellRendererComponent(t, v, false, false, row, col); setBackground(new Color(0xF1F5F3)); setForeground(MUTED); setFont(font(Font.BOLD, 13));
                    setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10)); setHorizontalAlignment(col == 1 ? SwingConstants.RIGHT : SwingConstants.LEFT); return this;
                }
            });
        }
    }
    public static String money(long amount) { return NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN")).format(amount) + " đ"; }
    public static String duration(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 86400 ? String.format("%d ngày %02d:%02d", s / 86400, s / 3600 % 24, s / 60 % 60)
            : String.format("%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }
}
