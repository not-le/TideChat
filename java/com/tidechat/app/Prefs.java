package com.tidechat.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Small, typed wrapper around SharedPreferences. */
public final class Prefs {
    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    public static final String MODEL_FLASH = "deepseek-flash";
    public static final String MODEL_PRO = "deepseek-v4-pro";

    /** Wire protocol used for chat requests. */
    public static final String FORMAT_ANTHROPIC = "anthropic";
    public static final String FORMAT_OPENAI = "openai";

    private final SharedPreferences sp;
    private final SecurePrefs secure;

    public Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("deepseek_api", Context.MODE_PRIVATE);
        secure = new SecurePrefs(c.getApplicationContext());
    }

    public String apiKey() {
        return secure.get("api_key");
    }

    public void setApiKey(String key) {
        secure.put("api_key", key == null ? "" : key.trim());
    }

    public String baseUrl() {
        String v = sp.getString("base_url", DEFAULT_BASE_URL);
        if (v == null || v.trim().isEmpty()) v = DEFAULT_BASE_URL;
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    public void setBaseUrl(String v) {
        sp.edit().putString("base_url", v == null ? DEFAULT_BASE_URL : v.trim()).apply();
    }

    public String model() {
        return sp.getString("model", MODEL_FLASH);
    }

    public void setModel(String v) {
        sp.edit().putString("model", v).apply();
    }

    /**
     * Anthropic Messages（默认）或 OpenAI 兼容 /chat/completions。
     * 只影响后续请求的协议，不改 Key、不改 Base URL、不动已保存的会话。
     */
    public String apiFormat() {
        String v = sp.getString("api_format", FORMAT_ANTHROPIC);
        return FORMAT_OPENAI.equals(v) ? FORMAT_OPENAI : FORMAT_ANTHROPIC;
    }

    public void setApiFormat(String v) {
        sp.edit().putString("api_format", FORMAT_OPENAI.equals(v) ? FORMAT_OPENAI : FORMAT_ANTHROPIC).apply();
    }

    public boolean thinking() {
        return sp.getBoolean("thinking", true);
    }

    public void setThinking(boolean v) {
        sp.edit().putBoolean("thinking", v).apply();
    }

    public boolean search() {
        return sp.getBoolean("search", false);
    }

    public void setSearch(boolean v) {
        sp.edit().putBoolean("search", v).apply();
    }

    public int themeMode() {
        return sp.getInt("theme", ThemeManager.MODE_SYSTEM);
    }

    public void setThemeMode(int v) {
        sp.edit().putInt("theme", v).apply();
    }

    /** 0 = small, 1 = standard, 2 = large, 3 = extra large. */
    public int fontLevel() {
        return sp.getInt("font_level", 1);
    }

    public void setFontLevel(int v) {
        sp.edit().putInt("font_level", Math.max(0, Math.min(3, v))).apply();
    }

    public float fontScale() {
        switch (fontLevel()) {
            case 0: return 0.92f;
            case 2: return 1.10f;
            case 3: return 1.22f;
            default: return 1.0f;
        }
    }

    public String nickname() {
        String v = sp.getString("nickname", "我");
        return v == null || v.trim().isEmpty() ? "我" : v;
    }

    public void setNickname(String v) {
        sp.edit().putString("nickname", v).apply();
    }

    public String customSystemPrompt() {
        return sp.getString("system_prompt", "");
    }

    public void setCustomSystemPrompt(String v) {
        sp.edit().putString("system_prompt", v == null ? "" : v).apply();
    }

    public boolean autoTitle() {
        return sp.getBoolean("auto_title", true);
    }

    public void setAutoTitle(boolean v) {
        sp.edit().putBoolean("auto_title", v).apply();
    }

    public boolean safetyCheck() {
        return sp.getBoolean("safety_check", true);
    }

    public void setSafetyCheck(boolean v) {
        sp.edit().putBoolean("safety_check", v).apply();
    }

    public boolean haptics() {
        return sp.getBoolean("haptics", true);
    }

    public void setHaptics(boolean v) {
        sp.edit().putBoolean("haptics", v).apply();
    }

    public boolean showReasoning() {
        return sp.getBoolean("show_reasoning", true);
    }

    public void setShowReasoning(boolean v) {
        sp.edit().putBoolean("show_reasoning", v).apply();
    }

    public String lastModel() {
        return sp.getString("last_model", model());
    }

    public void setLastModel(String v) {
        sp.edit().putString("last_model", v).apply();
    }
}
