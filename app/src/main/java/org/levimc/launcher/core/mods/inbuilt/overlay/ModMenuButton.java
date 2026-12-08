package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.ExternalModuleProvider;
import org.levimc.launcher.core.mods.inbuilt.InbuiltModuleProvider;
import org.levimc.launcher.core.mods.inbuilt.UnifiedMod;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Edge handle of the HUD. Tap = quick rail with pinned (starred) modules, long-press on the handle =
 * full menu. Long-press on a rail module opens its options inline. Drag moves it along the screen edge.
 */
public class ModMenuButton {

    private static final long TAP_TIMEOUT = 220;
    private static final long LONG_PRESS = 450;
    private static final float DRAG_THRESHOLD = 10f;
    private static final int RAIL_ITEM_DP = 46;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private OverlayWindow handleWindow;
    private OverlayWindow railWindow;
    private OverlayWindow popoverWindow;
    private View handleView;
    private boolean isShowing = false;
    private boolean visible = true;
    private long lastOutsideDismiss = 0;

    private float touchStartRawY, handleStartY;
    private boolean dragging = false, longPressed = false;
    private long touchDownTime = 0;
    private Runnable longPressRunnable;

    private ModMenuOverlay menuOverlay;
    private ModNotificationManager notifications;

    public ModMenuButton(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    // ------------------------------------------------------------------ handle

    public void show(int startX, int startY) {
        if (isShowing) return;
        handler.postDelayed(() -> showInternal(startY), 500);
    }

    private void showInternal(int startY) {
        if (isShowing || activity.isFinishing() || activity.isDestroyed()) return;
        handleView = LayoutInflater.from(activity).inflate(R.layout.overlay_mod_menu_button, null);
        handleView.setOnTouchListener(this::handleTouch);

        handleWindow = new OverlayWindow(handleView, true);
        handleWindow.lp.width = handleWidthPx();
        InbuiltModManager mgr = InbuiltModManager.getInstance(activity);
        float fraction = mgr.getHandleYFraction();
        int y = fraction >= 0 ? (int) (fraction * screenHeight()) : startY;
        handleWindow.lp.y = y;
        handleWindow.lp.x = handleX();
        if (!handleWindow.add()) return;
        isShowing = true;
        styleHandle();
        handleView.post(this::clampHandleY);
        refreshCount();
    }

    private int handleWidthPx() {
        return (int) (InbuiltModManager.getInstance(activity).getHandleSize() * density);
    }

    private int screenWidth() {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        View decor = activity.getWindow().getDecorView();
        return decor.getWidth() > 0 ? decor.getWidth() : dm.widthPixels;
    }

    private int screenHeight() {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        View decor = activity.getWindow().getDecorView();
        return decor.getHeight() > 0 ? decor.getHeight() : dm.heightPixels;
    }

    private boolean onRight() {
        return InbuiltModManager.getInstance(activity).isHandleOnRight();
    }

    private int handleX() {
        return onRight() ? Math.max(0, screenWidth() - handleWidthPx()) : 0;
    }

    private void clampHandleY() {
        if (handleWindow == null || handleView == null) return;
        int max = Math.max(0, screenHeight() - Math.max(handleView.getHeight(), (int) (90 * density)));
        handleWindow.lp.y = Math.max(0, Math.min(max, handleWindow.lp.y));
        handleWindow.update();
    }

    /** Re-applies size, side, opacity and count after settings changes. */
    public void applyHandleSettings() {
        if (handleView == null || handleWindow == null) return;
        handleWindow.lp.width = handleWidthPx();
        handleWindow.lp.x = handleX();
        styleHandle();
        handleWindow.update();
        handleView.post(this::clampHandleY);
        refreshCount();
        if (railShowing()) { hideRail(); }
    }

    private void styleHandle() {
        if (handleView == null) return;
        boolean right = onRight();
        handleView.setBackgroundResource(right ? R.drawable.bg_handle : R.drawable.bg_handle_left);
        ImageView chevron = handleView.findViewById(R.id.handle_chevron);
        chevron.setImageResource(right ? R.drawable.ic_hud_chev_l : R.drawable.ic_hud_chev_r);
        int size = InbuiltModManager.getInstance(activity).getHandleSize();
        TextView logo = handleView.findViewById(R.id.handle_logo);
        ViewGroup.LayoutParams lp = logo.getLayoutParams();
        lp.width = lp.height = (int) (size * 0.55f * density);
        logo.setLayoutParams(lp);
        applyOpacity();
    }

    private void applyOpacity() {
        if (handleView != null) {
            handleView.setAlpha(InbuiltModManager.getInstance(activity).getModMenuButtonOpacity() / 100f);
        }
    }

    private void applyButtonOpacity() {
        applyOpacity();
    }

    /** Updates the "N ON" counter on the handle. */
    public void refreshCount() {
        if (handleView == null) return;
        int count = 0;
        try {
            for (UnifiedMod m : InbuiltModuleProvider.load(activity)) if (m.isEnabled()) count++;
            for (UnifiedMod m : ExternalModuleProvider.load(activity)) if (m.isEnabled()) count++;
        } catch (Exception ignored) {}
        ((TextView) handleView.findViewById(R.id.handle_count)).setText(String.valueOf(count));
    }

    private boolean handleTouch(View v, MotionEvent e) {
        InbuiltModManager mgr = InbuiltModManager.getInstance(activity);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchStartRawY = e.getRawY();
                handleStartY = handleWindow.lp.y;
                dragging = false;
                longPressed = false;
                touchDownTime = SystemClock.uptimeMillis();
                longPressRunnable = () -> {
                    if (!dragging) {
                        longPressed = true;
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                        openMenu(null);
                    }
                };
                handler.postDelayed(longPressRunnable, LONG_PRESS);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = e.getRawY() - touchStartRawY;
                if (!mgr.isHandleLocked() && Math.abs(dy) > DRAG_THRESHOLD) {
                    dragging = true;
                    handler.removeCallbacks(longPressRunnable);
                }
                if (dragging) {
                    handleWindow.lp.y = (int) (handleStartY + dy);
                    clampHandleY();
                    if (railShowing()) positionRail();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(longPressRunnable);
                if (dragging) {
                    mgr.setHandleYFraction(handleWindow.lp.y / (float) Math.max(1, screenHeight()));
                } else if (!longPressed && SystemClock.uptimeMillis() - touchDownTime < TAP_TIMEOUT + 80) {
                    handler.post(this::onHandleTap);
                }
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPressRunnable);
                dragging = false;
                return true;
        }
        return false;
    }

