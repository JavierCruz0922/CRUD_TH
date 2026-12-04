package edu.recursoshumanos.client;

import static org.junit.jupiter.api.Assertions.assertThrows;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class SocketClientUnavailableServerTest {
    @Test
    void connectionFailsWhenNoServerListensOnTheSelectedPort() throws Exception {
        int port = PostgresTestSupport.availablePort();

        assertThrows(IOException.class, () -> new SocketClient("127.0.0.1", port));
    }
}
