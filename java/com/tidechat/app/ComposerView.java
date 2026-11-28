package com.tidechat.app;

import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** DeepSeek-style composer card with model toggles and send/stop/voice button. */
public class ComposerView extends LinearLayout {
    public interface Listener {
        void onSend(String text);
        void onStop();
        void onToggleThinking(boolean on);
        void onToggleSearch(boolean on);
        void onAttach();
        void onPickModel();
        void onHeightChanged();
        /** 点击顶部的「本次会话用量」统计胶囊。 */
        void onShowSessionStats();
    }

    private final Context c;
    private final Palette p;
    private final Listener listener;
    private final EditText input;
    private final ChipView thinkChip;
    private final ChipView searchChip;
    private final TextView modelLabel;
    private final LinearLayout modelPill;
    private final TextView sessionLabel;
    private final LinearLayout sessionPill;
    private final FrameLayout actionButton;
    private final IconView actionIcon;
    private boolean streaming;
    private boolean hasAttachment;

    public ComposerView(Context context, Palette palette, Listener listener) {
        super(context);
        c = context;
        p = palette;
        this.listener = listener;
        setOrientation(VERTICAL);
        setPadding(Ui.dp(c, 8), Ui.dp(c, 4), Ui.dp(c, 8), Ui.dp(c, 12));

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(VERTICAL);
        card.setBackground(Ui.bgStroke(p.dark ? p.surface : 0xFFF8F9FF,
                p.dark ? p.divider : 0xFFE8EAF6, 0.8f, 26, c));
        card.setPadding(Ui.dp(c, 16), Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 10));
        addView(card, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout headerRow = new LinearLayout(c);
        headerRow.setOrientation(HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        // 左侧：本次会话累计用量（与模型胶囊同高，可点击打开会话用量弹层）。
        sessionPill = new LinearLayout(c);
        sessionPill.setOrientation(HORIZONTAL);
        sessionPill.setGravity(Gravity.CENTER_VERTICAL);
        sessionPill.setClickable(true);
        sessionPill.setFocusable(false);
        sessionPill.setMinimumHeight(Ui.dp(c, 24));
        sessionPill.setPadding(Ui.dp(c, 7), 0, Ui.dp(c, 5), 0);
        sessionPill.setBackground(Ui.ripple(Ui.bgStroke(0x00000000, p.divider, 0.8f, 999, c),
                Ui.alpha(p.text3, 0.10f)));
        sessionLabel = Ui.text(c, "本次 0 tokens", 11f, p.text2, false);
        sessionLabel.setSingleLine(true);
        sessionPill.addView(sessionLabel,
                new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        IconView sessionArrow = new IconView(c).glyph(IconView.Glyph.CHEVRON_RIGHT).color(p.text3);
        LinearLayout.LayoutParams sap = new LinearLayout.LayoutParams(Ui.dp(c, 9), Ui.dp(c, 9));
        sap.leftMargin = Ui.dp(c, 2);
        sessionPill.addView(sessionArrow, sap);
        sessionPill.setOnClickListener(v -> {
            if (listener != null) listener.onShowSessionStats();
        });
        headerRow.addView(sessionPill);

        headerRow.addView(new View(c), new LayoutParams(0, 1, 1));

        modelPill = new LinearLayout(c);
        modelPill.setOrientation(HORIZONTAL);
        modelPill.setGravity(Gravity.CENTER_VERTICAL);
        modelPill.setClickable(true);
        modelPill.setFocusable(false);
        modelPill.setMinimumHeight(Ui.dp(c, 24));
        modelPill.setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 6), 0);
        modelPill.setBackground(Ui.ripple(Ui.bgStroke(0x00000000, p.divider, 0.8f, 999, c),
                Ui.alpha(p.text3, 0.10f)));
        modelLabel = Ui.text(c, "V4.1 Flash", 11f, p.text2, false);
        modelLabel.setSingleLine(true);
        modelPill.addView(modelLabel, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        IconView modelArrow = new IconView(c).glyph(IconView.Glyph.CHEVRON_DOWN).color(p.text3);
        LinearLayout.LayoutParams map = new LinearLayout.LayoutParams(Ui.dp(c, 10), Ui.dp(c, 10));
        map.leftMargin = Ui.dp(c, 3);
        modelPill.addView(modelArrow, map);
        modelPill.setOnClickListener(v -> {
            if (listener != null) listener.onPickModel();
        });
        headerRow.addView(modelPill);
        LayoutParams hrp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hrp.bottomMargin = Ui.dp(c, 2);
        card.addView(headerRow, hrp);

        input = new EditText(c);
        input.setBackground(null);
        input.setHint(R.string.input_hint);
        input.setHintTextColor(p.text3);
        input.setTextColor(p.text);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Ui.textSize(c, 16));
        input.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setMinHeight(Ui.dp(c, 42));
        input.setMaxLines(6);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setPadding(0, Ui.dp(c, 2), 0, Ui.dp(c, 2));
        input.setVerticalScrollBarEnabled(false);
        input.setIncludeFontPadding(false);
        input.setLineSpacing(Ui.dp(c, 4), 1.15f);
        card.addView(input, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout controls = new LinearLayout(c);
        controls.setOrientation(HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams clp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dp(c, 8);
        card.addView(controls, clp);

        thinkChip = new ChipView(c, IconView.Glyph.ATOM, "深度思考");
        thinkChip.setOnClickListener(v -> {
            boolean on = !thinkChip.isOn();
            thinkChip.setOn(on, true);
            if (listener != null) listener.onToggleThinking(on);
        });
        controls.addView(thinkChip);

        searchChip = new ChipView(c, IconView.Glyph.GLOBE, "智能搜索");
        LayoutParams scp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        scp.leftMargin = Ui.dp(c, 8);
        searchChip.setOnClickListener(v -> {
            boolean on = !searchChip.isOn();
            searchChip.setOn(on, true);
            if (listener != null) listener.onToggleSearch(on);
        });
        controls.addView(searchChip, scp);

        View spacer = new View(c);
        controls.addView(spacer, new LayoutParams(0, 1, 1));

        IconButton attach = new IconButton(c, IconView.Glyph.PLUS_CIRCLE, 34, p.text2);
        attach.setIconSize(22);
        attach.setOnClickListener(v -> {
            if (listener != null) listener.onAttach();
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 34));
        alp.rightMargin = Ui.dp(c, 4);
        controls.addView(attach, alp);

        actionButton = new FrameLayout(c);
        actionButton.setClickable(true);
        actionButton.setFocusable(true);
        actionButton.setBackground(Ui.ripple(Ui.bg(p.accent, 999, c), Color.argb(60, 255, 255, 255)));
        actionIcon = new IconView(c).glyph(IconView.Glyph.SEND).color(p.text3);
        actionButton.addView(actionIcon, new FrameLayout.LayoutParams(Ui.dp(c, 19), Ui.dp(c, 19), Gravity.CENTER));
        controls.addView(actionButton, new LinearLayout.LayoutParams(Ui.dp(c, 38), Ui.dp(c, 38)));
        actionButton.setOnClickListener(v -> onActionButton());

        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateActionButton();
                if (listener != null) listener.onHeightChanged();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
        input.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && listener != null) listener.onHeightChanged();
        });

