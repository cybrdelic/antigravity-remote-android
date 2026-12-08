package com.cybrdelic.antigravity;

import android.content.Context;
import android.os.SystemClock;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

final class ApiClientUploadAndSseTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        HttpServer deadLan = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        deadLan.start();
        int deadPort = deadLan.getAddress().getPort();
        deadLan.stop(0);

        AtomicInteger uploadedBytes = new AtomicInteger();
        HttpServer ts = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        ts.createContext("/", ex -> {
            String p = ex.getRequestURI().getPath();
            if ("/api/uploads".equals(p)) {
                byte[] data = ex.getRequestBody().readAllBytes();
                uploadedBytes.set(data.length);
                byte[] resp = ("{\"name\":\"sample.png\",\"path\":\"C:/u/sample.png\",\"mimeType\":\"image/png\",\"sizeBytes\":" + data.length + ",\"urlPath\":\"/raw\",\"thumbUrlPath\":\"/thumb\"}").getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, resp.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
                ex.close();
                return;
            }
            if ("/api/events".equals(p)) {
                ex.getResponseHeaders().add("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, 0);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write("event: connected\ndata: {\"ok\":true}\n\n".getBytes(StandardCharsets.UTF_8));
                    os.write("event: transcript_dirty\ndata: {\"convId\":\"c1\"}\n\n".getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
                ex.close();
                return;
            }
            if ("/api/files".equals(p)) {
                byte[] resp = "{\"workspaces\":[\"C:/ws\"],\"dir\":\"\",\"directories\":[{\"name\":\"src\",\"relPath\":\"src\",\"path\":\"C:/ws/src\",\"root\":\"ws\"}],\"files\":[{\"name\":\"shot.png\",\"relPath\":\"shot.png\",\"path\":\"C:/u/shot.png\",\"root\":\"Session Uploads\",\"kind\":\"image\",\"sizeBytes\":123,\"isUpload\":true,\"canDelete\":true,\"urlPath\":\"/raw\",\"thumbUrlPath\":\"/thumb\"}]}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, resp.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
                ex.close();
                return;
            }
            ex.sendResponseHeaders(404, 0);
            ex.close();
        });
        ts.start();

        try {
            SystemClock.now = 5000L;
            ApiClient api = new ApiClient(new Context());
            api.saveConfig("http://127.0.0.1:" + deadPort, "http://127.0.0.1:" + ts.getAddress().getPort(), "tok");

            byte[] payload = new byte[8192];
            AtomicLong lastSent = new AtomicLong();
            Models.AttachmentDraft d = api.uploadAttachmentStream(
                null, "sample.png", "image/png", "", payload.length,
                () -> new ByteArrayInputStream(payload),
                (sent, total) -> lastSent.set(sent));
            check(uploadedBytes.get() == payload.length, "streamed exact bytes via failover");
            check(lastSent.get() == payload.length, "progress reached 100%");
            check("ready".equals(d.status) && "/thumb".equals(d.thumbUrlPath), "parsed upload draft metadata");

            ApiClient.FilesListing fl = api.listFiles("_workspace", "", "", "", "all");
            check(fl.directories.size() == 1 && "src".equals(fl.directories.get(0).name), "parsed directories");
            check(fl.files.size() == 1 && fl.files.get(0).isUpload && fl.files.get(0).canDelete, "parsed upload flags");

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> evConv = new AtomicReference<>("");
            ApiClient.SseSubscription sub = api.connectEventStream(null, new ApiClient.SseListener() {
                @Override public void onEvent(String eventType, JSONObject data) {
                    if ("transcript_dirty".equals(eventType) && data != null) {
                        evConv.set(data.optString("convId", ""));
                        latch.countDown();
                    }
                }
                @Override public void onDisconnected(Exception error) {}
            });
            check(latch.await(4, TimeUnit.SECONDS) && "c1".equals(evConv.get()), "SSE failed over and delivered event");
            sub.close();
            System.out.println("ApiClientUploadAndSseTest PASS: streaming upload failover, progress, files dir parsing & SSE failover");
        } finally {
            ts.stop(0);
        }
    }
}
