package com.tidechat.app;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** Programmatic bottom sheets and dialogs that follow the app palette. */
public final class Sheets {
    public interface InputCallback {
        void onInput(String value);
    }

    public interface ConfirmCallback {
        void onConfirm();
    }

    public static class Action {
        public final IconView.Glyph glyph;
        public final String title;
        public final String subtitle;
        public final boolean danger;
        public final Runnable run;

        public Action(IconView.Glyph glyph, String title, String subtitle, boolean danger, Runnable run) {
            this.glyph = glyph;
            this.title = title;
            this.subtitle = subtitle;
            this.danger = danger;
            this.run = run;
        }
    }

    public static class Option {
        public final String title;
        public final String subtitle;
        public final Runnable run;

        public Option(String title, String subtitle, Runnable run) {
            this.title = title;
            this.subtitle = subtitle;
            this.run = run;
        }
    }

    private Sheets() {}

    public static Dialog showActions(Activity a, Palette p, List<Action> actions) {
        LinearLayout content = sheetBody(a, p);
        final Dialog[] holder = new Dialog[1];
        for (Action action : actions) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(a, 8), Ui.dp(a, 11), Ui.dp(a, 8), Ui.dp(a, 11));
            row.setBackground(Ui.rippleBg(a, 0x00000000, 10, Ui.alpha(p.text, 0.06f)));
            IconView icon = new IconView(a).glyph(action.glyph).color(action.danger ? p.danger : p.text2);
            row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(a, 20), Ui.dp(a, 20)));
            LinearLayout text = new LinearLayout(a);
            text.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            tlp.leftMargin = Ui.dp(a, 12);
            TextView title = Ui.text(a, action.title, 15, action.danger ? p.danger : p.text, false);
            text.addView(title);
            if (!TextUtils.isEmpty(action.subtitle)) {
                TextView sub = Ui.text(a, action.subtitle, 11.5f, p.text3, false);
                sub.setPadding(0, Ui.dp(a, 2), 0, 0);
                text.addView(sub);
            }
            row.addView(text, tlp);
            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                action.run.run();
            });
            content.addView(row);
        }
        Dialog dialog = show(a, p, content);
        holder[0] = dialog;
        return dialog;
    }

    public static Dialog showOptions(Activity a, Palette p, String title, List<Option> options, int selected) {
        LinearLayout content = sheetBody(a, p);
        final Dialog[] holder = new Dialog[1];
        if (!TextUtils.isEmpty(title)) {
            TextView t = Ui.text(a, title, 16, p.text, true);
            t.setPadding(Ui.dp(a, 10), Ui.dp(a, 6), 0, Ui.dp(a, 8));
            content.addView(t);
        }
        for (int i = 0; i < options.size(); i++) {
            Option option = options.get(i);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(a, 10), Ui.dp(a, 11), Ui.dp(a, 10), Ui.dp(a, 11));
            row.setBackground(Ui.rippleBg(a, 0x00000000, 10, Ui.alpha(p.text, 0.06f)));
            LinearLayout text = new LinearLayout(a);
            text.setOrientation(LinearLayout.VERTICAL);
            text.addView(Ui.text(a, option.title, 15, p.text, i == selected));
            if (!TextUtils.isEmpty(option.subtitle)) {
                TextView sub = Ui.text(a, option.subtitle, 11.5f, p.text3, false);
                sub.setPadding(0, Ui.dp(a, 2), 0, 0);
                text.addView(sub);
            }
            row.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            if (i == selected) {
                IconView check = new IconView(a).glyph(IconView.Glyph.CHECK).color(p.accent);
                row.addView(check, new LinearLayout.LayoutParams(Ui.dp(a, 18), Ui.dp(a, 18)));
            }
            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                option.run.run();
            });
            content.addView(row);
        }
        Dialog dialog = show(a, p, content);
        holder[0] = dialog;
        return dialog;
    }

    public static Dialog input(Activity a, Palette p, String title, String hint, String initial,
                               boolean multiline, boolean password, InputCallback callback) {
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.bg(p.surface, 20, a));
        card.setPadding(Ui.dp(a, 20), Ui.dp(a, 18), Ui.dp(a, 20), Ui.dp(a, 14));

        TextView heading = Ui.text(a, title, 17, p.text, true);
        card.addView(heading);

        EditText input = new EditText(a);
        input.setBackground(Ui.bg(p.surfaceAlt, 12, a));
        input.setHint(hint);
        input.setHintTextColor(p.text3);
        input.setTextColor(p.text);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
        input.setText(initial == null ? "" : initial);
        input.setSelection(input.getText().length());
        input.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
        if (multiline) {
            input.setMinLines(4);
            input.setGravity(Gravity.TOP | Gravity.START);
            input.setMaxLines(12);
        } else {
            input.setSingleLine(true);
        }
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_MULTI_LINE));
        if (password) {
            input.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        }
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                multiline ? Ui.dp(a, 190) : LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = Ui.dp(a, 12);
        card.addView(input, ilp);

        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(0, Ui.dp(a, 12), 0, 0);
        TextView cancel = Ui.text(a, "取消", 14, p.text2, false);
        cancel.setPadding(Ui.dp(a, 14), Ui.dp(a, 8), Ui.dp(a, 14), Ui.dp(a, 8));
        cancel.setOnClickListener(v -> dialog.dismiss());
        TextView save = Ui.text(a, "保存", 14, p.accent, true);
        save.setPadding(Ui.dp(a, 14), Ui.dp(a, 8), Ui.dp(a, 14), Ui.dp(a, 8));
        save.setOnClickListener(v -> {
            String value = input.getText().toString();
            dialog.dismiss();
            callback.onInput(value);
        });
        buttons.addView(cancel);
        buttons.addView(save);
        card.addView(buttons);

        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.35f);
        }
        dialog.setOnShowListener(d -> input.requestFocus());
        dialog.show();
        Window win = dialog.getWindow();
        if (win != null) {
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = Math.min(Ui.screenWidth(a) - Ui.dp(a, 40), Ui.dp(a, 520));
            win.setAttributes(lp);
        }
        return dialog;
    }

    public static Dialog confirm(Activity a, Palette p, String title, String message,
                                 String confirmText, boolean danger, ConfirmCallback callback) {
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.bg(p.surface, 20, a));
        card.setPadding(Ui.dp(a, 20), Ui.dp(a, 18), Ui.dp(a, 20), Ui.dp(a, 14));
        card.addView(Ui.text(a, title, 17, p.text, true));
        TextView body = Ui.text(a, message, 13.5f, p.text2, false);
        body.setLineSpacing(Ui.dp(a, 4), 1.2f);
        body.setPadding(0, Ui.dp(a, 8), 0, 0);
        card.addView(body);

        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(0, Ui.dp(a, 16), 0, 0);
        TextView cancel = Ui.text(a, "取消", 14, p.text2, false);
        cancel.setPadding(Ui.dp(a, 14), Ui.dp(a, 8), Ui.dp(a, 14), Ui.dp(a, 8));
        cancel.setOnClickListener(v -> dialog.dismiss());
        TextView ok = Ui.text(a, confirmText, 14, danger ? p.danger : p.accent, true);
        ok.setPadding(Ui.dp(a, 14), Ui.dp(a, 8), Ui.dp(a, 14), Ui.dp(a, 8));
        ok.setOnClickListener(v -> {
            dialog.dismiss();
            callback.onConfirm();
        });
        buttons.addView(cancel);
        buttons.addView(ok);
        card.addView(buttons);
        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.35f);
        }
        dialog.show();
        Window win = dialog.getWindow();
        if (win != null) {
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = Math.min(Ui.screenWidth(a) - Ui.dp(a, 40), Ui.dp(a, 520));
            win.setAttributes(lp);
        }
        return dialog;
    }

    public static Dialog alert(Activity a, Palette p, String title, String message) {
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.bg(p.surface, 20, a));
        card.setPadding(Ui.dp(a, 20), Ui.dp(a, 18), Ui.dp(a, 20), Ui.dp(a, 16));
        card.addView(Ui.text(a, title, 17, p.text, true));
        TextView body = Ui.text(a, message, 13.5f, p.text2, false);
        body.setLineSpacing(Ui.dp(a, 4), 1.2f);
        body.setPadding(0, Ui.dp(a, 10), 0, 0);
        card.addView(body);
        TextView ok = Ui.text(a, "知道了", 14, p.accent, true);
        ok.setGravity(Gravity.END);
        ok.setPadding(0, Ui.dp(a, 16), 0, 0);
        ok.setOnClickListener(v -> dialog.dismiss());
        card.addView(ok);
        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.35f);
        }
        dialog.show();
        Window win = dialog.getWindow();
        if (win != null) {
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = Math.min(Ui.screenWidth(a) - Ui.dp(a, 40), Ui.dp(a, 520));
            win.setAttributes(lp);
        }
        return dialog;
    }

    public static LinearLayout sheetBody(Activity a, Palette p) {
        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackground(Ui.bg(p.surface, new float[]{22, 22, 22, 22, 0, 0, 0, 0}, a));
        content.setPadding(Ui.dp(a, 10), Ui.dp(a, 10), Ui.dp(a, 10), Ui.dp(a, 34));
        View handle = new View(a);
        handle.setBackground(Ui.bg(p.text3, 2, a));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(Ui.dp(a, 34), Ui.dp(a, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = Ui.dp(a, 8);
        content.addView(handle, hlp);
        return content;
    }

    public static Dialog show(Activity a, Palette p, View content) {
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout wrap = new FrameLayout(a);
        int bottom = Ui.dp(a, 8);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsets insets = a.getWindow().getDecorView().getRootWindowInsets();
            if (insets != null) bottom += insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom;
        }
        wrap.setPadding(Ui.dp(a, 8), 0, Ui.dp(a, 8), bottom);
        wrap.addView(content, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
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
        content.setTranslationY(Ui.dp(a, 60));
        content.setAlpha(0f);
        content.animate().translationY(0).alpha(1f).setDuration(220).start();
        return dialog;
    }
}
