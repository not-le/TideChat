package com.tidechat.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class SettingsActivity extends BaseActivity {
    private static final int REQ_EXPORT = 71;
    private static final int REQ_IMPORT = 72;
    private Prefs prefs;
    private LinearLayout list;
    private TextView apiKeyValue;
    private TextView baseUrlValue;
    private TextView apiFormatValue;
    private TextView modelValue;
    private TextView themeValue;
    private TextView fontValue;
    private TextView promptValue;
    private TextView trashValue;
    private Switch thinkSwitch;
    private Switch searchSwitch;
    private Switch titleSwitch;
    private Switch safetySwitch;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(p.surfaceAlt);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(p.surfaceAlt);
        root.addView(column, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        column.addView(buildTopBar(), new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(this, 56)));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(Ui.dp(this, 16), Ui.dp(this, 2), Ui.dp(this, 16), Ui.dp(this, 36));
        scroll.addView(list, new ScrollView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        column.addView(scroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        buildContent();
        setContentView(root);
        applyInsets(column, true, true);
    }

    private View buildTopBar() {
        FrameLayout bar = new FrameLayout(this);
        bar.setBackgroundColor(p.surfaceAlt);
        FrameLayout back = new FrameLayout(this);
        back.setBackground(Ui.ripple(Ui.bg(p.surfaceAlt, 999, this), Ui.alpha(p.text, 0.08f)));
        back.setClickable(true);
        back.setOnClickListener(v -> finish());
        IconView arrow = new IconView(this).glyph(IconView.Glyph.BACK).color(p.text);
        back.addView(arrow, new FrameLayout.LayoutParams(Ui.dp(this, 18), Ui.dp(this, 18), Gravity.CENTER));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36));
        blp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        blp.leftMargin = Ui.dp(this, 16);
        bar.addView(back, blp);
        TextView title = Ui.text(this, "设置", 17, p.text, true);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        return bar;
    }

    private void buildContent() {
        addSection("账户");
        LinearLayout account = card();
        account.addView(row(IconView.Glyph.KEY, "API Key", "仅保存在本机，已加密",
                apiKeyValue = valueText(maskKey(prefs.apiKey())), this::editApiKey, true));
        divider(account);
        account.addView(row(IconView.Glyph.GLOBE, "API 地址", null,
                baseUrlValue = valueText(hostOf(prefs.baseUrl())), this::editBaseUrl, true));
        divider(account);
        TextView formatValue = valueText(apiFormatName(prefs.apiFormat()));
        // 「Anthropic Messages」比其它行的值长，单独放宽一点避免被省略号截断。
        formatValue.setMaxWidth(Ui.dp(this, 150));
        apiFormatValue = formatValue;
        account.addView(row(IconView.Glyph.WAVE, "API 格式", "切换协议，不改 Key 与地址",
                formatValue, this::pickApiFormat, true));
        divider(account);
        account.addView(row(IconView.Glyph.SPARKLE, "模型", null,
                modelValue = valueText(modelName(prefs.model())), this::pickModel, true));
        divider(account);
        account.addView(row(IconView.Glyph.SHIELD, "连接测试", "校验 Key 并读取可用模型",
                null, this::testConnection, true));
        list.addView(account);

        addSection("对话");
        LinearLayout chat = card();
        thinkSwitch = switchRow(chat, IconView.Glyph.ATOM, "深度思考", "回答前先推理，更准确但更慢",
                prefs.thinking(), value -> prefs.setThinking(value));
        divider(chat);
        searchSwitch = switchRow(chat, IconView.Glyph.GLOBE, "智能搜索", "边想边搜，自动引用网页来源",
                prefs.search(), value -> prefs.setSearch(value));
        divider(chat);
        switchRow(chat, IconView.Glyph.BOOK, "显示思考过程", "展开查看模型的推理摘要",
                prefs.showReasoning(), value -> prefs.setShowReasoning(value));
        divider(chat);
        titleSwitch = switchRow(chat, IconView.Glyph.EDIT, "自动生成标题", "首轮回答后为对话生成简短标题",
                prefs.autoTitle(), value -> prefs.setAutoTitle(value));
        divider(chat);
        safetySwitch = switchRow(chat, IconView.Glyph.SHIELD, "内容安全", "开启 DeepSeek 基础风险审核",
                prefs.safetyCheck(), value -> prefs.setSafetyCheck(value));
        list.addView(chat);

        addSection("应用");
        LinearLayout app = card();
        app.addView(row(IconView.Glyph.GLOBE, "语言", "界面与回答语言", valueText("简体中文"), this::showLanguage, true));
        divider(app);
        app.addView(row(IconView.Glyph.SUN, "外观", "跟随系统或手动选择",
                themeValue = valueText(themeName(prefs.themeMode())), this::pickTheme, true));
        divider(app);
        app.addView(row(IconView.Glyph.FONT, "字体大小", "调整聊天文字大小",
                fontValue = valueText(fontName(prefs.fontLevel())), this::pickFont, true));
        divider(app);
        app.addView(row(IconView.Glyph.SPARKLE, "个性化", "自定义助手的回答风格与要求",
                promptValue = valueText(promptSummary()), this::editPrompt, true));
        list.addView(app);

        addSection("语音");
        LinearLayout voice = card();
        voice.addView(row(IconView.Glyph.SPEAKER, "朗读音色", "使用系统文字转语音服务",
                valueText("系统"), this::showVoiceInfo, true));
        list.addView(voice);

        addSection("数据");
        LinearLayout data = card();
        data.addView(row(IconView.Glyph.CLOCK, "用量统计", "累计 tokens、费用与缓存命中率", null,
                () -> startActivity(new Intent(this, UsageStatsActivity.class)), true));
        divider(data);
        data.addView(row(IconView.Glyph.FILE, "导入对话", "从 DeepSeek 导出的 JSON / Markdown / ZIP",
                null, this::pickImportFile, true));
        divider(data);
        trashValue = valueText(trashSummary());
        data.addView(row(IconView.Glyph.TRASH, "回收站", "删除的对话保留 " + Store.TRASH_KEEP_DAYS + " 天",
                trashValue, this::openTrash, true));
        divider(data);
        data.addView(row(IconView.Glyph.DOWNLOAD, "导出全部对话", "导出为 Markdown 文件",
                null, this::exportAll, true));
        divider(data);
        data.addView(row(IconView.Glyph.TRASH, "清空全部对话", "此操作无法撤销",
                null, this::clearAll, true, true));
        list.addView(data);

        addSection("关于");
        LinearLayout about = card();
        about.addView(row(IconView.Glyph.INFO, "版本", null, valueText("2.1.0 (2)"), null, false));
        divider(about);
        about.addView(row(IconView.Glyph.BOOK, "使用说明", null, null, this::showHelp, true));
        divider(about);
        about.addView(row(IconView.Glyph.SHIELD, "隐私说明", null, null, this::showPrivacy, true));
        divider(about);
        about.addView(row(IconView.Glyph.LINK, "开放平台服务协议", null, null, this::openTerms, true));
        list.addView(about);

        TextView note = Ui.text(this,
                "本应用由个人开发，使用 DeepSeek 开放平台 API，与 DeepSeek 官方 App 无隶属关系。\nAPI Key 与会话数据仅保存在本机。",
                11.5f, p.text3, false);
        note.setGravity(Gravity.CENTER);
        note.setLineSpacing(Ui.dp(this, 4), 1.2f);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        nlp.topMargin = Ui.dp(this, 26);
        list.addView(note, nlp);
    }

    private void addSection(String name) {
        TextView label = Ui.text(this, name, 12, p.text3, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 4);
        lp.topMargin = Ui.dp(this, 22);
        lp.bottomMargin = Ui.dp(this, 8);
        list.addView(label, lp);
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.bg(p.surface, 16, this));
        card.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
        return card;
    }

    private void divider(LinearLayout card) {
        View v = new View(this);
        v.setBackgroundColor(p.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.6f)));
        lp.leftMargin = Ui.dp(this, 52);
        card.addView(v, lp);
    }

    private TextView valueText(String value) {
        TextView v = Ui.text(this, value, 13, p.text3, false);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(Ui.dp(this, 132));
        v.setGravity(Gravity.END);
        return v;
    }

    private View row(IconView.Glyph glyph, String title, String subtitle, TextView value,
                     Runnable click, boolean chevron) {
        return row(glyph, title, subtitle, value, click, chevron, false);
    }

    private View row(IconView.Glyph glyph, String title, String subtitle, TextView value,
                     Runnable click, boolean chevron, boolean danger) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 56));
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        row.setBackground(Ui.rippleBg(this, 0x00000000, 12, Ui.alpha(p.text, 0.05f)));
        if (click != null) row.setOnClickListener(v -> click.run());
        else row.setClickable(false);

        IconView icon = new IconView(this).glyph(glyph).color(danger ? p.danger : p.text2);
        row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(this, 21), Ui.dp(this, 21)));

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = Ui.dp(this, 14);
        row.addView(text, tlp);
        text.addView(Ui.text(this, title, 15, danger ? p.danger : p.text, false));
        if (!TextUtils.isEmpty(subtitle)) {
            TextView sub = Ui.text(this, subtitle, 11.5f, p.text3, false);
            sub.setPadding(0, Ui.dp(this, 3), 0, 0);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(sub);
        }
        if (value != null) {
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            vlp.leftMargin = Ui.dp(this, 8);
            row.addView(value, vlp);
        }
        if (chevron) {
            IconView chev = new IconView(this).glyph(IconView.Glyph.CHEVRON_RIGHT).color(p.text3);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(Ui.dp(this, 15), Ui.dp(this, 15));
            clp.leftMargin = Ui.dp(this, 6);
            row.addView(chev, clp);
        }
        return row;
    }

    private Switch switchRow(LinearLayout card, IconView.Glyph glyph, String title, String subtitle,
                             boolean checked, SwitchListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 60));
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        IconView icon = new IconView(this).glyph(glyph).color(p.text2);
        row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(this, 21), Ui.dp(this, 21)));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = Ui.dp(this, 14);
        row.addView(text, tlp);
        text.addView(Ui.text(this, title, 15, p.text, false));
        TextView sub = Ui.text(this, subtitle, 11.5f, p.text3, false);
        sub.setPadding(0, Ui.dp(this, 3), 0, 0);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(sub);
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        int trackOn = Ui.alpha(p.accent, 0.68f);
        int trackOff = Ui.alpha(p.text3, 0.45f);
        sw.setThumbTintList(android.content.res.ColorStateList.valueOf(checked ? p.accent : p.text3));
        sw.setTrackTintList(android.content.res.ColorStateList.valueOf(checked ? trackOn : trackOff));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            ((Switch) buttonView).setThumbTintList(android.content.res.ColorStateList.valueOf(isChecked ? p.accent : p.text3));
            ((Switch) buttonView).setTrackTintList(android.content.res.ColorStateList.valueOf(isChecked ? trackOn : trackOff));
            listener.onChanged(isChecked);
        });
        row.addView(sw, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        card.addView(row);
        return sw;
    }

    private interface SwitchListener {
        void onChanged(boolean value);
    }

    private void editApiKey() {
        Sheets.input(this, p, "API Key", "sk-...", prefs.apiKey(), false, true, value -> {
            prefs.setApiKey(value == null ? "" : value.trim());
            refreshValues();
            Ui.toast(this, "已保存 API Key");
        });
    }

    private void editBaseUrl() {
        Sheets.input(this, p, "API 地址", "https://api.deepseek.com", prefs.baseUrl(), false, false, value -> {
            String v = value == null ? "" : value.trim();
            if (v.isEmpty()) {
                prefs.setBaseUrl(Prefs.DEFAULT_BASE_URL);
            } else {
                if (!v.startsWith("http://") && !v.startsWith("https://")) {
                    Ui.toast(this, "地址需要以 http:// 或 https:// 开头");
                    return;
                }
                prefs.setBaseUrl(v);
            }
            refreshValues();
        });
    }

    private void pickApiFormat() {
        List<Sheets.Option> options = new ArrayList<>();
        options.add(new Sheets.Option("Anthropic Messages",
                "DeepSeek 原生 Messages 协议（联网搜索、自动标题、内容安全）",
                () -> setApiFormat(Prefs.FORMAT_ANTHROPIC)));
        options.add(new Sheets.Option("OpenAI 兼容",
                "通用 {base}/v1/chat/completions 接口，支持 SSE 流式",
                () -> setApiFormat(Prefs.FORMAT_OPENAI)));
        int selected = Prefs.FORMAT_OPENAI.equals(prefs.apiFormat()) ? 1 : 0;
        Sheets.showOptions(this, p, "API 格式", options, selected);
    }

    private void setApiFormat(String format) {
        prefs.setApiFormat(format);
        refreshValues();
        Ui.toast(this, "已切换为 " + apiFormatName(format) + "，请重新做连接测试");
    }

    private void pickModel() {
        List<Sheets.Option> options = new ArrayList<>();
        options.add(new Sheets.Option("DeepSeek V4.1 Flash", "快速、均衡，支持图像输入与 1M 上下文",
                () -> setModel(Prefs.MODEL_FLASH)));
        options.add(new Sheets.Option("DeepSeek V4 Pro", "更强的复杂推理与专业任务能力",
                () -> setModel(Prefs.MODEL_PRO)));
        int selected = Prefs.MODEL_PRO.equals(prefs.model()) ? 1 : 0;
        Sheets.showOptions(this, p, "选择模型", options, selected);
    }

    private void setModel(String model) {
        prefs.setModel(model);
        refreshValues();
    }

    private void pickTheme() {
        List<Sheets.Option> options = new ArrayList<>();
        options.add(new Sheets.Option("跟随系统", "根据系统深色模式自动切换",
                () -> applyTheme(ThemeManager.MODE_SYSTEM)));
        options.add(new Sheets.Option("浅色", "始终使用浅色外观",
                () -> applyTheme(ThemeManager.MODE_LIGHT)));
        options.add(new Sheets.Option("深色", "始终使用深色外观",
                () -> applyTheme(ThemeManager.MODE_DARK)));
        Sheets.showOptions(this, p, "外观", options, prefs.themeMode());
    }

    private void applyTheme(int mode) {
        prefs.setThemeMode(mode);
        recreate();
    }

    private void pickFont() {
        List<Sheets.Option> options = new ArrayList<>();
        options.add(new Sheets.Option("标准", "默认字号", () -> setFont(1)));
        options.add(new Sheets.Option("大", "聊天文字更易读", () -> setFont(2)));
        options.add(new Sheets.Option("特大", "适合长辈或视力较弱时使用", () -> setFont(3)));
        options.add(new Sheets.Option("小", "一屏显示更多内容", () -> setFont(0)));
        Sheets.showOptions(this, p, "字体大小", options, prefs.fontLevel());
    }

    private void setFont(int level) {
        prefs.setFontLevel(level);
        recreate();
    }

    private void showLanguage() {
        Sheets.alert(this, p, "语言", "当前版本界面为简体中文，助手会自动跟随你使用的语言回答。");
    }

    private void showVoiceInfo() {
        Sheets.alert(this, p, "朗读音色",
                "朗读使用手机系统自带的文字转语音（TTS）服务。\n\n"
                        + "如需更换音色，请前往系统设置 → 无障碍 → 文字转语音，安装或选择中文语音包。");
    }

    private void editPrompt() {        String hint = "例如：回答尽量简洁；多用表格；不要使用“首先、其次”…";
        Sheets.input(this, p, "个性化", hint, prefs.customSystemPrompt(), true, false, value -> {
            prefs.setCustomSystemPrompt(value == null ? "" : value.trim());
            refreshValues();
        });
    }

    private void testConnection() {
        String key = prefs.apiKey();
        if (TextUtils.isEmpty(key)) {
            Ui.toast(this, "请先填写 API Key");
            return;
        }
        Ui.toast(this, "正在测试连接…");
        ApiClient.verify(prefs.baseUrl(), key, prefs.apiFormat(), new ApiClient.VerifySink() {
            @Override
            public void onSuccess(String models) {
                runOnUiThread(() -> Sheets.alert(SettingsActivity.this, p, "连接成功",
                        "可用模型：" + (TextUtils.isEmpty(models) ? "DeepSeek" : models)));
            }

            @Override
            public void onFailure(ApiException e) {
                runOnUiThread(() -> Sheets.alert(SettingsActivity.this, p, "连接失败", e.friendly()));
            }
        });
    }

    private String trashSummary() {
        int n = Store.get(this).trashedCount();
        return n <= 0 ? "空" : n + " 个";
    }

    private void openTrash() {
        startActivity(new Intent(this, TrashActivity.class));
    }

    private void pickImportFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/json", "text/plain", "text/markdown", "text/x-markdown",
                "application/zip", "application/x-zip-compressed", "application/octet-stream",
                "text/json", "application/x-json"});
        try {
            startActivityForResult(intent, REQ_IMPORT);
        } catch (Exception e) {
            Ui.toast(this, "无法打开文件选择器");
        }
    }

    private String displayNameOf(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null) return name;
            }
        } catch (Exception ignored) {
        }
        return uri.getLastPathSegment() == null ? "" : uri.getLastPathSegment();
    }

    private void handleImport(Uri uri) {
        String name = displayNameOf(uri).toLowerCase(Locale.US);
        if (name.endsWith(".zip")) {
            List<Sheets.Option> options = new ArrayList<>();
            options.add(new Sheets.Option("最近 20 个对话", "最快，先看看效果", () -> importZip(uri, 20)));
            options.add(new Sheets.Option("最近 200 个对话", "保留最近两三个月的记录", () -> importZip(uri, 200)));
            options.add(new Sheets.Option("全部导入", "会话很多时会很慢、占用空间大", () -> importZip(uri, 0)));
            Sheets.showOptions(this, p, "导入官方导出（ZIP）", options, -1);
            return;
        }
        Ui.toast(this, "正在读取文件…");
        new Thread(() -> {
            String text = null;
            String readError = null;
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException("无法打开文件");
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 20L * 1024 * 1024) throw new java.io.IOException("文件超过 20MB");
                    out.write(buf, 0, n);
                }
                text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            } catch (Exception e) {
                readError = e.getMessage() == null ? "读取失败" : e.getMessage();
            }
            final String raw = text;
            final String err = readError;
            runOnUiThread(() -> {
                if (err != null) {
                    Sheets.confirm(this, p, "导入失败", err, "知道了", false, () -> { });
                    return;
                }
                ConversationImporter.Result result = ConversationImporter.parse(raw);
                if (result.error != null && !result.error.isEmpty()) {
                    Sheets.confirm(this, p, "导入失败", result.error, "知道了", false, () -> { });
                    return;
                }
                if (result.conversations.isEmpty()) {
                    Sheets.confirm(this, p, "导入失败", "文件里没有找到可导入的对话。", "知道了", false, () -> { });
                    return;
                }
                String msg = "识别到 " + result.conversations.size() + " 个对话、"
                        + result.messageCount + " 条消息（" + result.format + "）。导入后可随时删除，删除的会进回收站。";
                if (result.error != null && !result.error.isEmpty()) msg += "\n\n" + result.error;
                if (result.warning != null && !result.warning.isEmpty()) msg += "\n\n" + result.warning;
                Sheets.confirm(this, p, "导入对话", msg, "导入", false, () -> {
                    Store store = Store.get(this);
                    store.putAll(result.conversations);
                    Ui.toast(this, "已导入 " + result.conversations.size() + " 个对话");
                });
            });
        }).start();
    }

    private void importZip(Uri uri, int maxSessions) {
        Ui.toast(this, "正在读取导出文件…");
        new Thread(() -> {
            DeepSeekExportImporter.Result result = null;
            String failure = null;
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException("无法打开文件");
                result = DeepSeekExportImporter.parse(in, maxSessions);
            } catch (Throwable e) {
                failure = e.getMessage() == null ? "读取失败" : e.getMessage();
            }
            final DeepSeekExportImporter.Result r = result;
            final String err = failure;
            runOnUiThread(() -> {
                if (err != null) {
                    Sheets.confirm(this, p, "导入失败", err, "知道了", false, () -> { });
                    return;
                }
                if (r == null || (r.error != null && !r.error.isEmpty())) {
                    Sheets.confirm(this, p, "导入失败",
                            r == null ? "读取失败" : r.error, "知道了", false, () -> { });
                    return;
                }
                if (r.conversations.isEmpty()) {
                    Sheets.confirm(this, p, "导入失败", "这个导出里没有可导入的对话。", "知道了", false, () -> { });
                    return;
                }
                StringBuilder msg = new StringBuilder();
                msg.append("共 ").append(r.totalSessions).append(" 个会话，将导入 ")
                        .append(r.imported).append(" 个（").append(r.messageCount).append(" 条消息）。");
                msg.append("\n导入后会保留思考分段与搜索步骤。");
                if (r.warning != null && !r.warning.isEmpty()) msg.append("\n\n").append(r.warning);
                Sheets.confirm(this, p, "导入官方导出", msg.toString(), "导入", false, () -> {
                    Store store = Store.get(this);
                    store.putAll(r.conversations);
                    Ui.toast(this, "已导入 " + r.imported + " 个对话");
                });
            });
        }).start();
    }

    private void exportAll() {
        List<Conversation> all = Store.get(this).all();
        if (all.isEmpty()) {
            Ui.toast(this, "还没有可导出的对话");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/markdown");
        String name = "DeepSeek-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".md";
        intent.putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(intent, REQ_EXPORT);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_IMPORT && resultCode == Activity.RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) handleImport(uri);
            return;
        }
        if (requestCode == REQ_EXPORT && resultCode == Activity.RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri == null) return;
            try {
                Store store = Store.get(this);
                String markdown = Conversation.allAsMarkdown(store.all());
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out != null) out.write(markdown.getBytes(StandardCharsets.UTF_8));
                }
                Ui.toast(this, "已导出全部对话");
            } catch (Exception e) {
                Ui.toast(this, "导出失败：" + e.getMessage());
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (trashValue != null) trashValue.setText(trashSummary());
    }

    private void clearAll() {
        Sheets.confirm(this, p, "清空全部对话", "这会把本机保存的所有对话永久删除，且无法恢复。",
                "全部删除", true, () -> {
                    Store store = Store.get(this);
                    store.clear();
                    store.setLastOpenId("");
                    Ui.toast(this, "已清空全部对话");
                });
    }

    private void showHelp() {
        Sheets.alert(this, p, "使用说明",
                "1. 在“账户”中填入 DeepSeek 开放平台创建的 API Key。\n"
                        + "2. 首页输入问题即可开始；点击底部“深度思考”或“智能搜索”切换能力。\n"
                        + "3. 智能搜索会使用 DeepSeek 服务端联网工具，回答中会标注来源。\n"
                        + "4. 支持上传文本类文件；也可以直接粘贴网页链接让模型阅读。\n"
                        + "5. 对话与设置保存在本机，可在“数据”中导出或清空。");
    }

    private void showPrivacy() {
        Sheets.alert(this, p, "隐私说明",
                "• API Key 使用 Android 系统密钥库加密后保存在本机，不会上传到除 DeepSeek API 之外的任何服务器。\n"
                        + "• 对话内容仅保存于本机应用私有目录；发送消息时会提交给 DeepSeek API 以生成回答。\n"
                        + "• 本应用不含统计分析或广告 SDK。\n"
                        + "• 卸载应用会同时删除本机保存的对话与 API Key。");
    }

    private void openTerms() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://cdn.deepseek.com/policies/zh-CN/deepseek-open-platform-terms-of-service.html")));
        } catch (Exception e) {
            Ui.toast(this, "无法打开链接");
        }
    }

    private void refreshValues() {
        if (apiKeyValue != null) apiKeyValue.setText(maskKey(prefs.apiKey()));
        if (baseUrlValue != null) baseUrlValue.setText(hostOf(prefs.baseUrl()));
        if (apiFormatValue != null) apiFormatValue.setText(apiFormatName(prefs.apiFormat()));
        if (modelValue != null) modelValue.setText(modelName(prefs.model()));
        if (themeValue != null) themeValue.setText(themeName(prefs.themeMode()));
        if (fontValue != null) fontValue.setText(fontName(prefs.fontLevel()));
        if (promptValue != null) promptValue.setText(promptSummary());
        if (thinkSwitch != null) thinkSwitch.setChecked(prefs.thinking());
        if (searchSwitch != null) searchSwitch.setChecked(prefs.search());
        if (titleSwitch != null) titleSwitch.setChecked(prefs.autoTitle());
        if (safetySwitch != null) safetySwitch.setChecked(prefs.safetyCheck());
    }

    private String maskKey(String key) {
        if (key == null || key.isEmpty()) return "未设置";
        return "已设置";
    }

    private String modelName(String model) {
        return Prefs.MODEL_PRO.equals(model) ? "DeepSeek V4 Pro" : "DeepSeek V4.1 Flash";
    }

    private String apiFormatName(String format) {
        return Prefs.FORMAT_OPENAI.equals(format) ? "OpenAI 兼容" : "Anthropic Messages";
    }

    private String themeName(int mode) {
        if (mode == ThemeManager.MODE_LIGHT) return "浅色";
        if (mode == ThemeManager.MODE_DARK) return "深色";
        return "跟随系统";
    }

    private String fontName(int level) {
        if (level == 0) return "小";
        if (level == 2) return "大";
        if (level == 3) return "特大";
        return "标准";
    }

    private String promptSummary() {
        String s = prefs.customSystemPrompt();
        return TextUtils.isEmpty(s) ? "未设置" : "已自定义";
    }

    private static String hostOf(String url) {
        if (url == null) return "";
        String u = url.replace("https://", "").replace("http://", "");
        int slash = u.indexOf('/');
        if (slash >= 0) u = u.substring(0, slash);
        return u;
    }
}
