package com.tidechat.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Random;

/**
 * DeepSeek 官方语音识别（ASR）客户端：
 * {@code POST {base}/v1/tools/asr}，{@code multipart/form-data}，文件字段名固定为 {@code file}。
 *
 * <p>接口事实（见 https://api-docs.deepseek.com/zh-cn/guides/asr/）：</p>
 * <ul>
 *   <li>只接受 16 位 PCM WAV；采样率 8000/16000/22050/24000/32000/44100/48000 Hz，单/双声道；</li>
 *   <li>文件 ≤ 8 MiB、时长 ≤ 120 秒；</li>
 *   <li>响应 {@code {"request_id":"...","text":"...","duration_ms":3200}}，语种自动识别、无参数；</li>
 *   <li>鉴权 {@code Authorization: Bearer <API Key>}。</li>
 * </ul>
 *
 * <p>安全：日志只记录状态码、字节数、文本长度等元信息，绝不打印 API Key；
 * 错误信息里也不拼 Authorization 头，且会把误回显的 Key 替换成 {@code ***}。</p>
 */
public final class AsrClient {
    public interface Callback {
        /** 识别成功：text 可能为空串（静音/无有效语音），durationMs 缺省为 0。 */
        void onResult(String text, int durationMs);

        /** 失败：message 是可直接展示给用户的中文提示。 */
        void onError(String message);
    }

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 120_000;
    private static final int MAX_ERROR_CHARS = 300;
    private static final String USER_AGENT = "DeepSeekAPI-Android/1.1";

    private AsrClient() {}

    /**
     * ASR 端点：baseUrl 去掉尾部斜杠；已以 {@code /v1} 结尾则补 {@code /tools/asr}，
     * 否则补 {@code /v1/tools/asr}。空值回落到官方地址。
     */
    public static String asrEndpoint(String baseUrl) {
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (b.isEmpty()) b = Prefs.DEFAULT_BASE_URL;
        if (b.endsWith("/v1")) return b + "/tools/asr";
        return b + "/v1/tools/asr";
    }

