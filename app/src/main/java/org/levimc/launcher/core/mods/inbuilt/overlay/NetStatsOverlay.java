package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.NetStatsMod;

import androidx.core.content.ContextCompat;

public class NetStatsOverlay {
    private static final String TAG = "NetStatsOverlay";
    private static final int UPDATE_INTERVAL = 250;
    private static final float DRAG_THRESHOLD = 10f;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private View overlayView;
    private TextView statsText;
    private WindowManager.LayoutParams wmParams;
    private boolean isShowing = false;
    private Runnable pendingShowRunnable;
    private boolean initialized = false;
    private final float[] stats = new float[NetStatsMod.STATS_SIZE];
    private int lastLoggedSeen = -1;

    private float initialX, initialY;
    private float initialTouchX, initialTouchY;
    private boolean isDragging = false;
    private boolean isLocked = false;
    private long touchDownTime = 0;

    private final Runnable updateRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isShowing) return;
            updateDisplay();
            handler.postDelayed(this, UPDATE_INTERVAL);
        }
    };

    public NetStatsOverlay(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
    }

    public void show(int startX, int startY) {
        if (isShowing) return;
        if (pendingShowRunnable != null) {
            handler.removeCallbacks(pendingShowRunnable);
        }
        pendingShowRunnable = () -> showInternal(startX, startY);
        handler.postDelayed(pendingShowRunnable, 500);
    }

    private void initializeNative() {
        handler.postDelayed(() -> {
            if (!isShowing) return;  // hidden again before the hooks were requested
            if (NetStatsMod.init()) {
                NetStatsMod.nativeSetEnabled(true);
                initialized = true;
                Log.i(TAG, "Net stats native initialized successfully");
                handler.postDelayed(this::logHookCoverage, 15000);
            } else {
                Log.e(TAG, "Failed to initialize net stats native");
            }
        }, 1000);
    }

    // One line in logcat to tell which direction the hooks actually see (useful when a game version changes).
    private void logHookCoverage() {
        if (!initialized) return;
        int seen = NetStatsMod.nativeSeenPackets();
        if (seen == lastLoggedSeen) return;
        lastLoggedSeen = seen;
        Log.i(TAG, "RakNet datagrams seen: tx=" + (seen >>> 16) + " rx=" + (seen & 0xFFFF));
    }

    private void showInternal(int startX, int startY) {
        pendingShowRunnable = null;
        if (isShowing || activity.isFinishing() || activity.isDestroyed()) return;

        if (!initialized) {
            initializeNative();
        } else {
            NetStatsMod.nativeSetEnabled(true);
        }

        try {
            overlayView = LayoutInflater.from(activity).inflate(R.layout.overlay_stats_display, null);
            statsText = overlayView.findViewById(R.id.stats_text);
            statsText.setText(activity.getString(R.string.mod_overlay_net_idle));

            wmParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            );
            wmParams.gravity = Gravity.TOP | Gravity.START;
            wmParams.x = startX;
            wmParams.y = startY;
            wmParams.token = activity.getWindow().getDecorView().getWindowToken();

            overlayView.setOnTouchListener(this::handleTouch);
            windowManager.addView(overlayView, wmParams);
            isShowing = true;

            handler.post(updateRunnable);
            applyOpacity();
            updateLockState();
            applySize();
            updatePosition(wmParams.x, wmParams.y);
        } catch (Exception e) {
            showFallback(startX, startY);
        }
    }

    private void showFallback(int startX, int startY) {
        if (isShowing) return;
        ViewGroup rootView = activity.findViewById(android.R.id.content);
        if (rootView == null) return;

        overlayView = LayoutInflater.from(activity).inflate(R.layout.overlay_stats_display, null);
        statsText = overlayView.findViewById(R.id.stats_text);
        statsText.setText(activity.getString(R.string.mod_overlay_net_idle));

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        );
        params.gravity = Gravity.TOP | Gravity.START;
        OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, startX, startY);
        params.leftMargin = position.x;
        params.topMargin = position.y;

        overlayView.setOnTouchListener(this::handleTouchFallback);
        rootView.addView(overlayView, params);
        isShowing = true;
        wmParams = null;

        handler.post(updateRunnable);
        applyOpacity();
        updateLockState();
        applySize();
    }

    private void updateDisplay() {
        if (statsText == null) return;
        if (initialized && NetStatsMod.nativeIsInitialized()) {
            int state = NetStatsMod.nativeFillStats(stats);
            statsText.setText(buildText(state));
        } else {
            statsText.setText(activity.getString(R.string.mod_overlay_net_idle));
        }
        clampCurrentPosition(false);
    }

    // Ping: <80 ms good, <150 ms warning, else bad.  Loss: <1 % good, <5 % warning, else bad.
    private int pingColor(float ms) {
        if (ms < 0f) return ContextCompat.getColor(activity, R.color.overlay_text);
        return ContextCompat.getColor(activity, ms < 80f ? R.color.net_good : (ms < 150f ? R.color.net_warn : R.color.net_bad));
    }

    private int lossColor(float pct) {
        if (pct < 0f) return ContextCompat.getColor(activity, R.color.overlay_text);
        return ContextCompat.getColor(activity, pct < 1f ? R.color.net_good : (pct < 5f ? R.color.net_warn : R.color.net_bad));
    }

    private static void append(SpannableStringBuilder sb, String text, int color) {
        int start = sb.length();
        sb.append(text);
        sb.setSpan(new ForegroundColorSpan(color), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private CharSequence buildText(int state) {
        int neutral = ContextCompat.getColor(activity, R.color.overlay_text);
        int good = ContextCompat.getColor(activity, R.color.net_good);
        int warn = ContextCompat.getColor(activity, R.color.net_warn);
        int bad = ContextCompat.getColor(activity, R.color.net_bad);
        SpannableStringBuilder sb = new SpannableStringBuilder();

        if (state == NetStatsMod.STATE_IDLE) {
            append(sb, activity.getString(R.string.mod_overlay_net_idle), neutral);
            return sb;
        }
        if (state == NetStatsMod.STATE_STALLED || state == NetStatsMod.STATE_LOST) {
            float secs = stats[NetStatsMod.IDX_MS_SINCE_RECV] / 1000f;
            int color = state == NetStatsMod.STATE_LOST ? bad : warn;
            append(sb, "\u25CF ", color);
            append(sb, activity.getString(state == NetStatsMod.STATE_LOST
                    ? R.string.mod_overlay_net_lost : R.string.mod_overlay_net_stalled, secs), color);
            return sb;
        }

        float ping = stats[NetStatsMod.IDX_PING];
        float lossIn = stats[NetStatsMod.IDX_LOSS_IN];
        float lossOut = stats[NetStatsMod.IDX_LOSS_OUT];
        float lossTotal = stats[NetStatsMod.IDX_LOSS_TOTAL];
        boolean detailed = InbuiltModManager.getInstance(activity).isNetStatsDetailed();

        int cPing = pingColor(ping);
        int cLoss = lossColor(detailed ? Math.max(lossIn, lossOut) : lossTotal);
        // the leading dot shows the worst of the two at a glance
        int dot = (cPing == bad || cLoss == bad) ? bad : ((cPing == warn || cLoss == warn) ? warn : (ping < 0f ? neutral : good));
        append(sb, "\u25CF ", dot);
        append(sb, ping < 0f ? activity.getString(R.string.mod_overlay_net_ping_unknown)
                : activity.getString(R.string.mod_overlay_net_ping_value, Math.round(ping)), cPing);
        append(sb, "  ", neutral);
        if (detailed) {
            append(sb, lossIn < 0f ? "\u2193--%" : activity.getString(R.string.mod_overlay_net_loss_down, lossIn), lossColor(lossIn));
            append(sb, " ", neutral);
            append(sb, lossOut < 0f ? "\u2191--%" : activity.getString(R.string.mod_overlay_net_loss_up, lossOut), lossColor(lossOut));
        } else {
            append(sb, lossTotal < 0f ? activity.getString(R.string.mod_overlay_net_loss_unknown)
                    : activity.getString(R.string.mod_overlay_net_loss_value, lossTotal), cLoss);
        }
        return sb;
    }

    private void applyOpacity() {
        if (overlayView != null) {
            int opacity = InbuiltModManager.getInstance(activity).getOverlayOpacity(ModIds.NET_STATS);
            if (overlayView.getBackground() != null) {
                overlayView.getBackground().mutate().setAlpha((int) (opacity * 2.55f));
            }
        }
    }

    private void applySize() {
        if (statsText != null) {
            int sizeDp = InbuiltModManager.getInstance(activity).getOverlayButtonSize(ModIds.NET_STATS);
            float scale = sizeDp / 56f;
            statsText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12 * scale);
            
            float density = activity.getResources().getDisplayMetrics().density;
            int hPad = (int) (8 * scale * density);
            int vPad = (int) (4 * scale * density);
            statsText.setPadding(hPad, vPad, hPad, vPad);
            
            if (wmParams != null && windowManager != null && overlayView != null && isShowing) {
                try {
                    clampCurrentPosition(true);
                } catch (Exception ignored) {}
            }
        }
    }

    private void updateLockState() {
        isLocked = InbuiltModManager.getInstance(activity).isOverlayLocked(ModIds.NET_STATS);
    }

    private boolean isHudEditorMode = false;
    
    public void setHudEditorMode(boolean active) {
        this.isHudEditorMode = active;
        if (overlayView != null) {
            if (active) {
                float density = activity.getResources().getDisplayMetrics().density;
                android.graphics.drawable.GradientDrawable editorBackground =
                        new android.graphics.drawable.GradientDrawable();
                editorBackground.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
                editorBackground.setColor(0xD8386B3A);
                editorBackground.setCornerRadius(9f * density);
                editorBackground.setStroke(Math.max(1, Math.round(2f * density)),
                        androidx.core.content.ContextCompat.getColor(activity, R.color.overlay_accent));
                overlayView.setBackground(editorBackground);
            } else {
                overlayView.setBackgroundResource(R.drawable.bg_overlay_stats);
                applyOpacity();
            }
        }
    }

    public void updatePosition(int x, int y) {
        if (wmParams != null && windowManager != null && overlayView != null && isShowing) {
            OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, x, y);
            wmParams.x = position.x;
            wmParams.y = position.y;
            windowManager.updateViewLayout(overlayView, wmParams);
        } else if (overlayView != null && isShowing) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) overlayView.getLayoutParams();
            if (params != null) {
                OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, x, y);
                params.leftMargin = position.x;
                params.topMargin = position.y;
                overlayView.setLayoutParams(params);
            }
        }
    }

    private boolean handleTouch(View v, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (isHudEditorMode) {
                    InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
                    if (manager != null) {
                        manager.selectHudEditorDisplay(ModIds.NET_STATS);
                    }
                }
                initialX = wmParams.x;
                initialY = wmParams.y;
                initialTouchX = event.getRawX();
                initialTouchY = event.getRawY();
                isDragging = false;
                touchDownTime = SystemClock.uptimeMillis();
                v.getParent().requestDisallowInterceptTouchEvent(isHudEditorMode);
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = event.getRawX() - initialTouchX;
                float dy = event.getRawY() - initialTouchY;
                if (Math.abs(dx) > DRAG_THRESHOLD || Math.abs(dy) > DRAG_THRESHOLD) {
                    if (isHudEditorMode) {
                        isDragging = true;
                    }
                }
                if (isDragging && isHudEditorMode && windowManager != null && overlayView != null) {
                    OverlayBounds.Position position = OverlayBounds.clampPosition(
                            activity, overlayView, (int) (initialX + dx), (int) (initialY + dy));
                    wmParams.x = position.x;
                    wmParams.y = position.y;
                    windowManager.updateViewLayout(overlayView, wmParams);
                }
                return isHudEditorMode || !isDragging;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (isDragging && isHudEditorMode) {
                    savePosition(wmParams.x, wmParams.y);
                }
                isDragging = false;
                v.getParent().requestDisallowInterceptTouchEvent(false);
                return true;
        }
        return false;
    }

    private void savePosition(int x, int y) {
        InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.NET_STATS, x, y);
    }

    private boolean handleTouchFallback(View v, MotionEvent event) {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) overlayView.getLayoutParams();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (isHudEditorMode) {
                    InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
                    if (manager != null) {
                        manager.selectHudEditorDisplay(ModIds.NET_STATS);
                    }
                }
                initialX = params.leftMargin;
                initialY = params.topMargin;
                initialTouchX = event.getRawX();
                initialTouchY = event.getRawY();
                isDragging = false;
                touchDownTime = SystemClock.uptimeMillis();
                v.getParent().requestDisallowInterceptTouchEvent(isHudEditorMode);
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = event.getRawX() - initialTouchX;
                float dy = event.getRawY() - initialTouchY;
                if (Math.abs(dx) > DRAG_THRESHOLD || Math.abs(dy) > DRAG_THRESHOLD) {
                    if (isHudEditorMode) {
                        isDragging = true;
                    }
                }
                if (isDragging && isHudEditorMode) {
                    OverlayBounds.Position position = OverlayBounds.clampPosition(
                            activity, overlayView, (int) (initialX + dx), (int) (initialY + dy));
                    params.leftMargin = position.x;
                    params.topMargin = position.y;
                    overlayView.setLayoutParams(params);
                }
                return isHudEditorMode || !isDragging;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (isDragging && isHudEditorMode) {
                    savePosition(params.leftMargin, params.topMargin);
                }
                isDragging = false;
                v.getParent().requestDisallowInterceptTouchEvent(false);
                return true;
        }
        return false;
    }

    public void hide() {
        if (pendingShowRunnable != null) {
            handler.removeCallbacks(pendingShowRunnable);
            pendingShowRunnable = null;
        }
        if (!isShowing) return;
        isShowing = false;
        handler.removeCallbacks(updateRunnable);
        if (initialized) {
            NetStatsMod.nativeSetEnabled(false);  // stop observing traffic while the HUD element is off
        }
        try {
            if (wmParams != null && windowManager != null) {
                windowManager.removeView(overlayView);
            } else {
                ViewGroup rootView = activity.findViewById(android.R.id.content);
                if (rootView != null) {
                    rootView.removeView(overlayView);
                }
            }
        } catch (Exception ignored) {}
        overlayView = null;
        statsText = null;
    }

    public void applyConfigurationChanges() {
        if (!isShowing || overlayView == null) return;
        applyOpacity();
        updateLockState();
        applySize();
    }

    public void setVisibility(int visibility) {
        if (overlayView != null) {
            overlayView.setVisibility(visibility);
        }
    }

    private void clampCurrentPosition(boolean save) {
        if (overlayView == null || !isShowing) return;
        if (wmParams != null && windowManager != null) {
            OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, wmParams.x, wmParams.y);
            if (position.x != wmParams.x || position.y != wmParams.y) {
                wmParams.x = position.x;
                wmParams.y = position.y;
                windowManager.updateViewLayout(overlayView, wmParams);
                if (save) {
                    savePosition(position.x, position.y);
                }
            }
        } else {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) overlayView.getLayoutParams();
            if (params == null) return;
            OverlayBounds.Position position = OverlayBounds.clampPosition(
                    activity, overlayView, params.leftMargin, params.topMargin);
            if (position.x != params.leftMargin || position.y != params.topMargin) {
                params.leftMargin = position.x;
                params.topMargin = position.y;
                overlayView.setLayoutParams(params);
                if (save) {
                    savePosition(position.x, position.y);
                }
            }
        }
    }
}
