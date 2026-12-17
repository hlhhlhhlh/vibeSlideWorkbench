package studio.slidebranch.cloud;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

// Disposable test database and mailbox. This class is never packaged.
public class HotspotMail {
    public static void main(String[] args) throws Exception {
        try (var auth = new CloudAuth("owner@example.org",
                (email, code) -> Files.writeString(Path.of("mail"), code), true)) {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", Integer.parseInt(args[0])), 8);
            server.createContext("/", exchange -> {
                try (exchange) {
                    auth.handle(exchange, exchange.getRequestMethod(), exchange.getRequestURI().getPath());
                } catch (Exception error) {
                    error.printStackTrace();
                }
            });
            server.start();
            System.in.read();
            server.stop(0);
        }
    }
}