    /**
     * 后台上传 {@code wav} 并识别。立即返回，结果通过 {@link Callback}（主线程）回调。
     *
     * @param c       上下文（仅用于兜底日志，不参与网络）
     * @param baseUrl 用户填写的 Base URL，为空时用官方地址
     * @param apiKey  API Key；为空直接 onError，不发请求
     * @param wav     16 位 PCM WAV 文件（通常来自 {@link VoiceRecorder}）
     */
    public static void transcribe(Context c, String baseUrl, String apiKey, File wav, Callback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        final String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) {
            postError(main, cb, "请先在设置里填写 API Key");
            return;
        }
        if (wav == null || !wav.exists() || !wav.isFile() || wav.length() == 0) {
            postError(main, cb, "录音文件不存在，请重新录制");
            return;
        }
        final String endpoint = asrEndpoint(baseUrl);
        final File file = wav;
        Thread t = new Thread(() -> run(endpoint, key, file, main, cb), "deepseek-asr");
        t.setDaemon(true);
        t.start();
    }

    // ---------------------------------------------------------------- 网络线程

    private static void run(String endpoint, String key, File wav, Handler main, Callback cb) {
        HttpURLConnection conn = null;
        long startedAt = System.currentTimeMillis();
        try {
            String boundary = newBoundary();
            byte[] head = multipartHead(boundary).getBytes(StandardCharsets.UTF_8);
            byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
            long fileLength = wav.length();
            if (fileLength > 8L * 1024 * 1024) {
                postError(main, cb, "录音文件过大（上限 8 MiB），请缩短录音");
                return;
            }
            long total = head.length + fileLength + tail.length;

            conn = (HttpURLConnection) new URL(endpoint).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setDoInput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Authorization", "Bearer " + key);
            // 自己算好总长度，固定长度流式上传：既避免整包进内存，也让 Content-Length 精确。
            conn.setFixedLengthStreamingMode(total);

            IOException uploadError = null;
            try (OutputStream out = conn.getOutputStream()) {
                out.write(head);
                copy(wav, out);
                out.write(tail);
                out.flush();
            } catch (IOException e) {
                // 服务端可能没读完请求体就返回 401/404 并断开，此时仍以响应状态为准，
                // 只有拿不到状态码时才把写字时的异常当网络错误抛出。
                uploadError = e;
            }

            int status;
            try {
                status = conn.getResponseCode();
            } catch (IOException e) {
                if (uploadError != null) throw uploadError;
                throw e;
            }
            String body = readAll(status >= 400 ? conn.getErrorStream() : conn.getInputStream());

            if (status < 200 || status >= 300) {
                String safe = sanitize(shorten(body), key);
                DebugLog.log("asr failed status=" + status + " bytes=" + total
                        + " ms=" + (System.currentTimeMillis() - startedAt) + " body=" + safe);
                postError(main, cb, httpErrorMessage(status, safe));
                return;
            }

            String text = "";
            int durationMs = 0;
            try {
                JSONObject root = new JSONObject(body);
                text = root.optString("text", "");
                durationMs = root.optInt("duration_ms", 0);
            } catch (Exception e) {
                DebugLog.log("asr bad json len=" + body.length());
                postError(main, cb, "接口返回格式异常：" + sanitize(shorten(body), key));
                return;
            }
            DebugLog.log("asr ok status=" + status + " bytes=" + total + " textLen=" + text.length()
                    + " durationMs=" + durationMs + " ms=" + (System.currentTimeMillis() - startedAt));
            final String resultText = text == null ? "" : text;
            final int resultMs = Math.max(0, durationMs);
            main.post(() -> {
                if (cb != null) cb.onResult(resultText, resultMs);
            });
        } catch (OutOfMemoryError e) {
            DebugLog.log("asr oom");
            postError(main, cb, "网络异常：内存不足");
        } catch (Exception e) {
            DebugLog.log("asr exception", e);
            String detail = e.getMessage();
            if (detail == null || detail.trim().isEmpty()) detail = e.getClass().getSimpleName();
            postError(main, cb, "网络异常：" + sanitize(detail, key));
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {}
            }
        }
    }

    /** multipart 头部：只有一个文件字段 {@code file}，filename 与 Content-Type 固定。 */
    private static String multipartHead(String boundary) {
        return "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"voice.wav\"\r\n"
                + "Content-Type: audio/wav\r\n"
                + "\r\n";
    }

    private static String newBoundary() {
        Random random = new Random();
        return "----TideChatBoundary" + Long.toHexString(System.currentTimeMillis())
                + Long.toHexString(random.nextLong());
    }

    private static void copy(File file, OutputStream out) throws Exception {
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }

    /** 非 2xx 的错误映射：401/404 给固定中文提示，其余带上（截断并脱敏的）响应体。 */
    private static String httpErrorMessage(int status, String body) {
        switch (status) {
            case 401:
                return "API Key 无效或已过期";
            case 403:
                return "当前 API Key 无权使用语音识别";
            case 404:
                return "当前 API 地址不支持语音识别";
            case 413:
                return "录音文件过大（上限 8 MiB）";
            case 429:
                return "请求过于频繁，请稍后再试";
            case 500:
            case 502:
            case 503:
            case 504:
                return "语音识别服务暂时不可用（HTTP " + status + "）";
            default:
                return body.isEmpty()
                        ? "语音识别失败（HTTP " + status + "）"
                        : "语音识别失败（HTTP " + status + "）：" + body;
        }
    }

    // ---------------------------------------------------------------- 工具

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
            byte[] buffer = new byte[4096];
            int n;
            while ((n = stream.read(buffer)) > 0) out.write(buffer, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static String shorten(String text) {
        if (text == null) return "";
        String s = text.trim();
        return s.length() > MAX_ERROR_CHARS ? s.substring(0, MAX_ERROR_CHARS) + "…" : s;
    }

    /** 抹掉文本里可能误回显的 API Key，保证错误信息/日志不泄露凭据。 */
    private static String sanitize(String text, String key) {
        if (text == null) return "";
        String out = text;
        if (key != null && key.length() >= 8) out = out.replace(key, "***");
        return out.replaceAll("(?i)bearer\\s+[A-Za-z0-9._\\-]+", "Bearer ***");
    }

    private static void postError(Handler main, Callback cb, String message) {
        final String msg = message == null || message.isEmpty() ? "语音识别失败，请重试" : message;
        main.post(() -> {
            if (cb != null) cb.onError(msg);
        });
    }
}