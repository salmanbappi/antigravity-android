package com.agy.theme;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;

import com.agy.util.MainThreadPost;

import java.util.concurrent.atomic.AtomicLong;

/** Owns the persisted theme mode and resolved current context. */
public final class ThemeController {

    private final Context appContext;
    private Context currentContext;
    private int mode;
    private final AtomicLong themeGeneration = new AtomicLong(0);

    public ThemeController(Context context) {
        this.appContext = context.getApplicationContext();
        this.currentContext = context;
        this.mode = ThemePrefs.load(this.appContext);
    }

    public void updateContext(Context context) {
        if (context != null) {
            this.currentContext = context;
        }
    }

    public int mode() {
        return mode;
    }

    public void setMode(int newMode) {
        if (newMode < ThemeColors.MODE_SYSTEM || newMode > ThemeColors.MODE_LIGHT) {
            return;
        }
        this.mode = newMode;
        themeGeneration.incrementAndGet();
        ThemePrefs.save(appContext, newMode);
    }

    /**
     * Persist and apply an explicit "light"/"dark" choice (from the Web UI).
     * Returns false for any other value. Also keeps the launcher in sync.
     */
    public boolean setTheme(String theme) {
        if (ThemeColors.THEME_LIGHT.equalsIgnoreCase(theme)) {
            setMode(ThemeColors.MODE_LIGHT);
        } else if (ThemeColors.THEME_DARK.equalsIgnoreCase(theme)) {
            setMode(ThemeColors.MODE_DARK);
        } else if ("system".equalsIgnoreCase(theme) || "default".equalsIgnoreCase(theme)) {
            setMode(ThemeColors.MODE_SYSTEM);
        } else {
            return false;
        }
        // The bridge calls this on a WebView thread; window/bars must change on
        // the main thread. Apply right away so status/nav bars and the window
        // background track the Web UI without waiting for a resume.
        final long expectedGen = themeGeneration.incrementAndGet();
        final boolean dark = isDark();
        LauncherIconSwitcher.scheduleSwitch(dark);
        final Activity activity = currentContext instanceof Activity
                ? (Activity) currentContext : null;
        if (activity != null) {
            MainThreadPost.post(new Runnable() {
                @Override
                public void run() {
                    if (themeGeneration.get() != expectedGen || isDark() != dark) {
                        return;
                    }
                    ActivityPainter.apply(activity, dark);
                }
            });
        }
        return true;
    }

    /**
     * User explicitly selected a theme mode in Settings.
     * Updates theme and schedules the launcher icon update without abruptly closing the app.
     */
    public boolean setThemeByUser(String theme) {
        boolean changed = setTheme(theme);
        if (changed) {
            LauncherIconSwitcher.scheduleSwitch(isDark());
        }
        return changed;
    }

    /** Called when the Web UI paints a visual theme, without altering user mode preference. */
    public void onVisualThemeChanged(final String visual) {
        final boolean dark = "dark".equalsIgnoreCase(visual);
        if (dark != isDark()) {
            return;
        }
        final long expectedGen = themeGeneration.incrementAndGet();
        LauncherIconSwitcher.scheduleSwitch(dark);
        final Activity activity = currentContext instanceof Activity
                ? (Activity) currentContext : null;
        if (activity != null) {
            MainThreadPost.post(new Runnable() {
                @Override
                public void run() {
                    if (themeGeneration.get() != expectedGen || isDark() != dark) {
                        return;
                    }
                    ActivityPainter.apply(activity, dark);
                }
            });
        }
    }

    public void applyToActivity(Activity activity) {
        if (activity != null) {
            themeGeneration.incrementAndGet();
            ActivityPainter.apply(activity, isDark());
        }
    }

    /** Effective theme as a "light"/"dark" string (system mode is resolved). */
    public String getTheme() {
        return getThemeForConfig(null);
    }

    public String getThemeForConfig(Configuration config) {
        return isDarkForConfig(config) ? ThemeColors.THEME_DARK : ThemeColors.THEME_LIGHT;
    }

    public boolean isDark() {
        return isDarkForConfig(null);
    }

    public boolean isDarkForConfig(Configuration config) {
        Context ctx = currentContext != null ? currentContext : appContext;
        return ThemeResolver.isDark(mode, config, ctx);
    }

    public boolean isDark(Context context) {
        Context ctx = context != null ? context
                : (currentContext != null ? currentContext : appContext);
        return ThemeResolver.isDark(mode, null, ctx);
    }

    public boolean isSystemDark() {
        return isSystemDarkForConfig(null);
    }

    public boolean isSystemDarkForConfig(Configuration config) {
        Context ctx = currentContext != null ? currentContext : appContext;
        return ThemeResolver.isSystemDark(config, ctx);
    }

    public String getSystemTheme() {
        return getSystemThemeForConfig(null);
    }

    public String getSystemThemeForConfig(Configuration config) {
        return isSystemDarkForConfig(config) ? ThemeColors.THEME_DARK : ThemeColors.THEME_LIGHT;
    }

    public int getBackgroundColor() {
        return isDark() ? ThemeColors.COLOR_DARK : ThemeColors.COLOR_LIGHT;
    }

    public String getBackgroundHex() {
        return isDark() ? ThemeColors.BG_DARK_HEX : ThemeColors.BG_LIGHT_HEX;
    }

    public String getForegroundHex() {
        return isDark() ? ThemeColors.FG_DARK_HEX : ThemeColors.FG_LIGHT_HEX;
    }

    public boolean isLauncherDark() {
        return isDark();
    }

    public void applyLauncherIcon() {
        LauncherIconSwitcher.apply(currentContext != null ? currentContext : appContext, isLauncherDark());
    }
}
