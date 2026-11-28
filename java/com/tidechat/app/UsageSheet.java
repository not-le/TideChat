package com.tidechat.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Bottom sheet that shows token usage and the estimated cost of one assistant turn,
 * or of the whole conversation ({@link #showSession}).
 *
 * <p>Built entirely in code to stay consistent with the app's other sheets
 * ({@link Sheets#sheetBody}) and to avoid extra layout resources. All numbers come from
 * {@link Pricing}; the open-platform bill stays authoritative.
 *
 * <p>Amounts are three decimals by default; the "展开" text button switches the sheet to four
 * decimals and reveals the per-tier unit prices and calculation formulas.
 */
public final class UsageSheet {
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US);

    private UsageSheet() {}

    /**
     * 单轮用量弹层。
     *
     * @param model       模型显示名（如 "DeepSeek V4.1 Flash"）或 API 名（如 "deepseek-flash"）
     * @param cacheHit    缓存命中输入 tokens
     * @param cacheMiss   未命中输入 tokens
     * @param output      输出 tokens
     * @param timestampMs 该轮请求时间（用于判断峰谷价）
     * @param balanceText 余额文本，可传 null（如 "余额 ¥12.34"）
     */
    public static void show(Context c, Palette p, String model, long cacheHit, long cacheMiss,
                            long output, long timestampMs, String balanceText) {
        if (c == null || p == null) return;

        long hit = Math.max(0L, cacheHit);
        long miss = Math.max(0L, cacheMiss);
        long out = Math.max(0L, output);
        boolean peak = Pricing.isPeak(timestampMs);
        Pricing.Rates rates = Pricing.rates(model, peak);
        double cost = Pricing.estimate(model, timestampMs, hit, miss, out);
        String sub = modelLabel(model) + " · " + whenText(timestampMs) + " · "
                + (peak ? "高峰价" : "空闲价");

        Dialog dialog = newDialog(c);
        LinearLayout card = newCard(c, p);
        fillBody(c, p, dialog, card, "本轮用量", sub, rates, hit, miss, out, cost,
                -1, "估算", "按官方峰谷价估算，实际以开放平台账单为准", balanceText);
        present(c, dialog, card);
    }

    /**
     * 会话级用量弹层：本次会话的消息条数、三档 tokens 合计、缓存命中率与预估总花费。
     *
     * @param cacheHit     会话内缓存命中输入 tokens（各轮合计）
     * @param cacheMiss    会话内未命中输入 tokens（各轮合计）
     * @param output       会话内输出 tokens（各轮合计）
     * @param timestampMs  会话最近一轮时间（用于判断峰谷价标签）
     * @param balanceText  余额文本，可传 null
     * @param messageCount 会话内参与统计的助手消息条数
     * @param totalYuan    会话预估总花费（元），由调用方按各轮峰谷价合计
     */
    public static void showSession(Context c, Palette p, String model, long cacheHit, long cacheMiss,
                                   long output, long timestampMs, String balanceText,
                                   int messageCount, double totalYuan) {
        if (c == null || p == null) return;

        long hit = Math.max(0L, cacheHit);
        long miss = Math.max(0L, cacheMiss);
        long out = Math.max(0L, output);
        int count = Math.max(0, messageCount);
        double total = Math.max(0d, totalYuan);
        boolean peak = Pricing.isPeak(timestampMs);
        Pricing.Rates rates = Pricing.rates(model, peak);
        String sub = modelLabel(model) + " · 共 " + count + " 条消息 · " + whenText(timestampMs)
                + " · " + (peak ? "高峰价" : "空闲价");

        Dialog dialog = newDialog(c);
        LinearLayout card = newCard(c, p);
        fillBody(c, p, dialog, card, "本次会话总用量", sub, rates, hit, miss, out, total,
                count, "预估总花费", "按官方峰谷价估算的会话合计，实际以开放平台账单为准", balanceText);
        present(c, dialog, card);
    }

    private static Dialog newDialog(Context c) {
        Dialog dialog = new Dialog(c);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        return dialog;
    }

    /** 弹层卡片外壳：圆角背景 + 顶部拖动条。 */
    private static LinearLayout newCard(Context c, Palette p) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.bg(p.surface, 22, c));
        card.setPadding(Ui.dp(c, 20), Ui.dp(c, 10), Ui.dp(c, 20), Ui.dp(c, 24));

        // 顶部拖动条，和 Sheets.sheetBody 的底部弹层一致。
        View handle = new View(c);
        handle.setBackground(Ui.bg(p.text3, 2, c));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = Ui.dp(c, 10);
        card.addView(handle, handleLp);
        return card;
    }

    /**
     * 填充弹层正文：标题、副标题、三档明细、合计、费用（含展开/收起）与可选余额。
     *
     * @param messageCount 为负表示单轮弹层（不显示"消息条数"一行）
     */
    private static void fillBody(Context c, Palette p, Dialog dialog, LinearLayout card,
                                 String title, String subtitle, Pricing.Rates rates,
                                 long hit, long miss, long out, double totalYuan,
                                 int messageCount, String feeLabel, String feeNote,
                                 String balanceText) {
        long input = hit + miss;
        long total = input + out;

        // 标题 + 关闭
        LinearLayout titleRow = Ui.row(c);
        titleRow.addView(Ui.text(c, title, 17, p.text, true),
                Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        IconView close = new IconView(c).glyph(IconView.Glyph.CLOSE).color(p.text3);
        close.setOnClickListener(v -> dialog.dismiss());
        titleRow.addView(close, new LinearLayout.LayoutParams(Ui.dp(c, 30), Ui.dp(c, 30)));
        card.addView(titleRow);

        // 副标题：模型 · 时间/条数 · 高峰或空闲价
        TextView sub = Ui.text(c, subtitle, 12, p.text3, false);
        sub.setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 12));
        card.addView(sub);

        // 明细表头，展开时才显示单价口径。
        LinearLayout caption = Ui.row(c);
        caption.setPadding(0, 0, 0, Ui.dp(c, 6));
        caption.addView(Ui.text(c, "明细", 11, p.text3, false),
                Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        final TextView priceCaption = Ui.text(c, "单价 · 元/百万 tokens", 11, p.text3, false);
        caption.addView(priceCaption);
        card.addView(caption);

        // 三行明细：完整 token 数；展开后追加单价与计算式。
        final LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.bg(p.surfaceAlt, 14, c));
        box.setPadding(Ui.dp(c, 12), Ui.dp(c, 3), Ui.dp(c, 12), Ui.dp(c, 3));
        card.addView(box);

        // 合计：消息条数（会话）、总 tokens、缓存命中率（分母为输入总量）。
        LinearLayout totals = new LinearLayout(c);
        totals.setOrientation(LinearLayout.VERTICAL);
        totals.setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 2));
        if (messageCount >= 0) {
            totals.addView(statRow(c, p, "消息条数", Integer.toString(messageCount)));
        }
        totals.addView(statRow(c, p, "总 tokens", formatTokens(total)));
        totals.addView(statRow(c, p, "缓存命中率",
                input <= 0 ? "—" : String.format(Locale.US, "%.1f%%", hit * 100d / input)));
        card.addView(totals);

        // 费用：估算金额 + 展开/收起 + 免责说明。
        LinearLayout fee = new LinearLayout(c);
        fee.setOrientation(LinearLayout.VERTICAL);
        fee.setBackground(Ui.bg(p.accentSoft, 14, c));
        fee.setPadding(Ui.dp(c, 14), Ui.dp(c, 11), Ui.dp(c, 14), Ui.dp(c, 11));
        LinearLayout feeRow = Ui.row(c);
        feeRow.addView(Ui.text(c, feeLabel, 12.5f, p.text2, false),
                Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        final TextView amount = Ui.text(c, Pricing.money3(totalYuan), 19, p.accent, true);
        feeRow.addView(amount);
        final TextView toggle = Ui.text(c, "展开", 11.5f, p.accent, true);
        toggle.setPadding(Ui.dp(c, 8), Ui.dp(c, 4), Ui.dp(c, 2), Ui.dp(c, 4));
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        toggleLp.leftMargin = Ui.dp(c, 10);
        feeRow.addView(toggle, toggleLp);
        fee.addView(feeRow);

        TextView note = Ui.text(c, feeNote, 11, p.text3, false);
        note.setPadding(0, Ui.dp(c, 5), 0, 0);
        fee.addView(note);

        LinearLayout.LayoutParams feeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        feeLp.topMargin = Ui.dp(c, 12);
        card.addView(fee, feeLp);

        // 收起：3 位小数，明细只留 tokens；展开：4 位小数 + 单价与计算式。
        final boolean[] expanded = {false};
        final Runnable refresh = () -> {
            boolean open = expanded[0];
            box.removeAllViews();
            box.addView(detailRow(c, p, "输入 · 缓存命中", hit, rates.cacheHit, open));
            box.addView(detailRow(c, p, "输入 · 未命中", miss, rates.cacheMiss, open));
            box.addView(detailRow(c, p, "输出", out, rates.output, open));
            priceCaption.setVisibility(open ? View.VISIBLE : View.GONE);
            amount.setText(open ? Pricing.money4(totalYuan) : Pricing.money3(totalYuan));
            toggle.setText(open ? "收起" : "展开");
        };
        toggle.setOnClickListener(v -> {
            expanded[0] = !expanded[0];
            refresh.run();
        });
        refresh.run();

        // 余额（可选）。
        if (!TextUtils.isEmpty(balanceText)) {
            TextView balance = Ui.text(c, balanceText, 12, p.text2, false);
            balance.setPadding(0, Ui.dp(c, 14), 0, 0);
            card.addView(balance);
        }
    }

    /** 底部弹层：宽度占满减边距，点击外部关闭，带下滑入场动画。 */
    private static void present(Context c, Dialog dialog, LinearLayout card) {
        ScrollView scroll = new ScrollView(c);
        scroll.setFillViewport(false);
        scroll.addView(card, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout wrap = new FrameLayout(c);
        int bottom = Ui.dp(c, 8);
        if (Build.VERSION.SDK_INT >= 30 && c instanceof Activity) {
            WindowInsets insets = ((Activity) c).getWindow().getDecorView().getRootWindowInsets();
            if (insets != null) bottom += insets.getInsets(WindowInsets.Type.systemBars()).bottom;
        }
        wrap.setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 8), bottom);
        wrap.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(wrap);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.35f);
        }
        dialog.show();

        card.setTranslationY(Ui.dp(c, 40));
        card.setAlpha(0f);
        card.animate().translationY(0).alpha(1f).setDuration(200).start();
    }

    /** 一行明细：标签 + 完整 token 数，展开时追加 "× ¥2/M" 计算式。 */
    private static LinearLayout detailRow(Context c, Palette p, String label, long tokens,
                                          double unitPrice, boolean expanded) {
        LinearLayout row = Ui.row(c);
        row.setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 8));

        TextView name = Ui.text(c, label, 13, p.text2, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        TextView count = Ui.text(c, formatDetail(tokens), 13, p.text, true);
        count.setGravity(Gravity.END);
        row.addView(count);

        if (expanded) {
            TextView formula = Ui.text(c, " × " + Pricing.unitPrice(unitPrice), 11.5f, p.text3, false);
            LinearLayout.LayoutParams formulaLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            formulaLp.leftMargin = Ui.dp(c, 4);
            row.addView(formula, formulaLp);
        }
        return row;
    }

    /** 一行合计：标签左、数值右。 */
    private static LinearLayout statRow(Context c, Palette p, String label, String value) {
        LinearLayout row = Ui.row(c);
        row.setPadding(0, Ui.dp(c, 3), 0, Ui.dp(c, 3));
        row.addView(Ui.text(c, label, 12.5f, p.text2, false),
                Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Ui.text(c, value, 12.5f, p.text, true));
        return row;
    }

    /** 明细行用完整数字，带千分位：12,345。 */
    private static String formatDetail(long tokens) {
        return String.format(Locale.US, "%,d", Math.max(0L, tokens));
    }

    /** 合计用紧凑写法：<1k 原样，之后 1.2k / 1.2M。 */
    private static String formatTokens(long tokens) {
        long v = Math.max(0L, tokens);
        if (v < 1000L) return Long.toString(v);
        if (v < 1_000_000L) return trimZeros(String.format(Locale.US, "%.1f", v / 1000d)) + "k";
        return trimZeros(String.format(Locale.US, "%.1f", v / 1_000_000d)) + "M";
    }

    private static String whenText(long timestampMs) {
        return TIME_FORMAT.format(Instant.ofEpochMilli(timestampMs).atZone(BEIJING));
    }

    /** display name 和 API 名都能显示成统一的中文模型名。 */
    private static String modelLabel(String model) {
        if (TextUtils.isEmpty(model)) return "DeepSeek V4.1 Flash";
        String m = model.trim().toLowerCase(Locale.US);
        if (m.contains("pro")) return "DeepSeek V4 Pro";
        if (m.contains("flash")) return "DeepSeek V4.1 Flash";
        return model.trim();
    }

    private static String trimZeros(String s) {
        if (s.indexOf('.') < 0) return s;
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '0') end--;
        if (end > 0 && s.charAt(end - 1) == '.') end--;
        return s.substring(0, end);
    }
}