        updateActionButton();
    }

    private void onActionButton() {
        if (streaming) {
            if (listener != null) listener.onStop();
            return;
        }
        String text = input.getText().toString().trim();
        if (text.isEmpty() && !hasAttachment) return;
        if (listener != null) listener.onSend(text);
    }

    public void setHasAttachment(boolean value) {
        hasAttachment = value;
        updateActionButton();
    }

    public boolean hasAttachment() {
        return hasAttachment;
    }

    public void setStreaming(boolean value) {
        streaming = value;
        updateActionButton();
    }

    public boolean isStreaming() {
        return streaming;
    }

    public void updateActionButton() {
        boolean hasText = !input.getText().toString().trim().isEmpty();
        boolean canSend = hasText || hasAttachment;
        if (streaming) {
            actionIcon.glyph(IconView.Glyph.STOP).color(p.bg);
            actionButton.setBackground(Ui.ripple(Ui.bg(p.text, 999, c), Color.argb(50, 128, 128, 128)));
        } else if (canSend) {
            actionIcon.glyph(IconView.Glyph.SEND).color(0xFFFFFFFF);
            actionButton.setBackground(Ui.ripple(Ui.bg(p.accent, 999, c), Color.argb(60, 255, 255, 255)));
        } else {
            actionIcon.glyph(IconView.Glyph.SEND).color(p.text3);
            actionButton.setBackground(Ui.ripple(Ui.bg(p.surfaceAlt, 999, c), Ui.alpha(p.text3, 0.18f)));
        }
    }

    /** Shows the short model name on the composer pill ("V4.1 Flash" / "V4 Pro"). */
    public void setModelName(String name) {
        if (modelLabel != null && name != null) modelLabel.setText(name);
    }

    /**
     * 设置顶部「本次会话用量」统计胶囊的文案。
     *
     * <p>传 null / 空串时显示 "本次 0 tokens"；传入 {@link #sessionStatsText(double, long)}
     * 的结果即可（已含 "本次" 前缀时不会重复添加）。
     */
    public void setSessionStats(String text) {
        if (sessionLabel == null) return;
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) {
            sessionLabel.setText("本次 0 tokens");
        } else if (value.startsWith("本次")) {
            sessionLabel.setText(value);
        } else {
            sessionLabel.setText("本次 " + value);
        }
    }

    /** 会话统计胶囊的统一文案：金额三位小数 + tokens 紧凑格式（1.2k / 1.2M）。 */
    public static String sessionStatsText(double totalYuan, long totalTokens) {
        if (totalTokens <= 0) return "本次 0 tokens";
        return "本次 " + Pricing.money3(totalYuan) + " · " + compactTokens(totalTokens) + " tokens";
    }

    /** tokens 紧凑格式：<1000 原样，之后 1.2k / 1.2M。 */
    public static String compactTokens(long tokens) {
        long v = Math.max(0L, tokens);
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

    public void setThinking(boolean on) {
        thinkChip.setOn(on, false);
    }

    public void setSearch(boolean on) {
        searchChip.setOn(on, false);
    }

    public boolean thinkingOn() {
        return thinkChip.isOn();
    }

    public boolean searchOn() {
        return searchChip.isOn();
    }

    public String text() {
        return input.getText().toString();
    }

    public void clear() {
        input.setText("");
    }

    public void setText(String text) {
        input.setText(text);
        input.setSelection(input.getText().length());
    }

    public void focus() {
        input.requestFocus();
        Ui.showKeyboard(input);
    }

    public EditText editText() {
        return input;
    }

    private class ChipView extends LinearLayout {
        private final IconView icon;
        private final TextView label;
        private boolean on;

        ChipView(Context c, IconView.Glyph glyph, String text) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setClickable(true);
            setFocusable(false);
            setMinimumHeight(Ui.dp(c, 34));
            setPadding(Ui.dp(c, 11), 0, Ui.dp(c, 11), 0);
            icon = new IconView(c).glyph(glyph);
            label = Ui.text(c, text, 12.5f, p.text2, false);
            addView(icon, new LinearLayout.LayoutParams(Ui.dp(c, 15), Ui.dp(c, 15)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.leftMargin = Ui.dp(c, 5);
            addView(label, lp);
            setOn(true, false);
        }

        void setOn(boolean value, boolean animate) {
            on = value;
            setBackground(value
                    ? Ui.ripple(Ui.bgStroke(p.accentSoft, p.accentBorder, 0.8f, 999, c), Ui.alpha(p.accent, 0.15f))
                    : Ui.ripple(Ui.bgStroke(0x00000000, p.divider, 0.8f, 999, c), Ui.alpha(p.text3, 0.10f)));
            icon.color(value ? p.accent : p.text2);
            label.setTextColor(value ? p.accent : p.text2);
            if (animate) {
                animate().scaleX(0.96f).scaleY(0.96f).setDuration(70).withEndAction(() ->
                        animate().scaleX(1f).scaleY(1f).setDuration(90).start()).start();
            }
        }

        boolean isOn() {
            return on;
        }
    }
}