    private void onHandleTap() {
        if (menuOverlay != null && menuOverlay.isShowing()) {
            menuOverlay.hide();
            return;
        }
        if (railShowing()) {
            hideRail();
        } else if (SystemClock.uptimeMillis() - lastOutsideDismiss > 300) {
            showRail();
        }
    }

    // -------------------------------------------------------------- quick rail

    private boolean railShowing() {
        return railWindow != null && railWindow.attached;
    }

    private List<UnifiedMod> pinnedMods() {
        Set<String> favorites = InbuiltModManager.getInstance(activity).getFavoriteModKeys();
        List<UnifiedMod> result = new ArrayList<>();
        try {
            for (UnifiedMod m : InbuiltModuleProvider.load(activity)) if (favorites.contains(m.getStableKey())) result.add(m);
            for (UnifiedMod m : ExternalModuleProvider.load(activity)) if (favorites.contains(m.getStableKey())) result.add(m);
        } catch (Exception ignored) {}
        result.sort((l, r) -> l.getName().compareToIgnoreCase(r.getName()));
        return result;
    }

    private void showRail() {
        if (handleView == null) return;
        hidePopover();
        View rail = LayoutInflater.from(activity).inflate(R.layout.overlay_quick_rail, null);
        FrameLayout host = new OutsideAwareFrame(activity, this::onRailOutside);
        host.addView(rail);

        LinearLayout items = rail.findViewById(R.id.rail_items);
        ScrollView scroll = rail.findViewById(R.id.rail_scroll);
        TextView empty = rail.findViewById(R.id.rail_empty);
        List<UnifiedMod> pinned = pinnedMods();
        InbuiltModManager mgr = InbuiltModManager.getInstance(activity);
        boolean right = mgr.isHandleOnRight();
        ((ImageButton) rail.findViewById(R.id.rail_collapse))
                .setImageResource(right ? R.drawable.ic_hud_chev_r : R.drawable.ic_hud_chev_l);

        for (UnifiedMod mod : pinned) {
            ImageButton b = new ImageButton(activity);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (40 * density), (int) (40 * density));
            lp.bottomMargin = (int) (6 * density);
            b.setLayoutParams(lp);
            b.setScaleType(ImageView.ScaleType.FIT_CENTER);
            b.setPadding((int) (9 * density), (int) (9 * density), (int) (9 * density), (int) (9 * density));
            b.setImageResource(mod.getSource() == UnifiedMod.Source.INBUILT
                    ? ModIconHelper.getModIcon(mod.getId()) : R.drawable.ic_modules);
            b.setContentDescription(mod.getName());
            styleRailButton(b, mod.isEnabled());
            b.setOnClickListener(v -> {
                boolean enable = !mod.isEnabled();
                mod.applyEnabled(enable);
                styleRailButton(b, enable);
                refreshCount();
                if (menuOverlay != null) menuOverlay.refreshMods();
                if (mgr.isNotificationsEnabled()) {
                    if (notifications == null) notifications = new ModNotificationManager(activity);
                    notifications.show(mod.getName(), mod.getStableKey(), enable, countActive());
                }
                if (mgr.isHapticsEnabled()) v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            });
            b.setOnLongClickListener(v -> {
                if (mod.hasConfig()) {
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    showPopover(mod, b);
                }
                return true;
            });
            items.addView(b);
        }
        boolean none = pinned.isEmpty();
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
        scroll.setVisibility(none ? View.GONE : View.VISIBLE);
        if (!none) {
            int availableDp = (int) (screenHeight() / density) - 26 - 40 - 24 - 28;
            int visible = Math.max(1, Math.min(pinned.size(), availableDp / RAIL_ITEM_DP));
            ViewGroup.LayoutParams slp = scroll.getLayoutParams();
            slp.height = (int) (visible * RAIL_ITEM_DP * density);
            scroll.setLayoutParams(slp);
        }
        rail.findViewById(R.id.rail_collapse).setOnClickListener(v -> hideRail());
        rail.findViewById(R.id.rail_menu).setOnClickListener(v -> openMenu(null));

