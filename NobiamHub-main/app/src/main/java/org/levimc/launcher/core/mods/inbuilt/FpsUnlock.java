package org.levimc.launcher.core.mods.inbuilt;

import android.app.Activity;
import android.os.Build;
import android.util.Log;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

import org.levimc.launcher.core.mods.inbuilt.nativemod.FpsMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.InbuiltModsNative;

/**
 * FPS unlock. Three independent limits can hold the frame rate down, so all three are lifted:
 * <ol>
 *   <li>vsync / swap interval - forced to 0 by the native hook ({@link FpsMod});</li>
 *   <li>the game's own cap - {@code gfx_max_framerate} in options.txt, handled before launch by
 *       {@code GameFramerate};</li>
 *   <li>the display mode - the window asks Android for the panel's highest refresh rate at the current
 *       resolution (otherwise many phones stay at 60 Hz while a game is running).</li>
 * </ol>
 * A screen cannot show more frames than its refresh rate; beyond that extra FPS only lowers latency.
 */
public final class FpsUnlock {
    private static final String TAG = "FpsUnlock";

    private FpsUnlock() {
    }

    public static void enable(Activity activity) {
        if (FpsMod.initUnlock()) {
            FpsMod.nativeSetUnlock(true);
        } else {
            Log.e(TAG, "Native frame-rate hooks unavailable; only the display mode will be raised");
        }
        applyDisplayMode(activity, true);
    }

    public static void disable(Activity activity) {
        if (InbuiltModsNative.isLoaded()) {
            FpsMod.nativeSetUnlock(false);
        }
        applyDisplayMode(activity, false);
    }

    private static void applyDisplayMode(Activity activity, boolean unlock) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        activity.runOnUiThread(() -> {
            try {
                Window window = activity.getWindow();
                WindowManager.LayoutParams lp = window.getAttributes();
                if (unlock) {
                    Display display = resolveDisplay(activity);
                    if (display == null) return;
                    Display.Mode current = display.getMode();
                    Display.Mode best = current;
                    for (Display.Mode mode : display.getSupportedModes()) {
                        if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                                && mode.getPhysicalHeight() == current.getPhysicalHeight()
                                && mode.getRefreshRate() > best.getRefreshRate() + 0.5f) {
                            best = mode;
                        }
                    }
                    lp.preferredDisplayModeId = best.getModeId();
                    lp.preferredRefreshRate = best.getRefreshRate();
                    Log.i(TAG, "Display mode " + current.getRefreshRate() + " Hz -> " + best.getRefreshRate() + " Hz");
                } else {
                    lp.preferredDisplayModeId = 0;
                    lp.preferredRefreshRate = 0f;
                }
                window.setAttributes(lp);
            } catch (Throwable t) {
                Log.w(TAG, "Could not change the display mode", t);
            }
        });
    }

    @SuppressWarnings("deprecation")
    private static Display resolveDisplay(Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Display display = activity.getDisplay();
                if (display != null) return display;
            } catch (Throwable ignored) {
                // fall through to the legacy accessor
            }
        }
        return activity.getWindowManager().getDefaultDisplay();
    }
}
