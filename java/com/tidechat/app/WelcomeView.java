package com.tidechat.app;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Empty-state greeting, mirroring the official app's calm home screen. */
public class WelcomeView extends FrameLayout {
    private final Context c;
    private final Palette p;
    private final TextView greeting;
    private final TextView subtitle;
    private final TextView apiHint;
    private final LinearLayout column;

    public WelcomeView(Context context, Palette palette) {
        super(context);
        c = context;
        p = palette;
        setBackgroundColor(0x00000000);

        column = new LinearLayout(c);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setPadding(Ui.dp(c, 24), 0, Ui.dp(c, 24), 0);

        ImageView logo = new ImageView(c);
        logo.setImageResource(R.drawable.ic_whale);
        column.addView(logo, new LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 44)));

        greeting = Ui.text(c, c.getString(R.string.greeting), 21, p.text, true);
        greeting.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        glp.topMargin = Ui.dp(c, 16);
        column.addView(greeting, glp);

        subtitle = Ui.text(c, c.getString(R.string.welcome_sub), 12, p.text3, false);
        subtitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(c, 9);
        column.addView(subtitle, slp);

        apiHint = Ui.text(c, "尚未配置 API Key · 点此设置", 12.5f, p.accent, true);
        apiHint.setGravity(Gravity.CENTER);
        apiHint.setPadding(Ui.dp(c, 12), Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6));
        apiHint.setBackground(Ui.rippleBg(c, p.accentSoft, 999, Ui.alpha(p.accent, 0.12f)));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        alp.topMargin = Ui.dp(c, 16);
        column.addView(apiHint, alp);
        apiHint.setVisibility(GONE);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        clp.topMargin = -Ui.dp(c, 50);
        addView(column, clp);
    }

    public void setOnApiHintClick(OnClickListener l) {
        apiHint.setOnClickListener(l);
    }

    public void setApiReady(boolean ready) {
        apiHint.setVisibility(ready ? GONE : VISIBLE);
    }

    public void setGreeting(String text) {
        greeting.setText(text);
    }

    public void animateIn() {
        column.setAlpha(0f);
        column.setTranslationY(Ui.dp(c, 18));
        column.animate().alpha(1f).translationY(0).setDuration(380).start();
    }
}
