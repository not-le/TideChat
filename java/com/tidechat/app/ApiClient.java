package com.tidechat.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Minimal streaming client for the DeepSeek Anthropic-compatible Messages API
 * and for OpenAI-compatible {@code /chat/completions} endpoints.
 */
public final class ApiClient {
    public interface EventSink {
        void onEvent(JSONObject event);
        void onComplete();
        void onFailure(ApiException e);
    }

    public interface VerifySink {
        void onSuccess(String models);
        void onFailure(ApiException e);
    }

    public static final class Cancel {
        private volatile boolean cancelled;
        private volatile HttpURLConnection connection;

        public void cancel() {
            cancelled = true;
            HttpURLConnection c = connection;
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Exception ignored) {}
            }
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }

    private ApiClient() {}

    public static String messagesEndpoint(String baseUrl) {
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (b.endsWith("/anthropic/v1")) return b + "/messages";
        if (b.endsWith("/v1")) b = b.substring(0, b.length() - 3);
        return b + "/anthropic/v1/messages";
    }

    public static String modelsEndpoint(String baseUrl) {
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b + "/models";
    }

    /**
     * 把用户填写的 Base URL 归一化成 OpenAI 兼容服务的根地址：
     * 去掉末尾斜杠，剥掉 {@code /chat/completions}、{@code /completions}、{@code /messages}
     * 以及 DeepSeek 的 {@code /anthropic}、{@code /anthropic/v1} 等协议后缀
     * （这些只对 Anthropic Messages 有意义）。保留 {@code /v1}，由调用方决定是否补全。
     */
    public static String normalizeOpenAiBase(String baseUrl) {
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        String[] suffixes = {"/chat/completions", "/completions", "/messages", "/anthropic/v1", "/anthropic"};
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String suffix : suffixes) {
                if (b.endsWith(suffix)) {
                    b = b.substring(0, b.length() - suffix.length());
                    while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
                    stripped = true;
                    break;
                }
            }
        }
        return b;
    }

    /**
     * OpenAI 兼容的对话端点：Base URL 已以 {@code /v1} 结尾时直接用
     * {@code {base}/chat/completions}，否则补成 {@code {base}/v1/chat/completions}。
     */
    public static String chatCompletionsEndpoint(String baseUrl) {
        String b = normalizeOpenAiBase(baseUrl);
        if (b.endsWith("/v1")) return b + "/chat/completions";
        return b + "/v1/chat/completions";
    }

    public static Cancel stream(String baseUrl, String apiKey, JSONObject body, EventSink sink) {
        return stream(baseUrl, apiKey, body, Prefs.FORMAT_ANTHROPIC, sink);
    }

    public static Cancel stream(String baseUrl, String apiKey, JSONObject body, String format, EventSink sink) {
        Cancel cancel = new Cancel();
        boolean openAi = Prefs.FORMAT_OPENAI.equals(format);
        Thread t = new Thread(() -> runStream(baseUrl, apiKey, body, openAi, sink, cancel), "deepseek-stream");
        t.setDaemon(true);
        t.start();
        return cancel;
    }

    private static void runStream(String baseUrl, String apiKey, JSONObject body, boolean openAi,
                                  EventSink sink, Cancel cancel) {
        HttpURLConnection conn = null;
        boolean sawStop = false;
        try {
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            String url = openAi ? chatCompletionsEndpoint(baseUrl) : messagesEndpoint(baseUrl);
            conn = (HttpURLConnection) new URL(url).openConnection();
            cancel.connection = conn;
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(300000);
            conn.setDoOutput(true);
            conn.setDoInput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "text/event-stream");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("User-Agent", "DeepSeekAPI-Android/1.0");
            if (openAi) {
                conn.setRequestProperty("Authorization", "Bearer " + apiKey);
            } else {
                conn.setRequestProperty("x-api-key", apiKey);
            }
            conn.setFixedLengthStreamingMode(payload.length);

            OutputStream out = conn.getOutputStream();
            out.write(payload);
            out.flush();
            out.close();

            int status = conn.getResponseCode();
            String contentType = conn.getContentType();
            DebugLog.log("stream format=" + (openAi ? "openai" : "anthropic") + " status=" + status
                    + " type=" + contentType + " bytes=" + payload.length);
            if (status < 200 || status >= 300) {
                String text = readAll(status >= 400 ? conn.getErrorStream() : conn.getInputStream());
                DebugLog.log("stream error body=" + shorten(text));
                String message = extractError(text);
                sink.onFailure(new ApiException(ApiException.Kind.HTTP, message, status));
                return;
            }
            if (contentType == null || !contentType.contains("text/event-stream")) {
                String text = readAll(conn.getInputStream());
                DebugLog.log("non-sse body=" + shorten(text));
                sink.onFailure(new ApiException(ApiException.Kind.PROTOCOL,
                        "接口没有返回流式数据：" + shorten(text), status));
                return;
            }

            BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            String line;
            String eventName = "";
            StringBuilder data = new StringBuilder();
            while ((line = reader.readLine()) != null) {
                if (cancel.isCancelled()) throw new ApiException(ApiException.Kind.CANCELLED, "cancelled", 0);
                if (line.isEmpty()) {
                    if (data.length() > 0) {
                        JSONObject object = dispatch(eventName, data.toString(), sink);
                        if (object != null) {
                            String type = object.optString("type");
                            if ("message_stop".equals(type)) sawStop = true;
                        }
                        data.setLength(0);
                    }
                    eventName = "";
                    continue;
                }
                if (line.startsWith(":")) continue;
                if (line.startsWith("event:")) {
                    eventName = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    String piece = line.substring(5);
                    if (piece.startsWith(" ")) piece = piece.substring(1);
                    if (openAi) {
                        // OpenAI 协议每个 data 行就是一个完整的 JSON（或 [DONE]），
                        // 不依赖空行分帧；这样对省略空行的兼容实现也能解析。
                        if ("[DONE]".equals(piece.trim())) {
                            sawStop = true;
                        } else if (dispatchOpenAi(piece, sink)) {
                            sawStop = true;
                        }
                    } else {
                        if (data.length() > 0) data.append('\n');
                        data.append(piece);
                    }
                }
            }
            if (data.length() > 0) dispatch(eventName, data.toString(), sink);
            if (cancel.isCancelled()) {
                sink.onFailure(new ApiException(ApiException.Kind.CANCELLED, "cancelled", 0));
            } else if (sawStop) {
                sink.onComplete();
            } else {
                sink.onFailure(new ApiException(ApiException.Kind.INTERRUPTED, "stream ended early", 0));
            }
        } catch (ApiException e) {
            DebugLog.log("stream ApiException", e);
            if (cancel.isCancelled()) {
                sink.onFailure(new ApiException(ApiException.Kind.CANCELLED, "cancelled", 0));
            } else {
                sink.onFailure(e);
            }
        } catch (IOException e) {
            DebugLog.log("stream IOException", e);
            if (cancel.isCancelled()) {
                sink.onFailure(new ApiException(ApiException.Kind.CANCELLED, "cancelled", 0));
            } else {
                sink.onFailure(new ApiException(ApiException.Kind.NETWORK, e.getMessage(), 0));
            }
        } catch (Exception e) {
            DebugLog.log("stream Exception", e);
            if (cancel.isCancelled()) {
                sink.onFailure(new ApiException(ApiException.Kind.CANCELLED, "cancelled", 0));
            } else {
                sink.onFailure(new ApiException(ApiException.Kind.PROTOCOL, e.getMessage(), 0));
            }
        } finally {
            cancel.connection = null;
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {}
            }
        }
    }

    /**
     * 解析一个 OpenAI 兼容的 SSE data 负载：把 chunk 原样交给 sink（
     * {@code choices[0].delta.content} / {@code reasoning_content} / {@code usage}
     * 的语义由 ChatEngine 处理）。返回 true 表示收到 {@code [DONE]}。
     */
    static boolean dispatchOpenAi(String data, EventSink sink) {
        String trimmed = data == null ? "" : data.trim();
        if (trimmed.isEmpty()) return false;
        if ("[DONE]".equals(trimmed)) return true;
        try {
            JSONObject object = new JSONObject(trimmed);
            if (object.has("error")) {
                JSONObject err = object.optJSONObject("error");
                String msg = err != null ? err.optString("message") : object.optString("error");
                sink.onFailure(new ApiException(ApiException.Kind.STREAM, msg, 0));
                return false;
            }
            sink.onEvent(object);
        } catch (Exception e) {
            DebugLog.log("openai chunk parse failed: " + shorten(trimmed));
        }
        return false;
    }

    /** Returns the parsed event, or null for keep-alives and unparseable frames. */
    private static JSONObject dispatch(String eventName, String data, EventSink sink) {
        if (data == null) return null;
        String trimmed = data.trim();
        if (trimmed.isEmpty() || "[DONE]".equals(trimmed)) return null;
        try {
            JSONObject object = new JSONObject(trimmed);
            if (object.has("error")) {
                JSONObject err = object.optJSONObject("error");
                String msg = err != null ? err.optString("message") : object.optString("error");
                sink.onFailure(new ApiException(ApiException.Kind.STREAM, msg, 0));
                return null;
            }
            if ("error".equals(eventName)) {
                sink.onFailure(new ApiException(ApiException.Kind.STREAM, trimmed, 0));
                return null;
            }
            sink.onEvent(object);
            return object;
        } catch (Exception e) {
            if ("error".equals(eventName)) {
                sink.onFailure(new ApiException(ApiException.Kind.STREAM, trimmed, 0));
            }
            return null;
        }
    }

    public static Cancel verify(String baseUrl, String apiKey, VerifySink sink) {
        return verify(baseUrl, apiKey, Prefs.FORMAT_ANTHROPIC, sink);
    }

    public static Cancel verify(String baseUrl, String apiKey, String format, VerifySink sink) {
        Cancel cancel = new Cancel();
        // 连接测试统一走 {base}/models；OpenAI 格式下先把 /anthropic 之类后缀剥掉。
        String modelsUrl = Prefs.FORMAT_OPENAI.equals(format)
                ? modelsEndpoint(normalizeOpenAiBase(baseUrl))
                : modelsEndpoint(baseUrl);
        Thread t = new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(modelsUrl).openConnection();
                cancel.connection = conn;
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Authorization", "Bearer " + apiKey);
                conn.setRequestProperty("User-Agent", "DeepSeekAPI-Android/1.0");
                int status = conn.getResponseCode();
                String text = readAll(status >= 400 ? conn.getErrorStream() : conn.getInputStream());
                if (status < 200 || status >= 300) {
                    sink.onFailure(new ApiException(ApiException.Kind.HTTP, extractError(text), status));
                    return;
                }
                StringBuilder names = new StringBuilder();
                JSONArray data = new JSONObject(text).optJSONArray("data");
                if (data != null) {
                    for (int i = 0; i < data.length(); i++) {
                        JSONObject m = data.optJSONObject(i);
                        if (m == null) continue;
                        String name = m.optString("name");
                        String id = m.optString("id");
                        if (names.length() > 0) names.append("、");
                        names.append(name.isEmpty() ? id : name);
                    }
                }
                sink.onSuccess(names.toString());
            } catch (Exception e) {
                sink.onFailure(new ApiException(ApiException.Kind.NETWORK, e.getMessage(), 0));
            } finally {
                cancel.connection = null;
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Exception ignored) {}
                }
            }
        }, "deepseek-verify");
        t.setDaemon(true);
        t.start();
        return cancel;
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) >= 0) sb.append(buf, 0, n);
        } catch (Exception ignored) {}
        return sb.toString();
    }

    private static String extractError(String text) {
        if (text == null) return "";
        try {
            JSONObject o = new JSONObject(text);
            JSONObject e = o.optJSONObject("error");
            if (e != null) return e.optString("message", text);
            if (o.has("message")) return o.optString("message");
        } catch (Exception ignored) {}
        return shorten(text);
    }

    private static String shorten(String text) {
        if (text == null) return "";
        String s = text.trim();
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }
}
