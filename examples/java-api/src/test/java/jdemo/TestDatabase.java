package jdemo;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;

/**
 * Decides whether the Java example tests can run. A test is skipped only when the PostgreSQL
 * port does not accept a connection. Any other start-up failure is a real failure and must fail the test.
 */
final class TestDatabase {
    private TestDatabase() {}

    static boolean reachable() {
        String jdbc = System.getenv().getOrDefault("PG_URL", "jdbc:postgresql://localhost:55432/kest");
        URI uri = URI.create(jdbc.substring("jdbc:".length()));
        int port = uri.getPort() == -1 ? 5432 : uri.getPort();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(uri.getHost(), port), 1000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
