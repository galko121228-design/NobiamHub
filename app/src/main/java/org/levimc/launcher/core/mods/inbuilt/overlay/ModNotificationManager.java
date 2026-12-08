package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

import org.levimc.launcher.R;

/** Single glass toast pill at the top of the screen: "Zoom enabled | 7 ACTIVE". A new toast replaces the old one. */
public class ModNotificationManager {
    private static final int DISPLAY_DURATION = 2200;
    private static final int ANIM_DURATION = 180;

    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final WindowManager windowManager;
    private final float density;
    private View current;
    private Runnable dismissRunnable;

    public ModNotificationManager(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    public void show(String modName, String modId) {
        show(modName, modId, true, -1);
    }

    public void show(String modName, String modId, boolean enabled, int activeCount) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        handler.post(() -> showInternal(modName, modId, enabled, activeCount));
    }

    private void showInternal(String modName, String modId, boolean enabled, int activeCount) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        removeCurrent();
        try {
            View view = LayoutInflater.from(activity).inflate(R.layout.overlay_mod_notification, null);
            ImageView icon = view.findViewById(R.id.notification_icon);
            TextView title = view.findViewById(R.id.notification_title);
            TextView message = view.findViewById(R.id.notification_message);
            icon.setImageResource(ModIconHelper.getModIcon(modId));
            icon.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
            title.setText(activity.getString(
                    enabled ? R.string.mod_menu_toast_enabled : R.string.mod_menu_toast_disabled, modName));
            if (activeCount >= 0) {
                message.setText(activity.getString(R.string.mod_menu_toast_active, activeCount));
            } else {
                message.setVisibility(View.GONE);
            }

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = (int) (12 * density);
            lp.token = activity.getWindow().getDecorView().getWindowToken();

            windowManager.addView(view, lp);
            current = view;
            view.setAlpha(0f);
            view.setTranslationY(-12 * density);
            view.animate().alpha(1f).translationY(0f).setDuration(ANIM_DURATION)
                    .setInterpolator(new DecelerateInterpolator()).start();

            dismissRunnable = this::dismissCurrent;
            handler.postDelayed(dismissRunnable, DISPLAY_DURATION);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void dismissCurrent() {
        final View view = current;
        if (view == null) return;
        view.animate().alpha(0f).translationY(-10 * density).setDuration(ANIM_DURATION)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> {
                    if (current == view) removeCurrent();
                }).start();
    }

    private void removeCurrent() {
        if (dismissRunnable != null) {
            handler.removeCallbacks(dismissRunnable);
            dismissRunnable = null;
        }
        if (current != null) {
            try {
                current.animate().cancel();
                windowManager.removeView(current);
            } catch (Exception ignored) {}
            current = null;
        }
    }

    public void hideAll() {
        handler.post(this::removeCurrent);
    }
}
