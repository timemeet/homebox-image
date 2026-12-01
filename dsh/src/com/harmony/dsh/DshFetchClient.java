package com.harmony.dsh;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.HttpsURLConnection;

/**
 * DshFetchClient — harness fetch 桥的 HTTP 执行端。
 *
 * 上行: engine → __emmQueue(fetchStart, id, requestJson) → startFetch(id, json)
 * 下行: onFetchHeaders/onFetchChunk/onFetchDone/onFetchFail 回投 JS。
 * SSE/stream 支持: chunk 增量回投。
 */
public final class DshFetchClient {
    public interface FetchCallback {
        void onFetchHeaders(long id, int status, String headersJson);
        void onFetchChunk(long id, String chunkText);
        void onFetchDone(long id);
        void onFetchFail(long id, String error);
    }

    private FetchCallback callback;
    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "dsh-fetch");
        t.setDaemon(true);
        return t;
    });

    public void setCallback(FetchCallback cb) { this.callback = cb; }

    public void startFetch(long id, String requestJson) {
        pool.submit(() -> {
            try {
                doFetch(id, new JSONObject(requestJson));
            } catch (Exception e) {
                if (callback != null) callback.onFetchFail(id, String.valueOf(e.getMessage()));
            }
        });
    }

    private void doFetch(long id, JSONObject req) throws Exception {
        String url = req.optString("url");
        String method = req.optString("method", "GET").toUpperCase();
        JSONObject headers = req.optJSONObject("headers");
        String body = req.has("body") && !req.isNull("body") ?
                (req.get("body") instanceof byte[] ? null : req.optString("body")) : null;
        Object bodyObj = req.opt("body");

        URL u = new URL(url);
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(300000);
        conn.setRequestMethod(method);
        boolean isPost = "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method);
        if (isPost) conn.setDoOutput(true);

        // headers
        if (headers != null) {
            java.util.Iterator<String> it = headers.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = headers.optString(k);
                if (k.equalsIgnoreCase("content-encoding") || k.equalsIgnoreCase("content-length")) continue;
                conn.setRequestProperty(k, v);
            }
        }
        conn.setRequestProperty("Accept-Encoding", "gzip");

        // body
        if (isPost && bodyObj != null) {
            byte[] data;
            if (bodyObj instanceof byte[]) {
                data = (byte[]) bodyObj;
            } else if (bodyObj instanceof org.json.JSONArray || bodyObj instanceof JSONObject) {
                data = bodyObj.toString().getBytes("UTF-8");
            } else {
                data = String.valueOf(bodyObj).getBytes("UTF-8");
            }
            if (data.length > 0) {
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(data);
                }
            }
        }

        int status = conn.getResponseCode();

        // headers 下行
        JSONObject respHeaders = new JSONObject();
        java.util.Map<String, java.util.List<String>> hm = conn.getHeaderFields();
        if (hm != null) {
            for (Map.Entry<String, java.util.List<String>> e : hm.entrySet()) {
                if (e.getKey() == null) continue;
                java.util.List<String> vs = e.getValue();
                if (vs == null || vs.isEmpty()) continue;
                respHeaders.put(e.getKey().toLowerCase(), vs.get(vs.size() - 1));
            }
        }
        if (callback != null) callback.onFetchHeaders(id, status, respHeaders.toString());

        // body 流式下行
        InputStream raw = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String enc = conn.getContentEncoding();
        InputStream in = (raw != null && "gzip".equalsIgnoreCase(enc)) ? new GZIPInputStream(raw) : raw;
        if (in == null) {
            if (callback != null) callback.onFetchDone(id);
            return;
        }

        // chunk 粒度: SSE 行或 8KB 块
        boolean sse = false;
        if (headers != null) {
            String accept = headers.optString("Accept", headers.optString("accept", ""));
            sse = accept.contains("text/event-stream");
        }

        try {
            byte[] buf = new byte[8192];
            int n;
            ByteArrayOutputStream lineBuf = new ByteArrayOutputStream();
            while ((n = in.read(buf)) > 0) {
                if (sse) {
                    lineBuf.write(buf, 0, n);
                    // 以 \n\n 事件边界或行转发
                    String chunk = new String(lineBuf.toByteArray(), "UTF-8");
                    if (chunk.contains("\n")) {
                        if (callback != null) callback.onFetchChunk(id, chunk);
                        lineBuf.reset();
                    }
                } else {
                    String chunk = new String(buf, 0, n, "UTF-8");
                    if (callback != null) callback.onFetchChunk(id, chunk);
                }
            }
            if (lineBuf.size() > 0 && callback != null) {
                callback.onFetchChunk(id, new String(lineBuf.toByteArray(), "UTF-8"));
            }
        } finally {
            try { in.close(); } catch (IOException ignore) {}
            conn.disconnect();
        }
        if (callback != null) callback.onFetchDone(id);
    }

    public void dispose() { pool.shutdown(); }
}
