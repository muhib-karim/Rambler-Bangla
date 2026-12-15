package dev.jason.gboardpatches.extension.quickjs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class QuickJsNgBridgeHardeningTest {

    @Test
    public void parseContentLengthHandlesIdenticalDuplicatesAndRejectsConflicts() throws Exception {
        assertEquals(0L, QuickJsNgBridge.parseContentLengthHeader("0"));
        assertEquals(42L, QuickJsNgBridge.parseContentLengthHeader("42"));
        assertEquals(42L, QuickJsNgBridge.parseContentLengthHeader("42, 42"));
        assertEquals(42L, QuickJsNgBridge.parseContentLengthHeader(" 42 , 42 , 42 "));

        for (String invalid : new String[] {"42, 43", "-1", "+5", "abc", "10, ", "", " ,10"}) {
            try {
                QuickJsNgBridge.parseContentLengthHeader(invalid);
                fail("Expected IOException for Content-Length: " + invalid);
            } catch (IOException expected) {
                // Expected.
            }
        }
    }

    @Test
    public void timeoutMillisClampsUpperBoundAndRejectsNonPositive() throws Exception {
        assertEquals(500, QuickJsNgBridge.timeoutMillis(500L));
        assertEquals(QuickJsNgBridge.MAX_HTTP_TIMEOUT_MS,
                QuickJsNgBridge.timeoutMillis(QuickJsNgBridge.MAX_HTTP_TIMEOUT_MS));
        assertEquals(QuickJsNgBridge.MAX_HTTP_TIMEOUT_MS,
                QuickJsNgBridge.timeoutMillis(120_000L));
        assertEquals(QuickJsNgBridge.MAX_HTTP_TIMEOUT_MS,
                QuickJsNgBridge.timeoutMillis(Long.MAX_VALUE));

        try {
            QuickJsNgBridge.timeoutMillis(0L);
            fail("Expected IOException for 0 timeout");
        } catch (IOException expected) {
            // Expected.
        }
    }

    @Test
    public void redirectValidationBlocksNonHttpSchemesAndHttpsDowngrade() throws Exception {
        URL httpsBase = new URL("https://example.com/start");
        URL httpBase = new URL("http://example.com/start");

        assertEquals("https://example.com/next",
                QuickJsNgBridge.resolveAndValidateRedirectUrl(httpsBase, "/next").toExternalForm());
        assertEquals("https://other.example/path",
                QuickJsNgBridge.resolveAndValidateRedirectUrl(httpBase, "https://other.example/path")
                        .toExternalForm());

        try {
            QuickJsNgBridge.resolveAndValidateRedirectUrl(httpsBase, "http://example.com/insecure");
            fail("Expected HTTPS -> HTTP downgrade to be blocked");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("downgrade"));
        }

        for (String badTarget : new String[] {"file:///etc/passwd", "ftp://example.com/a", "javascript:alert(1)"}) {
            try {
                QuickJsNgBridge.resolveAndValidateRedirectUrl(httpBase, badTarget);
                fail("Expected non-http(s) redirect to fail: " + badTarget);
            } catch (IOException expected) {
                // Expected.
            }
        }
    }

    @Test
    public void httpGetFollowsUpToFiveRedirectsAndRejectsSix() throws Exception {
        AtomicInteger redirectTotal = new AtomicInteger(0);
        try (ServerSocket server = new ServerSocket(0)) {
            int port = server.getLocalPort();
            Thread serverThread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket client = server.accept()) {
                        BufferedReader reader = new BufferedReader(new InputStreamReader(
                                client.getInputStream(), StandardCharsets.ISO_8859_1));
                        String requestLine = reader.readLine();
                        if (requestLine == null) {
                            continue;
                        }
                        String line;
                        while ((line = reader.readLine()) != null && !line.isEmpty()) {
                            // Drain headers.
                        }
                        String path = requestLine.split(" ")[1];
                        OutputStream out = client.getOutputStream();
                        if (path.startsWith("/hop/")) {
                            int remaining = Integer.parseInt(path.substring("/hop/".length()));
                            if (remaining > 0) {
                                redirectTotal.incrementAndGet();
                                String resp = "HTTP/1.1 302 Found\r\n"
                                        + "Location: /hop/" + (remaining - 1) + "\r\n"
                                        + "Content-Length: 0\r\n"
                                        + "Connection: close\r\n\r\n";
                                out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
                            } else {
                                byte[] body = "arrived".getBytes(StandardCharsets.UTF_8);
                                String resp = "HTTP/1.1 200 OK\r\n"
                                        + "Content-Length: " + body.length + "\r\n"
                                        + "Connection: close\r\n\r\n";
                                out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
                                out.write(body);
                            }
                            out.flush();
                        }
                    } catch (IOException ignored) {
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            String ok = QuickJsNgBridge.httpGetForScript(
                    "http://127.0.0.1:" + port + "/hop/5", 5_000L);
            assertEquals("arrived", ok);
            assertEquals(5, redirectTotal.get());

            try {
                QuickJsNgBridge.httpGetForScript(
                        "http://127.0.0.1:" + port + "/hop/6", 5_000L);
                fail("Expected 6 redirects to exceed limit");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("redirect limit"));
            }
        }
    }

    @Test
    public void rawPatchAcceptsIdenticalDuplicateContentLengthAndRejectsConflicting()
            throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            int port = server.getLocalPort();
            Thread serverThread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket client = server.accept()) {
                        BufferedReader reader = new BufferedReader(new InputStreamReader(
                                client.getInputStream(), StandardCharsets.ISO_8859_1));
                        String requestLine = reader.readLine();
                        if (requestLine == null) {
                            continue;
                        }
                        String line;
                        while ((line = reader.readLine()) != null && !line.isEmpty()) {
                            // Drain headers.
                        }
                        String path = requestLine.split(" ")[1];
                        OutputStream out = client.getOutputStream();
                        if ("/same".equals(path)) {
                            String resp = "HTTP/1.1 200 OK\r\n"
                                    + "Content-Length: 5\r\n"
                                    + "Content-Length: 5\r\n"
                                    + "Connection: close\r\n\r\nhello";
                            out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
                        } else {
                            String resp = "HTTP/1.1 200 OK\r\n"
                                    + "Content-Length: 5\r\n"
                                    + "Content-Length: 6\r\n"
                                    + "Connection: close\r\n\r\nhello!";
                            out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
                        }
                        out.flush();
                    } catch (IOException ignored) {
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            String body = QuickJsNgBridge.httpRequestForScript(
                    "PATCH", "http://127.0.0.1:" + port + "/same", (String[]) null, null, "", 5_000L);
            assertEquals("hello", body);

            try {
                QuickJsNgBridge.httpRequestForScript(
                        "PATCH", "http://127.0.0.1:" + port + "/conflict", (String[]) null, null, "", 5_000L);
                fail("Expected conflicting Content-Length to fail");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("Conflicting"));
            }
        }
    }

    @Test
    public void cancelActiveIoForThreadUnblocksStalledRequestPromptly() throws Exception {
        CountDownLatch accepted = new CountDownLatch(1);
        CountDownLatch workerDone = new CountDownLatch(1);
        AtomicReference<Throwable> workerError = new AtomicReference<>();

        try (ServerSocket server = new ServerSocket(0)) {
            int port = server.getLocalPort();
            Thread stallServer = new Thread(() -> {
                try (Socket client = server.accept()) {
                    accepted.countDown();
                    // Hold connection open without replying until client disconnects.
                    client.getInputStream().read();
                } catch (IOException ignored) {
                }
            });
            stallServer.setDaemon(true);
            stallServer.start();

            Thread worker = new Thread(() -> {
                try {
                    QuickJsNgBridge.httpRequestForScript(
                            "PATCH",
                            "http://127.0.0.1:" + port + "/hang",
                            (String[]) null,
                            null,
                            "",
                            30_000L);
                } catch (Throwable failure) {
                    workerError.set(failure);
                } finally {
                    workerDone.countDown();
                }
            });
            worker.start();

            assertTrue("Server should accept request", accepted.await(3, TimeUnit.SECONDS));
            QuickJsNgBridge.cancelActiveIoForThread(worker);
            assertTrue("Blocked worker should unblock quickly on IO cancel",
                    workerDone.await(3, TimeUnit.SECONDS));
            assertTrue("Cancelled IO should throw IOException",
                    workerError.get() instanceof IOException);
        }
    }
}
