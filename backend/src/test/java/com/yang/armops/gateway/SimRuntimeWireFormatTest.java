package com.yang.armops.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Uses the production HTTP stack against a real socket. web_console reads
 * exactly Content-Length bytes, so a chunked request arrives as an empty body;
 * MockRestServiceServer would not catch that because it bypasses the request factory.
 */
class WebConsoleWireFormatTest {
    private HttpServer server;
    private final List<String> received = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/", exchange -> {
            var length = exchange.getRequestHeaders().getFirst("Content-Length");
            var chunked = exchange.getRequestHeaders().getFirst("Transfer-Encoding");
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.add(exchange.getRequestURI().getPath() + " length=" + length + " chunked=" + chunked + " " + body);
            var reply = exchange.getRequestURI().getPath().equals("/api/plan")
                    ? "{\"ok\":true,\"preview_id\":\"p1\"}" : "{\"ok\":true}";
            var bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    /**
     * A keep-alive connection the robot already closed: the first attempt gets
     * no response at all. Safe requests are retried once; execute is not.
     */
    @Test
    void safeRequestsAreRetriedOnceAfterAClosedConnection() throws Exception {
        try (var socket = new java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())) {
            var requests = new java.util.concurrent.atomic.AtomicInteger();
            var serverThread = new Thread(() -> {
                try {
                    for (int i = 0; i < 2; i++) {
                        try (var client = socket.accept()) {
                            var in = new java.io.BufferedReader(new java.io.InputStreamReader(client.getInputStream()));
                            var line = in.readLine();
                            requests.incrementAndGet();
                            if (i == 0) {
                                continue;   // close without answering
                            }
                            var length = 0;
                            while ((line = in.readLine()) != null && !line.isEmpty()) {
                                if (line.toLowerCase().startsWith("content-length:")) {
                                    length = Integer.parseInt(line.substring(15).trim());
                                }
                            }
                            for (int k = 0; k < length; k++) {
                                in.read();
                            }
                            var body = "{\"ok\":true}";
                            client.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                                    + "Content-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body)
                                    .getBytes(StandardCharsets.UTF_8));
                        }
                    }
                } catch (IOException ignored) {
                }
            });
            serverThread.start();
            var gateway = new WebConsoleRobotGateway(RestClient.builder(), new ObjectMapper());
            var arm = new RobotEndpoint(1L, "arm", "http://127.0.0.1:" + socket.getLocalPort());

            gateway.setIo(arm, "tool", 1);

            assertThat(requests.get()).isEqualTo(2);
            serverThread.join(2000);
        }
    }

    @Test
    void postsCarryContentLengthAndAJsonBody() {
        var gateway = new WebConsoleRobotGateway(RestClient.builder(), new ObjectMapper());
        var arm = new RobotEndpoint(1L, "arm", "http://127.0.0.1:" + server.getAddress().getPort());

        gateway.startMove(arm, new JointTarget(List.of(0.0, -1.57, 1.57, -1.57, -1.57, 0.0), Speed.LOW));

        assertThat(received).hasSize(2);
        assertThat(received.get(0)).startsWith("/api/plan").doesNotContain("length=null")
                .contains("chunked=null").contains("\"joints\":[0.0,-1.57").contains("\"speed\":\"low\"");
        assertThat(received.get(1)).startsWith("/api/execute").contains("\"preview_id\":\"p1\"");
    }
}
