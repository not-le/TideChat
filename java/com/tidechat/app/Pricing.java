package com.tidechat.app;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;

/**
 * Token pricing and peak/off-peak rules for the DeepSeek API.
 *
 * <p>This class is deliberately pure Java (no Android imports) so the numbers can be verified
 * on a desktop JVM.
 *
 * <p>Prices are CNY per one million tokens, checked 2026-11-29 against public reports and used
 * only for the on-device estimate shown in {@link UsageSheet}; the open-platform bill is
 * authoritative.
 *
 * <pre>
 * model               cache hit   cache miss   output     (peak / off-peak)
 * deepseek-flash      0.04        2.0          8.0        peak
 * deepseek-v4-pro     0.18        9.0          27.0       peak
 * </pre>
 *
 * <p>Off-peak prices are exactly half of the peak prices. Unknown model names are billed as
 * flash, which is the cheapest tier, so the estimate never overstates the cost of an unknown
 * model by an unreasonable factor.
 */
public final class Pricing {
    /** One million tokens: the unit every published price uses. */
    public static final double PER_MILLION = 1_000_000d;

    /** Unit prices for one model at one tariff (元 / 百万 tokens). */
    public static final class Rates {
        public final double cacheHit;
        public final double cacheMiss;
        public final double output;

        public Rates(double cacheHit, double cacheMiss, double output) {
            this.cacheHit = cacheHit;
            this.cacheMiss = cacheMiss;
            this.output = output;
        }
    }

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final LocalTime PEAK_MORNING_START = LocalTime.of(9, 0);
    private static final LocalTime PEAK_MORNING_END = LocalTime.of(12, 0);
    private static final LocalTime PEAK_AFTERNOON_START = LocalTime.of(14, 0);
    private static final LocalTime PEAK_AFTERNOON_END = LocalTime.of(18, 0);

    private static final Rates FLASH_PEAK = new Rates(0.04, 2.0, 8.0);
    private static final Rates FLASH_IDLE = new Rates(0.02, 1.0, 4.0);
    private static final Rates PRO_PEAK = new Rates(0.18, 9.0, 27.0);
    private static final Rates PRO_IDLE = new Rates(0.09, 4.5, 13.5);

    private Pricing() {}

    /** 模型名 + 是否高峰时段 → 单价。display name 和 API 名都按同一套规则识别。 */
    public static Rates rates(String model, boolean peak) {
        if (isPro(model)) return peak ? PRO_PEAK : PRO_IDLE;
        return peak ? FLASH_PEAK : FLASH_IDLE;
    }

    /** 北京时间工作日 9:00-12:00、14:00-18:00 为高峰，其余空闲（含周末）。 */
    public static boolean isPeak(long timestampMs) {
        ZonedDateTime t = Instant.ofEpochMilli(timestampMs).atZone(BEIJING);
        DayOfWeek day = t.getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) return false;
        LocalTime time = t.toLocalTime();
        boolean morning = !time.isBefore(PEAK_MORNING_START) && time.isBefore(PEAK_MORNING_END);
        boolean afternoon = !time.isBefore(PEAK_AFTERNOON_START) && time.isBefore(PEAK_AFTERNOON_END);
        return morning || afternoon;
    }

    /** 估算总费用（元），按 timestampMs 判断峰谷价。 */
    public static double estimate(String model, long timestampMs, long cacheHitTokens,
                                  long cacheMissTokens, long outputTokens) {
        Rates r = rates(model, isPeak(timestampMs));
        long hit = Math.max(0L, cacheHitTokens);
        long miss = Math.max(0L, cacheMissTokens);
        long out = Math.max(0L, outputTokens);
        return (hit * r.cacheHit + miss * r.cacheMiss + out * r.output) / PER_MILLION;
    }

    /** 金额显示：≥1 → "¥1.2345"；≥0.01 → "¥0.0123"；>0 → "¥0.000123"；0 → "¥0"。 */
    public static String money(double yuan) {
        if (!(yuan > 0)) return "¥0";
        if (yuan >= 0.01) {
            String s = String.format(Locale.US, "%.4f", yuan);
            while (s.endsWith("0") && s.length() > 4) s = s.substring(0, s.length() - 1);
            if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
            return "¥" + s;
        }
        String s = String.format(Locale.US, "%.6f", yuan).replaceAll("0+$", "");
        // 极小但非零的金额不能截断成 "¥0."，否则看起来像 0。
        if (s.isEmpty() || s.endsWith(".")) return "¥0.000001";
        return "¥" + s;
    }

    /**
     * 三位小数金额（弹层收起态/会话胶囊）：如 "¥0.012"、"¥1.234"。
     *
     * <p>正数四舍五入后若变成 0.000，则至少显示 "¥0.001"，避免真实花费看起来是 0；
     * 恰好为 0 时显示 "¥0"。
     */
    public static String money3(double yuan) {
        if (!(yuan > 0)) return "¥0";
        String s = String.format(Locale.US, "%.3f", yuan);
        if ("0.000".equals(s)) s = "0.001";
        return "¥" + s;
    }

    /**
     * 四位小数金额（弹层展开态）：如 "¥0.0123"、"¥1.2345"。
     *
     * <p>正数四舍五入后若变成 0.0000，则至少显示 "¥0.0001"，避免真实花费看起来是 0；
     * 恰好为 0 时显示 "¥0"。
     */
    public static String money4(double yuan) {
        if (!(yuan > 0)) return "¥0";
        String s = String.format(Locale.US, "%.4f", yuan);
        if ("0.0000".equals(s)) s = "0.0001";
        return "¥" + s;
    }

    /** 每百万 tokens 单价：如 "¥2/M"、"¥0.04/M"。 */
    public static String unitPrice(double perMillion) {
        String s = String.format(Locale.US, "%.2f", perMillion);
        while (s.endsWith("0") && s.indexOf('.') >= 0) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return "¥" + s + "/M";
    }

    private static boolean isPro(String model) {
        if (model == null) return false;
        String m = model.trim().toLowerCase(Locale.US);
        return m.contains("pro");
    }
}