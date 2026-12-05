package studio.slidebranch;

import java.awt.Desktop;
import java.awt.FlowLayout;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import studio.slidebranch.shared.Environment;

public final class DesktopLauncher {
    private DesktopLauncher() {}

    public static void main(String[] args) {
        try {
            Path defaultData = Path.of(System.getenv("LOCALAPPDATA"), "SlideBranch", "data");
            Path data = Path.of(Environment.get("SLIDEBRANCH_DATA", defaultData.toString()));
            int port = Integer.parseInt(Environment.get("SLIDEBRANCH_PORT", "0"));
            var binding = NetworkBinding.fromEnvironment();
            int boundPort = Main.start(Files.createDirectories(data.toAbsolutePath()), port, binding);
            URI address = NetworkBinding.loopback().url(boundPort);
            SwingUtilities.invokeLater(() -> showWindow(address));
        } catch (Exception failure) {
            JOptionPane.showMessageDialog(null, failure.getMessage(), "SlideBranch 启动失败", JOptionPane.ERROR_MESSAGE);
            System.exit(1);
        }
    }

    private static void showWindow(URI address) {
        JFrame window = new JFrame("SlideBranch");
        JButton open = new JButton("打开工作台");
        open.addActionListener(event -> {
            try {
                Desktop.getDesktop().browse(address);
            } catch (Exception failure) {
                JOptionPane.showInputDialog(window, "请复制此地址到浏览器打开工作台", address.toString());
            }
        });
        JButton exit = new JButton("退出");
        exit.addActionListener(event -> System.exit(0));
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.CENTER, 16, 16));
        panel.add(new JLabel("工作台地址"));
        var addressField = new JTextField(address.toString(), 25);
        addressField.setEditable(false);
        panel.add(addressField);
        panel.add(open);
        panel.add(exit);
        window.setContentPane(panel);
        window.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        window.pack();
        window.setLocationRelativeTo(null);
        window.setVisible(true);
        open.doClick();
    }
}