        railWindow = new OverlayWindow(host, false);
        railWindow.lp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        host.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        railWindow.measuredW = host.getMeasuredWidth();
        railWindow.measuredH = host.getMeasuredHeight();
        positionRail();
        if (!railWindow.add()) { railWindow = null; return; }
        host.setAlpha(0f);
        host.setTranslationX((right ? 1 : -1) * 18 * density);
        host.animate().alpha(1f).translationX(0f).setDuration(160).start();
    }

    private void styleRailButton(ImageButton b, boolean on) {
        b.setBackgroundResource(on ? R.drawable.bg_rail_btn_on : R.drawable.bg_rail_btn_off);
        b.setImageTintList(ColorStateList.valueOf(on ? 0xFFFFFFFF : 0xFFB4AAFF));
    }

    private int countActive() {
        int count = 0;
        try {
            for (UnifiedMod m : InbuiltModuleProvider.load(activity)) if (m.isEnabled()) count++;
            for (UnifiedMod m : ExternalModuleProvider.load(activity)) if (m.isEnabled()) count++;
        } catch (Exception ignored) {}
        return count;
    }

    private void positionRail() {
        if (railWindow == null || handleWindow == null) return;
        boolean right = onRight();
        int gap = (int) (6 * density);
        int handleW = handleWidthPx();
        railWindow.lp.x = right ? Math.max(0, screenWidth() - handleW - railWindow.measuredW - gap) : handleW + gap;
        int maxY = Math.max(0, screenHeight() - railWindow.measuredH - gap);
        railWindow.lp.y = Math.max(gap, Math.min(maxY, handleWindow.lp.y));
        if (railWindow.attached) railWindow.update();
    }

    private void onRailOutside() {
        // A touch outside is also what happens when the handle itself is tapped; remember it so the tap does not reopen the rail.
        lastOutsideDismiss = SystemClock.uptimeMillis();
        handler.post(() -> {
            if (popoverWindow != null && popoverWindow.attached) return;
            hideRail();
        });
    }

    private void hideRail() {
        hidePopover();
        if (railWindow != null) {
            railWindow.remove();
            railWindow = null;
        }
    }

    // ----------------------------------------------------------------- popover

    private void showPopover(UnifiedMod mod, View anchor) {
        hidePopover();
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_popover);
        box.setElevation(12 * density);
        int pad = (int) (12 * density);
        box.setPadding(pad, pad, pad, (int) (8 * density));

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(activity);
        icon.setImageResource(mod.getSource() == UnifiedMod.Source.INBUILT
                ? ModIconHelper.getModIcon(mod.getId()) : R.drawable.ic_modules);
        icon.setImageTintList(ColorStateList.valueOf(0xFFB4AAFF));
        icon.setPadding((int) (4 * density), (int) (4 * density), (int) (4 * density), (int) (4 * density));
        icon.setBackgroundResource(R.drawable.bg_overlay_icon_tile);
        header.addView(icon, new LinearLayout.LayoutParams((int) (26 * density), (int) (26 * density)));
        TextView name = new TextView(activity);
        name.setText(mod.getName());
        name.setTextColor(0xFFF2F4FA);
        name.setTextSize(13f);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setSingleLine(true);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nlp.leftMargin = (int) (8 * density);
        header.addView(name, nlp);
        TextView badge = new TextView(activity);
        badge.setText(mod.isEnabled() ? R.string.mod_status_enabled : R.string.mod_status_disabled);
        badge.setTextSize(9f);
        badge.setTypeface(null, android.graphics.Typeface.BOLD);
        badge.setTextColor(mod.isEnabled() ? 0xFF3EE6A0 : 0xFF7C8396);
        header.addView(badge);
        box.addView(header);

        ScrollView scroll = new ScrollView(activity);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                (int) Math.min(170 * density, screenHeight() * 0.45f));
        slp.topMargin = (int) (6 * density);
        box.addView(scroll, slp);
        ModConfigView.render(activity, content, mod, () -> {
            InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
            if (manager != null) manager.applyConfigurationChanges(mod.getId());
        });

        TextView all = new TextView(activity);
        all.setText(R.string.mod_menu_all_options);
        all.setTextColor(0xFFB4AAFF);
        all.setTextSize(11f);
        all.setTypeface(null, android.graphics.Typeface.BOLD);
        all.setGravity(Gravity.END);
        all.setPadding(0, (int) (8 * density), (int) (4 * density), (int) (4 * density));
        all.setOnClickListener(v -> openMenu(mod.getStableKey()));
        box.addView(all);

        FrameLayout host = new OutsideAwareFrame(activity, () -> handler.post(this::hideRail));
        host.addView(box, new FrameLayout.LayoutParams((int) (236 * density), ViewGroup.LayoutParams.WRAP_CONTENT));
        popoverWindow = new OverlayWindow(host, false);
        popoverWindow.lp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        host.measure(View.MeasureSpec.makeMeasureSpec((int) (236 * density), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int w = host.getMeasuredWidth(), h = host.getMeasuredHeight();
        int gap = (int) (8 * density);
        boolean right = onRight();
        int railLeft = railWindow != null ? railWindow.lp.x : handleWindow.lp.x;
        int railRight = railLeft + (railWindow != null ? railWindow.measuredW : 0);
        popoverWindow.lp.x = right ? Math.max(0, railLeft - w - gap) : railRight + gap;
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        popoverWindow.lp.y = Math.max(gap, Math.min(screenHeight() - h - gap, loc[1] - h / 2));
        if (!popoverWindow.add()) popoverWindow = null;
    }

    private void hidePopover() {
        if (popoverWindow != null) {
            popoverWindow.remove();
            popoverWindow = null;
        }
    }

    // --------------------------------------------------------------- full menu

    private void ensureMenu() {
        if (menuOverlay != null) return;
        menuOverlay = new ModMenuOverlay(activity);
        menuOverlay.setCallback(new ModMenuOverlay.ModMenuCallback() {
            @Override
            public void onModToggled(String modId, boolean enabled) {
                refreshCount();
            }

            @Override
            public void onButtonOpacityChanged(int opacity) {
                applyButtonOpacity();
            }

            @Override
            public void onHandleSettingsChanged() {
                applyHandleSettings();
            }
        });
    }

    private void openMenu(String optionsForStableKey) {
        hideRail();
        ensureMenu();
        if (optionsForStableKey != null) {
            menuOverlay.showModuleOptions(optionsForStableKey);
        } else if (menuOverlay.isShowing()) {
            menuOverlay.hide();
        } else {
            menuOverlay.show();
        }
    }

    private void applyConfigurationChanges(String modId) {
        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        if (overlayManager != null) overlayManager.applyConfigurationChanges(modId);
    }

    public void hide() {
        hideRail();
        if (menuOverlay != null) {
            menuOverlay.hide();
            menuOverlay = null;
        }
        if (!isShowing) return;
        final OverlayWindow window = handleWindow;
        handler.post(() -> {
            if (window != null) window.remove();
            handleView = null;
            handleWindow = null;
            isShowing = false;
        });
    }

    public void setVisibility(int visibility) {
        visible = visibility == View.VISIBLE;
        if (handleView != null) handleView.setVisibility(visibility);
        if (!visible) hideRail();
    }

    public boolean isShowing() {
        return isShowing;
    }

    public boolean isMenuShowing() {
        return menuOverlay != null && menuOverlay.isShowing();
    }

    public void hideMenu() {
        if (menuOverlay != null && menuOverlay.isShowing()) menuOverlay.hide();
    }

    // ----------------------------------------------------------------- helpers

    /** FrameLayout that reports touches outside its window (FLAG_WATCH_OUTSIDE_TOUCH). */
    private static class OutsideAwareFrame extends FrameLayout {
        private final Runnable onOutside;

        OutsideAwareFrame(Context context, Runnable onOutside) {
            super(context);
            this.onOutside = onOutside;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE && onOutside != null) onOutside.run();
            return super.onTouchEvent(event);
        }
    }

    /** A positioned overlay window with a root-view fallback when the window token is unavailable. */
    private class OverlayWindow {
        final View view;
        final WindowManager.LayoutParams lp;
        boolean attached = false;
        boolean fallback = false;
        int measuredW, measuredH;

        OverlayWindow(View view, boolean handle) {
            this.view = view;
            lp = new WindowManager.LayoutParams(
                    handle ? WindowManager.LayoutParams.WRAP_CONTENT : WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.token = activity.getWindow().getDecorView().getWindowToken();
        }

        boolean add() {
            try {
                windowManager.addView(view, lp);
                attached = true;
                return true;
            } catch (Exception e) {
                ViewGroup root = activity.findViewById(android.R.id.content);
                if (root == null) return false;
                FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                        lp.width, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
                p.leftMargin = lp.x;
                p.topMargin = lp.y;
                root.addView(view, p);
                fallback = true;
                attached = true;
                return true;
            }
        }

        void update() {
            if (!attached) return;
            try {
                if (!fallback) {
                    windowManager.updateViewLayout(view, lp);
                } else {
                    FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) view.getLayoutParams();
                    p.leftMargin = lp.x;
                    p.topMargin = lp.y;
                    p.width = lp.width;
                    view.setLayoutParams(p);
                }
            } catch (Exception ignored) {}
        }

        void remove() {
            if (!attached) return;
            attached = false;
            try {
                if (!fallback) {
                    windowManager.removeView(view);
                } else {
                    ViewGroup root = activity.findViewById(android.R.id.content);
                    if (root != null) root.removeView(view);
                }
            } catch (Exception ignored) {}
        }
    }
}
