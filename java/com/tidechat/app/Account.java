package com.tidechat.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Account balance from the official DeepSeek platform API ({@code GET /user/balance}).
 * Only the official host is supported; relay/proxy base URLs simply report "不可用".
 */
public final class Account {
    public interface Callback {
        void onBalance(String text, double amount, String currency);
    }

    private static final long CACHE_MS = 60_000L;

    private static volatile String cachedText = "";
    private static volatile double cachedAmount;
    private static volatile String cachedCurrency = "CNY";
    private static volatile long fetchedAt;
    private static volatile boolean fetching;

    private Account() {}

    /** Last known balance text ("" when unknown). */
    public static String text() {
        return cachedText;
    }

    public static boolean isOfficial(String baseUrl) {
        String b = baseUrl == null ? "" : baseUrl.trim().toLowerCase();
        if (b.isEmpty()) b = "https://api.deepseek.com";
        try {
            String host = new URL(b).getHost();
            return host != null && (host.equals("api.deepseek.com") || host.endsWith(".deepseek.com"));
        } catch (Exception e) {
            return false;
        }
    }

    /** Refreshes at most once a minute; safe to call often. */
    public static void refresh(Context context, Prefs prefs, Callback callback) {
        if (fetchedAt != 0 && System.currentTimeMillis() - fetchedAt < CACHE_MS) {
            if (callback != null) callback.onBalance(cachedText, cachedAmount, cachedCurrency);
            return;
        }
        if (fetching) return;
        final String key = prefs.apiKey();
        if (key == null || key.isEmpty()) return;
        final String baseUrl = prefs.baseUrl();
        if (!isOfficial(baseUrl)) {
            cachedText = "";
            if (callback != null) callback.onBalance("", 0, "CNY");
            return;
        }
        fetching = true;
        new Thread(() -> {
            String text = "";
            double amount = 0;
            String currency = "CNY";
            HttpURLConnection conn = null;
            try {
                String b = baseUrl == null || baseUrl.trim().isEmpty()
                        ? "https://api.deepseek.com" : baseUrl.trim();
                while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
                if (b.endsWith("/v1")) b = b.substring(0, b.length() - 3);
                if (b.endsWith("/anthropic")) b = b.substring(0, b.length() - 10);
                conn = (HttpURLConnection) new URL(b + "/user/balance").openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("Authorization", "Bearer " + key);
                conn.setRequestProperty("x-api-key", key);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "DeepSeekAPI-Android/1.1");
                int status = conn.getResponseCode();
                String body = readAll(status >= 400 ? conn.getErrorStream() : conn.getInputStream());
                if (status >= 200 && status < 300) {
                    JSONObject root = new JSONObject(body);
                    JSONArray infos = root.optJSONArray("balance_infos");
                    if (infos != null && infos.length() > 0) {
                        JSONObject info = infos.optJSONObject(0);
                        if (info != null) {
                            currency = info.optString("currency", "CNY");
                            String total = info.optString("total_balance", "");
                            try {
                                amount = Double.parseDouble(total);
                            } catch (Exception ignored) {
                                amount = 0;
                            }
                            if (!total.isEmpty()) {
                                text = "余额 " + (currency.equals("CNY") ? "¥" : "$") + trimMoney(total);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
                // network problems simply leave the balance unknown
            } finally {
                if (conn != null) conn.disconnect();
                fetching = false;
            }
            cachedText = text;
            cachedAmount = amount;
            cachedCurrency = currency;
            fetchedAt = System.currentTimeMillis();
            if (callback != null) {
                final String t = text;
                final double a = amount;
                final String cu = currency;
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .post(() -> callback.onBalance(t, a, cu));
            }
        }, "deepseek-balance").start();
    }

    private static String trimMoney(String raw) {
        try {
            double v = Double.parseDouble(raw);
            if (v >= 1000) return String.format(java.util.Locale.US, "%,.2f", v);
            if (v >= 1) return String.format(java.util.Locale.US, "%.2f", v);
            return String.format(java.util.Locale.US, "%.4f", v);
        } catch (Exception e) {
            return raw;
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}