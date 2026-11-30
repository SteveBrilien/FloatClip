package com.floatclip.linux;

import com.floatclip.share.DirectEndpoint;
import com.floatclip.share.DirectPairing;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;

/** Lightweight Linux desktop control surface backed by the same encrypted state as LinuxHub. */
public final class LinuxDesktop {
    private final PrivateState state;
    private final PeerRegistry registry;
    private final JFrame frame=new JFrame("FloatClip");
    private final HistoryModel historyModel=new HistoryModel();
    private final DeviceModel deviceModel=new DeviceModel();
    private final JTable historyTable=new JTable(historyModel),deviceTable=new JTable(deviceModel);
    private final JTextField search=new JTextField();
    private final JLabel serviceState=new JLabel("正在读取服务状态…"),identity=new JLabel();
    private List<PrivateState.HistoryRow> allHistory=List.of();
    private final javax.swing.Timer refreshTimer;

    LinuxDesktop(Path root)throws Exception {
        state=new PrivateState(root);registry=new PeerRegistry(state);registry.migrateLegacyIfNeeded();
        refreshTimer=new javax.swing.Timer(2000,e->refresh());refreshTimer.setRepeats(true);
        build();refresh();refreshTimer.start();
    }
    private static JPanel panel(LayoutManager layout){JPanel p=new JPanel(layout);p.setBorder(new EmptyBorder(14,14,14,14));return p;}
    private static JButton button(String text,Runnable action){JButton b=new JButton(text);b.addActionListener(e->action.run());return b;}
    private void build()throws Exception {
        try{UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());}catch(Exception ignored){}
        frame.setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);frame.setMinimumSize(new Dimension(760,500));frame.setSize(940,640);frame.setLocationByPlatform(true);
        JTabbedPane tabs=new JTabbedPane();tabs.addTab("剪贴板",clipboardPanel());tabs.addTab("设备",devicesPanel());tabs.addTab("设置",settingsPanel());frame.setContentPane(tabs);
        frame.addWindowListener(new java.awt.event.WindowAdapter(){@Override public void windowClosing(java.awt.event.WindowEvent e){refreshTimer.stop();}});
    }
    private JComponent clipboardPanel(){
        JPanel root=panel(new BorderLayout(10,10));JPanel top=new JPanel(new BorderLayout(8,0));search.putClientProperty("JTextField.placeholderText","搜索剪贴板历史");top.add(search,BorderLayout.CENTER);top.add(button("刷新",this::refresh),BorderLayout.EAST);root.add(top,BorderLayout.NORTH);
        historyTable.setFillsViewportHeight(true);historyTable.setAutoCreateRowSorter(true);historyTable.getColumnModel().getColumn(0).setPreferredWidth(145);historyTable.getColumnModel().getColumn(1).setPreferredWidth(150);historyTable.getColumnModel().getColumn(2).setPreferredWidth(500);root.add(new JScrollPane(historyTable),BorderLayout.CENTER);
        JPanel bottom=new JPanel(new FlowLayout(FlowLayout.RIGHT));bottom.add(button("复制选中内容",this::copySelected));root.add(bottom,BorderLayout.SOUTH);
        search.getDocument().addDocumentListener(new DocumentListener(){public void insertUpdate(DocumentEvent e){filterHistory();}public void removeUpdate(DocumentEvent e){filterHistory();}public void changedUpdate(DocumentEvent e){filterHistory();}});return root;
    }
    private JComponent devicesPanel(){
        JPanel root=panel(new BorderLayout(10,10));JPanel top=new JPanel(new FlowLayout(FlowLayout.LEFT));top.add(button("添加设备",this::pairDialog));top.add(button("刷新",this::refresh));root.add(top,BorderLayout.NORTH);
        deviceTable.setFillsViewportHeight(true);deviceTable.setAutoCreateRowSorter(true);deviceTable.getColumnModel().getColumn(0).setPreferredWidth(170);deviceTable.getColumnModel().getColumn(1).setPreferredWidth(160);deviceTable.getColumnModel().getColumn(2).setPreferredWidth(320);deviceTable.getColumnModel().getColumn(3).setPreferredWidth(160);root.add(new JScrollPane(deviceTable),BorderLayout.CENTER);
        JTextArea note=new JTextArea("设备地址只负责路由，身份由已确认的关系密钥验证。首次 P2P 配对使用 24583，同步使用 24582。");note.setEditable(false);note.setOpaque(false);note.setLineWrap(true);note.setWrapStyleWord(true);root.add(note,BorderLayout.SOUTH);return root;
    }
    private JComponent settingsPanel()throws Exception {
        JPanel root=panel(new BorderLayout(10,10));JPanel info=new JPanel();info.setLayout(new BoxLayout(info,BoxLayout.Y_AXIS));identity.setText("设备 ID："+state.identity());info.add(identity);info.add(Box.createVerticalStrut(10));info.add(serviceState);info.add(Box.createVerticalStrut(14));
        JPanel actions=new JPanel(new FlowLayout(FlowLayout.LEFT,8,0));actions.add(button("启动后台同步",()->service("start")));actions.add(button("停止",()->service("stop")));actions.add(button("重启",()->service("restart")));actions.add(button("刷新",this::refresh));info.add(actions);info.add(Box.createVerticalStrut(18));
        JTextArea text=new JTextArea("后台同步服务与这个窗口相互独立。关闭桌面窗口不会停止 FloatClip Hub；系统服务负责持续监听、重连和剪贴板同步。\n\n状态目录："+state.root+"\n同步端口：24582\n首次配对端口：24583");text.setEditable(false);text.setOpaque(false);text.setLineWrap(true);text.setWrapStyleWord(true);info.add(text);root.add(info,BorderLayout.NORTH);return root;
    }
    private void copySelected(){int view=historyTable.getSelectedRow();if(view<0)return;int row=historyTable.convertRowIndexToModel(view);String text=historyModel.rows.get(row).text;try(X11ClipboardBackend clipboard=new X11ClipboardBackend()){clipboard.writeText(text);}catch(Exception e){Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text),null);}}
    private void refresh(){
        SwingWorker<Void,Void> worker=new SwingWorker<>(){List<PrivateState.HistoryRow> history=List.of();List<PeerRegistry.Peer> peers=List.of();String service="未知";
            protected Void doInBackground(){try{history=state.historyRows();}catch(Exception ignored){}try{peers=registry.list();}catch(Exception ignored){}service=serviceState();return null;}
            protected void done(){allHistory=history;filterHistory();deviceModel.set(peers);serviceState.setText(service);}};worker.execute();
    }
    private void filterHistory(){String q=search.getText().trim().toLowerCase(Locale.ROOT);if(q.isEmpty()){historyModel.set(allHistory);return;}historyModel.set(allHistory.stream().filter(r->r.text.toLowerCase(Locale.ROOT).contains(q)||r.sourceName.toLowerCase(Locale.ROOT).contains(q)).toList());}
    private String serviceState(){String active=runSystemctl("is-active"),enabled=runSystemctl("is-enabled");return "后台同步："+("active".equals(active)?"运行中":"未运行")+" · 开机启动："+("enabled".equals(enabled)?"已开启":"未开启");}
    private static String runSystemctl(String action){try{Process p=new ProcessBuilder("systemctl","--user",action,"floatclip-linux.service").redirectErrorStream(true).start();String value=new String(p.getInputStream().readAllBytes()).trim();p.waitFor();return value;}catch(Exception e){return "unavailable";}}
    private void service(String action){if(!Set.of("start","stop","restart").contains(action))return;new SwingWorker<Void,Void>(){Exception failure;protected Void doInBackground(){try{Process p=new ProcessBuilder("systemctl","--user",action,"floatclip-linux.service").inheritIO().start();if(p.waitFor()!=0)throw new IOException("systemctl "+action+" failed");}catch(Exception e){failure=e;}return null;}protected void done(){if(failure!=null)JOptionPane.showMessageDialog(frame,failure.getMessage(),"FloatClip",JOptionPane.ERROR_MESSAGE);refresh();}}.execute();}
    private void pairDialog(){
        JTextField name=new JTextField("Android",18),address=new JTextField(18);JComboBox<String> path=new JComboBox<>(new String[]{"P2P","TAILSCALE","LAN","MANUAL"});JPanel form=new JPanel(new GridLayout(0,2,8,8));form.add(new JLabel("设备名称"));form.add(name);form.add(new JLabel("可达 IP"));form.add(address);form.add(new JLabel("路径类型"));form.add(path);
        if(JOptionPane.showConfirmDialog(frame,form,"添加设备",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)!=JOptionPane.OK_OPTION)return;
        String peerName=name.getText().trim(),ip=address.getText().trim(),kind=Objects.toString(path.getSelectedItem(),"P2P");if(peerName.isEmpty()||ip.isEmpty())return;
        serviceState.setText("正在通过 "+ip+":24583 配对…");new SwingWorker<Void,Void>(){Exception failure;protected Void doInBackground(){try{pair(peerName,ip,DirectEndpoint.Path.valueOf(kind));}catch(Exception e){failure=e;}return null;}protected void done(){if(failure!=null)JOptionPane.showMessageDialog(frame,failure.getMessage(),"配对未完成",JOptionPane.ERROR_MESSAGE);refresh();}}.execute();
    }
    private void pair(String name,String ip,DirectEndpoint.Path path)throws Exception {
        InetAddress address=InetAddress.getByName(ip);DirectEndpoint endpoint=new DirectEndpoint(address,24582,path);String[] relation={null};try(Socket socket=new Socket()){socket.setTcpNoDelay(true);socket.connect(new InetSocketAddress(address,24583),5000);socket.setSoTimeout(75000);
            DirectPairing.connect(socket.getInputStream(),socket.getOutputStream(),code->confirmCode(code),token->{relation[0]=registry.put(name,token,endpoint);},()->{if(relation[0]!=null)try{registry.remove(relation[0]);}catch(Exception ignored){}});
        }
    }
    private boolean confirmCode(String code){final int[] answer={JOptionPane.CANCEL_OPTION};try{SwingUtilities.invokeAndWait(()->answer[0]=JOptionPane.showConfirmDialog(frame,"请确认另一台设备显示完全相同的识别码：\n\n"+code+"\n\n只有一致时才允许配对。","核对识别码",JOptionPane.YES_NO_OPTION,JOptionPane.WARNING_MESSAGE));}catch(Exception ignored){}return answer[0]==JOptionPane.YES_OPTION;}
    void show(){SwingUtilities.invokeLater(()->frame.setVisible(true));}

    private static final class HistoryModel extends AbstractTableModel {
        private final String[] columns={"时间","来源","内容"};private List<PrivateState.HistoryRow> rows=List.of();private final DateTimeFormatter time=DateTimeFormatter.ofPattern("MM-dd HH:mm:ss");
        void set(List<PrivateState.HistoryRow> value){rows=value;fireTableDataChanged();}public int getRowCount(){return rows.size();}public int getColumnCount(){return columns.length;}public String getColumnName(int c){return columns[c];}
        public Object getValueAt(int r,int c){var row=rows.get(r);return switch(c){case 0->Instant.ofEpochMilli(row.createdAt).atZone(ZoneId.systemDefault()).format(time);case 1->row.sourceName+" · "+row.sourcePlatform;default->row.text;};}
    }
    private static final class DeviceModel extends AbstractTableModel {
        private final String[] columns={"设备","路径","地址","关系"};private List<PeerRegistry.Peer> rows=List.of();void set(List<PeerRegistry.Peer> value){rows=value;fireTableDataChanged();}public int getRowCount(){return rows.size();}public int getColumnCount(){return columns.length;}public String getColumnName(int c){return columns[c];}
        public Object getValueAt(int r,int c){var p=rows.get(r);return switch(c){case 0->p.name;case 1->p.endpoint==null?"未设置":p.endpoint.label();case 2->p.endpoint==null?"—":p.endpoint.socket().toString();default->p.relation.substring(0,12)+"…";};}
    }
    public static void main(String[] args)throws Exception {
        Path root=args.length>0?Path.of(args[0]):Path.of(System.getenv().getOrDefault("FLOATCLIP_STATE_DIR",System.getProperty("user.home")+"/.local/share/floatclip"));new LinuxDesktop(root).show();
    }
}
