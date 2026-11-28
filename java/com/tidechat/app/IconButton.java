package com.tidechat.app;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

/** Circular, ripple-backed icon button. */
public class IconButton extends FrameLayout {
    private final IconView icon;
    private final int sizeDp;

    public IconButton(Context c, IconView.Glyph glyph, int sizeDp, int color) {
        super(c);
        this.sizeDp = sizeDp;
        setClickable(true);
        setFocusable(true);
        setForegroundGravity(Gravity.CENTER);
        TypedValue tv = new TypedValue();
        c.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        setBackgroundResource(tv.resourceId);
        icon = new IconView(c).glyph(glyph).color(color);
        addView(icon, new FrameLayout.LayoutParams(Ui.dp(c, 22), Ui.dp(c, 22), Gravity.CENTER));
    }

    public IconButton setGlyph(IconView.Glyph glyph) {
        icon.glyph(glyph);
        return this;
    }

    public IconButton setIconColor(int color) {
        icon.color(color);
        return this;
    }

    public IconButton setIconSize(float dp) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) icon.getLayoutParams();
        lp.width = Ui.dp(getContext(), dp);
        lp.height = Ui.dp(getContext(), dp);
        icon.setLayoutParams(lp);
        return this;
    }

    public IconView icon() {
        return icon;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int size = Ui.dp(getContext(), sizeDp);
        super.onMeasure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY));
    }
}
