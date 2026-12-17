package studio.slidebranch.cloud;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

final class CloudMail implements CloudAuth.Mail {
    private static final int TIMEOUT_MILLIS = 10_000;
    private final String host;
    private final int port;
    private final String username;
    private final String password;

    CloudMail(String host, int port, String username, String password) {
        if (host.isBlank() || port < 1 || port > 65_535 || username == null || password.isBlank()) {
            throw new IllegalArgumentException("请配置有效的 SMTP 主机、端口、发件邮箱和授权码。");
        }
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
    }

    @Override
    public void send(String recipient, String code) throws IOException {
        var factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        try (var connection = new Socket()) {
            connection.connect(new InetSocketAddress(host, port), TIMEOUT_MILLIS);
            try (var socket = (SSLSocket) factory.createSocket(connection, host, port, true)) {
                socket.setSoTimeout(TIMEOUT_MILLIS);
                var parameters = socket.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                socket.setSSLParameters(parameters);
                socket.startHandshake();

                var input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                var output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII));
                expect(input, 220, "连接");
                command(output, "EHLO localhost");
                expect(input, 250, "EHLO");
                command(output, "AUTH LOGIN");
                expect(input, 334, "登录");
                command(output, base64(username));
                expect(input, 334, "账号");
                command(output, base64(password));
                expect(input, 235, "认证");
                command(output, "MAIL FROM:<" + username + ">");
                expect(input, 250, "发件人");
                command(output, "RCPT TO:<" + recipient + ">");
                expect(input, 250, "收件人", 251);
                command(output, "DATA");
                expect(input, 354, "正文");
                writeMessage(output, recipient, code);
                expect(input, 250, "投递");
            }
        }
    }

    private void writeMessage(BufferedWriter output, String recipient, String code) throws IOException {
        String text = "你的 SlideBranch 登录验证码是 " + code + "。验证码在 10 分钟内有效。\r\n"
                + "如果你没有请求验证码，可以忽略这封邮件。\r\n";
        output.write("From: <" + username + ">\r\n");
        output.write("To: <" + recipient + ">\r\n");
        output.write("Date: " + DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC)) + "\r\n");
        output.write("Subject: =?UTF-8?B?" + base64("SlideBranch 登录验证码") + "?=\r\n");
        output.write("MIME-Version: 1.0\r\n");
        output.write("Content-Type: text/plain; charset=UTF-8\r\n");
        output.write("Content-Transfer-Encoding: base64\r\n\r\n");
        output.write(Base64.getMimeEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)));
        output.write("\r\n.\r\n");
        output.flush();
    }

    private static void command(BufferedWriter output, String line) throws IOException {
        output.write(line);
        output.write("\r\n");
        output.flush();
    }

    // Only locally generated diagnostics may be logged. SMTP replies can contain private data.
    private static final class ProtocolFailure extends IOException {
        ProtocolFailure(String message) {
            super(message);
        }
    }

    static String diagnostic(IOException failure) {
        if (failure instanceof ProtocolFailure) return failure.getMessage();
        if (failure instanceof java.net.UnknownHostException) return "无法解析 SMTP 主机名，请检查发信服务器地址。";
        if (failure instanceof java.net.SocketTimeoutException) return "SMTP 连接或响应超时，请检查网络和端口。";
        if (failure instanceof javax.net.ssl.SSLException) return "SMTP 加密连接失败，请检查服务器证书和隐式 TLS 端口。";
        if (failure instanceof java.net.ConnectException) return "无法连接 SMTP 服务，请检查发信服务器地址和端口。";
        return failure.getClass().getSimpleName();
    }

    private static void expect(BufferedReader input, int expected, String step, int... alternatives) throws IOException {
        for (int lineNumber = 0; lineNumber < 30; lineNumber++) {
            String line = input.readLine();
            if (line == null || line.length() < 3 || !line.substring(0, 3).matches("[0-9]{3}")) {
                throw new ProtocolFailure("SMTP 响应无效（" + step + "）。");
            }
            int status = Integer.parseInt(line.substring(0, 3));
            boolean accepted = status == expected;
            for (int alternative : alternatives) {
                accepted |= status == alternative;
            }
            if (!accepted) {
                String hint = status == 535 ? "请检查发件邮箱是否开启 SMTP，以及授权码是否属于该邮箱。" : "";
                throw new ProtocolFailure("SMTP 返回 " + status + "（" + step + "）。" + hint);
            }
            if (line.length() == 3 || line.charAt(3) == ' ') {
                return;
            }
            if (line.charAt(3) != '-') {
                throw new ProtocolFailure("SMTP 响应无效（" + step + "）。");
            }
        }
        throw new ProtocolFailure("SMTP 响应过长（" + step + "）。");
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
