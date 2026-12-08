package com.cybrdelic.antigravity;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.SystemClock;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

final class BridgeRecoveryLoopbackTest {
    private enum Mode { HEALTHY, LOSE_WRITE_REPLY, REJECT_READ, REDIRECT_WRITE, BAD_JSON }

    private static final class Bridge implements AutoCloseable {
        private HttpServer server;
        private final int port;
        private final AtomicReference<Mode> mode = new AtomicReference<>(Mode.HEALTHY);
        private final AtomicInteger requests = new AtomicInteger();
        private final AtomicInteger writes = new AtomicInteger();

        Bridge() throws Exception {
            server = open(0);
            port = server.getAddress().getPort();
        }

        private HttpServer open(int port) throws Exception {
            HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
            s.createContext("/", req -> {
                requests.incrementAndGet();
                boolean mutating = !"GET".equals(req.getRequestMethod());
                if (mutating) {
                    writes.incrementAndGet();
                    req.getRequestBody().readAllBytes();
                }
                try {
                    Mode behavior = mode.get();
                    if (mutating && behavior == Mode.LOSE_WRITE_REPLY) return;
                    if (mutating && behavior == Mode.REDIRECT_WRITE) req.getResponseHeaders().add("Location", url() + "/relay");
                    int status = behavior == Mode.REJECT_READ ? 401 :
                            mutating && behavior == Mode.REDIRECT_WRITE ? 307 : 200;
                    String body = behavior == Mode.BAD_JSON ? "not-json" :
                            "{\"ok\":true,\"bridge\":\"antigravity-native\",\"authenticated\":" +
                            "Bearer fixture".equals(req.getRequestHeaders().getFirst("Authorization")) +
                            ",\"lsConnected\":true,\"conversations\":[]}";
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    req.sendResponseHeaders(status, bytes.length);
                    req.getResponseBody().write(bytes);
                } finally {
                    req.close();
                }
            });
            s.start();
            return s;
        }

        String url() { return "http://127.0.0.1:" + port; }
        void halt() { server.stop(0); server = null; }
        void restart() throws Exception { server = open(port); }
        public void close() { if (server != null) halt(); }
    }

    private static void check(boolean passed, String msg) {
        if (!passed) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        Context ctx = new Context();
        try (Bridge lan = new Bridge(); Bridge ts = new Bridge()) {
            ApiClient app = new ApiClient(ctx);
            app.saveConfig(lan.url(), ts.url(), "fixture");
            check("LAN".equals(app.checkHealth().endpointLabel), "healthy LAN selected");
            app.saveConfig(lan.url(), ts.url(), "wrong");
            check(!app.checkHealth().ok && ts.requests.get() == 0, "open health endpoint must not accept wrong token");
            app.saveConfig(lan.url(), ts.url(), "fixture");
            lan.halt();
            SystemClock.now = 1;
            check("Tailscale".equals(app.checkHealth().endpointLabel), "fallback after LAN hardware disconnected");
            lan.restart();
            app = new ApiClient(ctx); // Simulated Activity recreation/process survives.
            int lanBefore = lan.requests.get();
            int tsBefore = ts.requests.get();
            for (int i = 1; i <= 15; i++) {
                SystemClock.now = i * 100;
                check("Tailscale".equals(app.checkHealth().endpointLabel), "old backoff survives Activity recreation");
            }
            check(lan.requests.get() == lanBefore && ts.requests.get() == tsBefore + 15, "15 app reads, no recovery traffic");

            SystemClock.now = 2001;
            check("LAN".equals(app.checkHealth().endpointLabel), "ordinary read restores LAN after bridge restart");
            check(lan.requests.get() == lanBefore + 1, "one half-open LAN request, no extra health traffic");

            lan.mode.set(Mode.LOSE_WRITE_REPLY);
            int tsWrites = ts.writes.get();
            try {
                app.sendMessageInChat("fixture-thread", "fixture", null);
                throw new AssertionError("lost reply reported as success");
            } catch (Exception expected) {
                check(expected.getMessage().contains("delivery is uncertain"), "operator receives ambiguous-delivery warning");
            }
            check(lan.writes.get() == 1 && ts.writes.get() == tsWrites,
                  "same original write was applied once and not replayed");
            check("Tailscale".equals(app.checkHealth().endpointLabel), "subsequent read can still recover");

            ctx.getSystemService(ConnectivityManager.class).network = "other-wifi";
            lan.mode.set(Mode.HEALTHY);
            check("LAN".equals(app.checkHealth().endpointLabel), "network change permits next ordinary read");

            lan.mode.set(Mode.REJECT_READ);
            tsBefore = ts.requests.get();
            try {
                app.listConversations(false);
                throw new AssertionError("401 reported as success");
            } catch (Exception expected) {
                check(expected.getMessage().contains("401"), "HTTP error preserved");
            }
            check(ts.requests.get() == tsBefore, "authentication error not retried");

            lan.mode.set(Mode.REDIRECT_WRITE);
            int beforeRedirect = lan.writes.get();
            try {
                app.sendMessageInChat("fixture-thread", "fixture", null);
                throw new AssertionError("redirect reported as success");
            } catch (Exception expected) {
                check(expected.getMessage().contains("307"), "redirect surfaced as error");
            }
            check(lan.writes.get() == beforeRedirect + 1 && ts.writes.get() == tsWrites,
                  "mutation is not replayed via redirect");

            lan.mode.set(Mode.BAD_JSON);
            check("Tailscale".equals(app.checkHealth().endpointLabel), "invalid health JSON cannot mark LAN healthy");
            ts.halt();
            check(!app.checkHealth().ok, "both down");
            for (int i = 0; i < 100; i++) check(!app.checkHealth().ok, "requests within cooldown fail without I/O");
            lan.mode.set(Mode.HEALTHY);
            ts.restart();
            SystemClock.now += 120_000;
            check("LAN".equals(app.checkHealth().endpointLabel), "ordinary read recovers after sleep");
        }
        System.out.println("BridgeRecoveryLoopbackTest PASS: stock ApiClient request paths, restart, recreation, route change, ambiguous write, no redirect/replay, auth errors and sleep");
    }
}
