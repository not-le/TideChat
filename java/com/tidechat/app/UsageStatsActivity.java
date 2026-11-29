package com.tidechat.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 用量统计页：把本机所有会话的助手消息汇总成总览、近 14 天、按模型、按会话 Top 5 四块。
 *
 * <p>数据口径：{@link Store#all()} 返回的会话（回收站里的会话已由 Store 排除），
 * 只统计 {@link Message#ROLE_ASSISTANT} 且三档 token 不全为 0 的消息。
 * 费用一律用 {@link Pricing} 按消息自己的模型与 createdAt（北京时间峰谷价）估算，
 * 与 {@link UsageSheet} 的算法保持一致，实际仍以开放平台账单为准。
 *
 * <p>页面结构与设置页一致：56dp 顶栏 + 可滚动内容 + 卡片分组；纯代码构建，不新增资源文件。
 */
public class UsageStatsActivity extends BaseActivity {
    /** 近 N 天柱状图的格数（没有数据的日子也占一格）。 */
    private static final int DAYS = 14;
    /** 峰谷价按北京时间判断，与 Pricing / UsageSheet 保持一致。 */
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    /** 会话标题最多显示的字数，超出加省略号。 */
    private static final int TITLE_MAX = 18;

    private Store store;
    /** 当前默认模型，用于给空模型/未知模型计价，避免每条消息都读一次 SharedPreferences。 */
    private String defaultModel = Prefs.MODEL_FLASH;
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = Store.get(this);
        defaultModel = new Prefs(this).model();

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

        setContentView(root);
        applyInsets(column, true, true);
        rebuild();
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
        TextView title = Ui.text(this, "用量统计", 17, p.text, true);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        return bar;
    }

    // ---------------------------------------------------------------- 数据汇总

    /** 一天（或一格）的用量：输出 tokens + 估算费用。 */
    private static final class DayStat {
        String label = "";
        long output;
        double cost;
    }

    /** 一个模型的用量。 */
    private static final class ModelStat {
        String model = "";
        int count;
        long output;
        double cost;
    }

    /** 一个会话的用量（只保留进入 Top N 之前需要的最小信息）。 */
    private static final class ChatStat {
        String title = "";
        long output;
        double cost;
    }

    /** 整个页面的汇总结果：一次遍历算完，避免多次 O(n²) 扫描。 */
    private static final class Totals {
        int messageCount;
        long hit;
        long miss;
        long output;
        double cost;
        DayStat[] days = new DayStat[DAYS];
        List<ModelStat> models = new ArrayList<>();
        List<ChatStat> chats = new ArrayList<>();
    }

    /**
     * 只遍历一遍所有会话的所有消息，边算边累加：
     * 总览（hit/miss/output/cost）、近 14 天、按模型分组、按会话累计。
     */
    private Totals compute() {
        Totals t = new Totals();
        LocalDate today = LocalDate.now(BEIJING);
        for (int i = 0; i < DAYS; i++) {
            LocalDate d = today.minusDays(DAYS - 1 - i);
            DayStat ds = new DayStat();
            // 日期标签用 M/d，和需求里柱状图下方的标注一致。
            ds.label = d.getMonthValue() + "/" + d.getDayOfMonth();
            t.days[i] = ds;
        }

        Map<String, ModelStat> byModel = new HashMap<>();
        List<Conversation> all = store.all();
        for (Conversation c : all) {
            if (c == null || c.messages == null) continue;
            ChatStat chat = null;
            for (Message m : c.messages) {
                if (m == null || !Message.ROLE_ASSISTANT.equals(m.role)) continue;
                // Message.inputTokens 是「未命中的输入」，cacheCreateTokens 同样是未命中输入，
                // cacheReadTokens 是命中输入；三档全 0 的消息没有用量，跳过。
                long hit = Math.max(0L, m.cacheReadTokens);
                long miss = Math.max(0L, (long) m.inputTokens + m.cacheCreateTokens);
                long out = Math.max(0L, m.outputTokens);
                if (hit == 0L && miss == 0L && out == 0L) continue;

                // 计价模型：空模型 / 未知模型按当前默认模型的价格估算。
                String rawModel = m.model == null ? "" : m.model.trim();
                double cost = Pricing.estimate(priceModel(rawModel), m.createdAt, hit, miss, out);
                t.messageCount++;
                t.hit += hit;
                t.miss += miss;
                t.output += out;
                t.cost += cost;

                if (chat == null) {
                    chat = new ChatStat();
                    chat.title = titleOf(c);
                }
                chat.output += out;
                chat.cost += cost;

                // 近 14 天：按北京时间归日；未来时间戳（时钟偏差）或更早的日子不计入柱子。
                if (m.createdAt > 0L) {
                    LocalDate day = Instant.ofEpochMilli(m.createdAt).atZone(BEIJING).toLocalDate();
                    long age = ChronoUnit.DAYS.between(day, today);
                    if (age >= 0L && age < DAYS) {
                        DayStat ds = t.days[(int) (DAYS - 1L - age)];
                        ds.output += out;
                        ds.cost += cost;
                    }
                }

                // 按模型：显示真实的模型名（没有模型名时用默认模型），
                // 同名的 API 名与显示名归成一行。
                String label = modelLabel(TextUtils.isEmpty(rawModel) ? defaultModel : rawModel);
                ModelStat ms = byModel.get(label);
                if (ms == null) {
                    ms = new ModelStat();
                    ms.model = label;
                    byModel.put(label, ms);
                }
                ms.count++;
                ms.output += out;
                ms.cost += cost;
            }
            if (chat != null) t.chats.add(chat);
        }
        t.models = new ArrayList<>(byModel.values());
        // 按费用降序；费用相同再看输出 tokens，保证顺序稳定。
        Comparator<ModelStat> modelOrder = (a, b) -> {
            int cmp = Double.compare(b.cost, a.cost);
            return cmp != 0 ? cmp : Long.compare(b.output, a.output);
        };
        Collections.sort(t.models, modelOrder);
        Comparator<ChatStat> chatOrder = (a, b) -> {
            int cmp = Double.compare(b.cost, a.cost);
            return cmp != 0 ? cmp : Long.compare(b.output, a.output);
        };
        Collections.sort(t.chats, chatOrder);
        return t;
    }

    /**
     * 计价用的模型名：空模型回退到当前默认模型；名字里既没有 pro 也没有 flash 的未知模型，
     * 同样按当前默认模型的单价估算（Pricing.rates 本身只区分 pro / 其它两档）。
     */
    private String priceModel(String raw) {
        String model = raw == null ? "" : raw.trim();
        String fallback = TextUtils.isEmpty(defaultModel) ? Prefs.MODEL_FLASH : defaultModel;
        if (model.isEmpty()) return fallback;
        String lower = model.toLowerCase(Locale.US);
        if (lower.contains("pro") || lower.contains("flash")) return model;
        return fallback;
    }

    /** 模型显示名：API 名与界面名统一成中文名，和 UsageSheet 的措辞一致。 */
    private static String modelLabel(String model) {
        if (TextUtils.isEmpty(model)) return "未知模型";
        String lower = model.trim().toLowerCase(Locale.US);
        if (lower.contains("pro")) return "DeepSeek V4 Pro";
        if (lower.contains("flash")) return "DeepSeek V4.1 Flash";
        return model.trim();
    }

    /** 会话标题：没有标题时沿用聊天页的兜底规则（取第一条用户消息）。 */
    private static String titleOf(Conversation c) {
        String title = c.title == null ? "" : c.title.trim();
        if (title.isEmpty() || !c.hasTitle()) {
            String fallback = Store.fallbackTitle(c);
            if (!fallback.isEmpty()) title = fallback;
        }
        if (title.isEmpty()) title = "新对话";
        return title;
    }

    // ---------------------------------------------------------------- 页面构建

    private void rebuild() {
        list.removeAllViews();
        Totals t = compute();
        if (t.messageCount == 0) {
            addEmptyState();
            addFooter();
            return;
        }
        addOverview(t);
        addChart(t);
        addModels(t);
        addChats(t);
        addFooter();
    }

    /** 总览卡：2×2 网格，四个数字。 */
    private void addOverview(Totals t) {
        addSection("总览");
        long input = t.hit + t.miss;
        String rate = input <= 0L ? "—" : String.format(Locale.US, "%.1f%%", t.hit * 100d / input);

        LinearLayout card = card();
        LinearLayout top = Ui.row(this);
        top.addView(statCell("累计输出 tokens", compact(t.output), p.text), Ui.lp(0, LayoutParams.WRAP_CONTENT, 1));
        top.addView(gridDivider());
        top.addView(statCell("累计输入 tokens", compact(input), p.text), Ui.lp(0, LayoutParams.WRAP_CONTENT, 1));
        card.addView(top);
        card.addView(innerDivider());

        LinearLayout bottom = Ui.row(this);
        bottom.addView(statCell("累计估算费用", Pricing.money3(t.cost), p.accent),
                Ui.lp(0, LayoutParams.WRAP_CONTENT, 1));
        bottom.addView(gridDivider());
        bottom.addView(statCell("缓存命中率", rate, p.text), Ui.lp(0, LayoutParams.WRAP_CONTENT, 1));
        card.addView(bottom);
        list.addView(card);
    }

    /** 近 14 天：手绘柱状图，柱子高度按当天输出 tokens 比例。 */
    private void addChart(Totals t) {
        addSection("近 14 天");
        LinearLayout card = card();
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 10));

        long sum = 0L;
        for (DayStat d : t.days) sum += d.output;
        LinearLayout caption = Ui.row(this);
        caption.addView(Ui.label(this, "每日输出 tokens", 11.5f, p.text3),
                Ui.lp(0, LayoutParams.WRAP_CONTENT, 1));
        caption.addView(Ui.label(this, "14 天合计 " + compact(sum), 11.5f, p.text3));
        card.addView(caption);

        BarChart chart = new BarChart(this, p, t.days);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(this, 168));
        clp.topMargin = Ui.dp(this, 8);
        card.addView(chart, clp);
        list.addView(card);
    }

    /** 按模型：每行「模型名 / 消息数 · 输出 tokens / 估算费用」。 */
    private void addModels(Totals t) {
        addSection("按模型");
        LinearLayout card = card();
        card.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
        for (int i = 0; i < t.models.size(); i++) {
            if (i > 0) card.addView(rowDivider());
            card.addView(modelRow(t.models.get(i)));
        }
        list.addView(card);
    }

    /** 按会话 Top 5：按费用降序，标题最多 18 字。 */
    private void addChats(Totals t) {
        addSection("按会话 Top 5");
        LinearLayout card = card();
        card.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
        int n = Math.min(5, t.chats.size());
        for (int i = 0; i < n; i++) {
            if (i > 0) card.addView(rowDivider());
            card.addView(chatRow(t.chats.get(i)));
        }
        list.addView(card);
    }

    /** 没有可统计的用量时的空状态。 */
    private void addEmptyState() {
        TextView empty = Ui.text(this, "还没有可统计的用量", 14, p.text3, false);
        empty.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 90);
        list.addView(empty, lp);
    }

    /** 底部两行小字：费用免责说明 + 统计口径。 */
    private void addFooter() {
        TextView fee = footerText("费用按官方峰谷价估算，实际以开放平台账单为准");
        LinearLayout.LayoutParams feeLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT);
        feeLp.topMargin = Ui.dp(this, 24);
        list.addView(fee, feeLp);

        TextView scope = footerText("统计本机所有会话的助手消息，已删除到回收站的会话不计入。");
        LinearLayout.LayoutParams scopeLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT);
        scopeLp.topMargin = Ui.dp(this, 8);
        list.addView(scope, scopeLp);
    }

    // ---------------------------------------------------------------- 小部件

    private void addSection(String name) {
        TextView label = Ui.text(this, name, 12, p.text3, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 4);
        lp.topMargin = Ui.dp(this, 22);
        lp.bottomMargin = Ui.dp(this, 8);
        list.addView(label, lp);
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.bg(p.surface, 16, this));
        return card;
    }

    /** 总览格：大数字在上、说明在下。 */
    private LinearLayout statCell(String label, String value, int valueColor) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(Ui.dp(this, 16), Ui.dp(this, 15), Ui.dp(this, 12), Ui.dp(this, 15));

        TextView v = Ui.text(this, value, 20, valueColor, true);
        v.setSingleLine(true);
        cell.addView(v);

        TextView l = Ui.label(this, label, 11.5f, p.text3);
        l.setPadding(0, Ui.dp(this, 6), 0, 0);
        cell.addView(l);
        return cell;
    }

    /** 2×2 网格中间竖线：固定 34dp 高，靠行的 CENTER_VERTICAL 垂直居中。 */
    private View gridDivider() {
        View v = new View(this);
        v.setBackgroundColor(p.divider);
        v.setLayoutParams(new LinearLayout.LayoutParams(Math.max(1, Ui.dp(this, 0.6f)), Ui.dp(this, 34)));
        return v;
    }

    /** 卡片内的横向分隔线，左右留出内容边距。 */
    private View innerDivider() {
        View v = new View(this);
        v.setBackgroundColor(p.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 0.6f)));
        lp.leftMargin = Ui.dp(this, 16);
        lp.rightMargin = Ui.dp(this, 16);
        v.setLayoutParams(lp);
        return v;
    }

    /** 列表行之间的分隔线。 */
    private View rowDivider() {
        View v = new View(this);
        v.setBackgroundColor(p.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 0.6f)));
        lp.leftMargin = Ui.dp(this, 14);
        lp.rightMargin = Ui.dp(this, 14);
        v.setLayoutParams(lp);
        return v;
    }

    private View modelRow(ModelStat stat) {
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 11), Ui.dp(this, 16), Ui.dp(this, 11));

        LinearLayout left = Ui.column(this);
        TextView name = Ui.text(this, stat.model, 14, p.text, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(name);
        TextView meta = Ui.label(this, stat.count + " 条消息 · 输出 " + compact(stat.output), 11.5f, p.text3);
        meta.setPadding(0, Ui.dp(this, 3), 0, 0);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(meta);
        row.addView(left, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1));

        TextView fee = Ui.text(this, Pricing.money3(stat.cost), 13.5f, p.text, true);
        fee.setGravity(Gravity.END);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT);
        flp.leftMargin = Ui.dp(this, 10);
        row.addView(fee, flp);
        return row;
    }

    private View chatRow(ChatStat stat) {
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 11), Ui.dp(this, 16), Ui.dp(this, 11));

        TextView name = Ui.text(this, truncate(stat.title, TITLE_MAX), 14, p.text, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1));

        LinearLayout right = Ui.column(this);
        right.setGravity(Gravity.END);
        TextView fee = Ui.text(this, Pricing.money3(stat.cost), 13.5f, p.text, true);
        fee.setGravity(Gravity.END);
        right.addView(fee);
        TextView meta = Ui.label(this, "输出 " + compact(stat.output), 11.5f, p.text3);
        meta.setPadding(0, Ui.dp(this, 3), 0, 0);
        meta.setGravity(Gravity.END);
        right.addView(meta);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = Ui.dp(this, 10);
        row.addView(right, rlp);
        return row;
    }

    private TextView footerText(String text) {
        TextView v = Ui.text(this, text, 11, p.text3, false);
        v.setGravity(Gravity.CENTER);
        v.setLineSpacing(Ui.dp(this, 3), 1.2f);
        return v;
    }

    // ---------------------------------------------------------------- 格式化

    /** 会话标题超长截断：最多 max 字，超出补省略号。 */
    private static String truncate(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        if (t.codePointCount(0, t.length()) <= max) return t;
        return t.substring(0, t.offsetByCodePoints(0, max)) + "…";
    }

    /** 紧凑 token 数：<1000 原样，之后 1.2k / 1.2M。 */
    private static String compact(long n) {
        long v = Math.max(0L, n);
        if (v < 1000L) return Long.toString(v);
        if (v < 1_000_000L) return trimZeros(String.format(Locale.US, "%.1f", v / 1000d)) + "k";
        return trimZeros(String.format(Locale.US, "%.1f", v / 1_000_000d)) + "M";
    }

    private static String trimZeros(String s) {
        if (s.indexOf('.') < 0) return s;
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '0') end--;
        if (end > 0 && s.charAt(end - 1) == '.') end--;
        return s.substring(0, end);
    }

    // ---------------------------------------------------------------- 柱状图

    /**
     * 近 14 天输出 tokens 柱状图，全部用 Canvas 画，不依赖第三方库。
     *
     * <p>每格上方标当天估算费用（相邻两格错开一行，避免窄屏文字互相压住），
     * 下方标日期 M/d；没有数据的日子不画柱子，但保留这一格的位置和日期。
     */
    private static final class BarChart extends View {
        private final Palette palette;
        private final DayStat[] days;
        private final String[] costLabels;
        private final long maxOutput;
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        BarChart(Context c, Palette palette, DayStat[] days) {
            super(c);
            this.palette = palette;
            this.days = days;
            this.costLabels = new String[days.length];
            long max = 1L;
            for (int i = 0; i < days.length; i++) {
                costLabels[i] = days[i].cost > 0d ? Pricing.money3(days[i].cost) : "";
                max = Math.max(max, days[i].output);
            }
            this.maxOutput = max;

            textPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            textPaint.setTextAlign(Paint.Align.CENTER);
            basePaint.setStyle(Paint.Style.STROKE);
            basePaint.setStrokeWidth(Math.max(1f, Ui.dp(c, 0.6f)));
            basePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Context c = getContext();
            int n = days == null ? 0 : days.length;
            float w = getWidth();
            float h = getHeight();
            if (n == 0 || w <= 0f || h <= 0f) return;

            float slot = w / n;
            float top = Ui.dp(c, 34);
            float baseline = h - Ui.dp(c, 15);
            // 高度实在太矮时只画基线，避免出现负高度。
            if (baseline - top < Ui.dp(c, 8)) {
                basePaint.setColor(palette.divider);
                canvas.drawLine(0, h - 1f, w, h - 1f, basePaint);
                return;
            }

            basePaint.setColor(palette.divider);
            canvas.drawLine(0, baseline, w, baseline, basePaint);

            float barW = Math.min(Ui.dp(c, 13), slot * 0.52f);
            float radius = barW / 2f;
            for (int i = 0; i < n; i++) {
                DayStat d = days[i];
                float cx = slot * i + slot / 2f;

                // 柱子：高度 = 当天输出 / 14 天最大值；没有数据的日子高度为 0，
                // 不画柱子但保留这一格和下面的日期，视觉上仍占位。
                if (d.output > 0L) {
                    float ratio = d.output / (float) maxOutput;
                    float barH = Math.max(Ui.dp(c, 4), (baseline - top) * ratio);
                    rect.set(cx - barW / 2f, baseline - barH, cx + barW / 2f, baseline);
                    if (i == n - 1) {
                        // 今天用实色强调，其它日子同一主色降一点透明度。
                        barPaint.setColor(palette.accent);
                    } else {
                        barPaint.setColor(Ui.alpha(palette.accent, palette.dark ? 0.72f : 0.62f));
                    }
                    canvas.drawRoundRect(rect, radius, radius, barPaint);
                }

                // 柱顶费用：奇偶两行错开，字号同时按格宽收窄，避免压字。
                String cost = costLabels[i];
                if (cost != null && !cost.isEmpty()) {
                    textPaint.setColor(palette.text3);
                    textPaint.setTextSize(Math.min(Ui.sp(c, Ui.textSize(c, 9.5f)), slot * 0.55f));
                    float ty = Ui.dp(c, 11) + (i % 2 == 1 ? Ui.dp(c, 12) : 0f);
                    canvas.drawText(cost, cx, ty, textPaint);
                }

                // 日期 M/d：今天稍亮一些。
                textPaint.setColor(i == n - 1 ? palette.text2 : palette.text3);
                textPaint.setTextSize(Math.min(Ui.sp(c, Ui.textSize(c, 8.5f)), slot * 0.38f));
                canvas.drawText(d.label, cx, h - Ui.dp(c, 3), textPaint);
            }
        }
    }
}