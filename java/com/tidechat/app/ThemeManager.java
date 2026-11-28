package com.tidechat.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;

/** Resolves and applies the light/dark/system theme choice. */
public final class ThemeManager {
    public static final int MODE_SYSTEM = 0;
    public static final int MODE_LIGHT = 1;
    public static final int MODE_DARK = 2;

    private ThemeManager() {}

    public static boolean isDark(Context c) {
        int mode = new Prefs(c).themeMode();
        if (mode == MODE_DARK) return true;
        if (mode == MODE_LIGHT) return false;
        int night = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    public static void apply(Activity activity) {
        activity.setTheme(isDark(activity) ? R.style.Theme_Whale_Dark : R.style.Theme_Whale);
    }
}
