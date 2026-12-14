package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewAnimationUtils;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;

import java.util.ArrayList;
import java.util.List;

/**
 * "Bloom" motion of the mod menu. The panel grows out of the Nobiam logo that was tapped, as a
 * circular reveal that is centred on the logo, while the panel itself settles from 90% to 100%
 * around the same point. A thin accent ring leaves the logo, then the rail, the section header
 * and the module tiles arrive in a short diagonal wave. Closing runs the reveal backwards and
 * folds the panel into the logo again.
 *
 * Only transforms, a circular clip and the scrim colour are animated: no blur, no layers for
 * the whole panel, so it stays cheap on top of the running game.
 */
final class MenuMotion {
    static final int OPEN_MS = 440;
    static final int CLOSE_MS = 240;
    private static final int RING_MS = 520;
    /** Content appears when the circle passes it: delay = WAVE_START + distance-from-logo * WAVE_SPREAD. */
    private static final int WAVE_START_MS = 60;
    private static final int WAVE_SPREAD_MS = 240;
    private static final int RING_COLOR = 0xFFA9D68B;

    private static final int[] RAIL_ROWS = {
            R.id.filter_all, R.id.filter_favorites, R.id.filter_enabled, R.id.nav_hud_editor, R.id.nav_settings
    };

    private final Context context;
    private final float density;
    private final Interpolator settle = new PathInterpolator(0.3f, 0.25f, 0.2f, 1f);
    private final Interpolator rise = new DecelerateInterpolator(1.6f);
    private final List<View> touched = new ArrayList<>();
    private AnimatorSet running;
    private View ring;
    private Runnable pendingEnd;

    MenuMotion(Context context) {
        this.context = context;
        this.density = context.getResources().getDisplayMetrics().density;
    }

    /** Hides the panel and the scrim until the opening animation has measured everything. */
    void prepare(View root, View shell) {
        shell.setVisibility(View.INVISIBLE);
        Drawable scrim = root.getBackground();
        if (scrim != null) scrim.mutate().setAlpha(0);
    }

    /**
     * Starts the opening animation just before the first frame is drawn, so the panel never
     * flashes at full size. origin is the logo centre in screen pixels (or null).
     */
    void open(final View root, final View shell, final int[] origin, final float originRadiusPx) {
        cancel();
        final ViewTreeObserver observer = root.getViewTreeObserver();
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                ViewTreeObserver current = root.getViewTreeObserver();
                if (current.isAlive()) current.removeOnPreDrawListener(this);
                try {
                    start(root, shell, origin, originRadiusPx);
                } catch (RuntimeException e) {
                    restore(root, shell);
                }
                return false; // redraw once with the initial animation state applied
            }
        });
        // Safety net: never leave the menu invisible if the animation could not start.
        root.postDelayed(() -> {
            if (shell.getVisibility() == View.INVISIBLE && running == null) restore(root, shell);
        }, 900);
    }

    private void start(View root, View shell, int[] origin, float originRadiusPx) {
        int w = shell.getWidth();
        int h = shell.getHeight();
        if (w <= 0 || h <= 0) {
            restore(root, shell);
            return;
        }
        float[] c = revealCenter(shell, origin, w, h);
        float startRadius = origin != null ? Math.max(originRadiusPx, 8 * density) : 24 * density;
        float endRadius = (float) Math.hypot(Math.max(c[0], w - c[0]), Math.max(c[1], h - c[1]));

        touched.clear();
        List<Animator> all = new ArrayList<>();

        // 1. The panel: circular reveal + settle around the logo.
        shell.setPivotX(c[0]);
        shell.setPivotY(c[1]);
        shell.setScaleX(0.9f);
        shell.setScaleY(0.9f);
        touched.add(shell);
        Animator reveal = ViewAnimationUtils.createCircularReveal(shell, Math.round(c[0]), Math.round(c[1]), startRadius, endRadius);
        reveal.setDuration(OPEN_MS);
        reveal.setInterpolator(settle);
        all.add(reveal);
        ObjectAnimator grow = ObjectAnimator.ofPropertyValuesHolder(shell,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0.9f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.9f, 1f));
        grow.setDuration(OPEN_MS);
        grow.setInterpolator(new OvershootInterpolator(0.7f));
        all.add(grow);

        // 2. Scrim.
        Animator scrim = scrimAnimator(root, 0, 255, 240);
        if (scrim != null) all.add(scrim);

        // 3. The wave of content.
        View brand = shell.findViewById(R.id.hud_brand);
        if (brand != null && brand.getParent() instanceof View) {
            all.add(arrive((View) brand.getParent(), WAVE_START_MS, 0f, -6f, 220));
        }
        int[] shellAt = new int[2];
        shell.getLocationOnScreen(shellAt);
        for (int id : RAIL_ROWS) {
            View row = shell.findViewById(id);
            if (row != null && row.getVisibility() == View.VISIBLE) {
                all.add(arrive(row, waveDelay(row, shellAt, c, endRadius), -14f, 0f, 240));
            }
        }
        View bar = shell.findViewById(R.id.filter_bar);
        if (bar != null && bar.getVisibility() == View.VISIBLE) all.add(arrive(bar, WAVE_START_MS + 30, 0f, -4f, 220));
        addTiles(shell, shellAt, c, endRadius, all);

        // 4. The ring that leaves the logo.
        if (origin != null) addRing(root, origin, originRadiusPx, all);

        shell.setVisibility(View.VISIBLE);
        AnimatorSet set = new AnimatorSet();
        set.playTogether(all);
        set.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                resetTouched();
                removeRing();
                if (running == animation) running = null;
            }
        });
        running = set;
        set.start();
    }

    /** How far the circle still has to travel before it reaches this view, as a start delay. */
    private long waveDelay(View v, int[] shellAt, float[] c, float endRadius) {
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        float x = at[0] - shellAt[0] + v.getWidth() / 2f;
        float y = at[1] - shellAt[1] + v.getHeight() / 2f;
        float d = (float) Math.hypot(x - c[0], y - c[1]) / Math.max(1f, endRadius);
        return WAVE_START_MS + Math.round(Math.min(1f, d) * WAVE_SPREAD_MS);
    }

    private void addTiles(View shell, int[] shellAt, float[] c, float endRadius, List<Animator> out) {
        RecyclerView grid = shell.findViewById(R.id.mods_grid_recycler);
        if (grid == null || grid.getVisibility() != View.VISIBLE) return;
        for (int i = 0; i < grid.getChildCount(); i++) {
            View tile = grid.getChildAt(i);
            long delay = waveDelay(tile, shellAt, c, endRadius) + 40;
            tile.setAlpha(0f);
            tile.setTranslationY(10 * density);
            tile.setScaleX(0.94f);
            tile.setScaleY(0.94f);
            touched.add(tile);
            ObjectAnimator a = ObjectAnimator.ofPropertyValuesHolder(tile,
                    PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f),
                    PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 10 * density, 0f),
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 0.94f, 1f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.94f, 1f));
            a.setStartDelay(delay);
            a.setDuration(260);
            a.setInterpolator(rise);
            out.add(a);
        }
    }

    private Animator arrive(View v, long delay, float dxDp, float dyDp, long duration) {
        v.setAlpha(0f);
        v.setTranslationX(dxDp * density);
        v.setTranslationY(dyDp * density);
        touched.add(v);
        ObjectAnimator a = ObjectAnimator.ofPropertyValuesHolder(v,
                PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f),
                PropertyValuesHolder.ofFloat(View.TRANSLATION_X, dxDp * density, 0f),
                PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, dyDp * density, 0f));
        a.setStartDelay(delay);
        a.setDuration(duration);
        a.setInterpolator(rise);
        return a;
    }

    private void addRing(View root, int[] origin, float originRadiusPx, List<Animator> out) {
        if (!(root instanceof FrameLayout)) return;
        float radius = Math.max(originRadiusPx, 12 * density);
        int size = Math.round(radius * 2);
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        View v = new View(context);
        GradientDrawable stroke = new GradientDrawable();
        stroke.setShape(GradientDrawable.OVAL);
        stroke.setColor(0x00000000);
        stroke.setStroke(Math.round(2 * density), RING_COLOR);
        v.setBackground(stroke);
        v.setClickable(false);
        v.setFocusable(false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.leftMargin = Math.round(origin[0] - at[0] - radius);
        lp.topMargin = Math.round(origin[1] - at[1] - radius);
        ((FrameLayout) root).addView(v, lp);
        ring = v;
        v.setAlpha(0.7f);
        ObjectAnimator a = ObjectAnimator.ofPropertyValuesHolder(v,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 4.2f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 4.2f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.7f, 0f));
        a.setDuration(RING_MS);
        a.setInterpolator(new DecelerateInterpolator(1.4f));
        out.add(a);
    }

    /**
     * Runs the reveal backwards: the panel folds into the logo. Returns false when the
     * animation cannot run, in which case the caller falls back to a plain fade.
     */
    boolean close(final View root, final View shell, int[] origin, float originRadiusPx, final Runnable end) {
        int w = shell.getWidth();
        int h = shell.getHeight();
        if (w <= 0 || h <= 0 || !shell.isAttachedToWindow()) return false;
        try {
            cancel();
            float[] c = revealCenter(shell, origin, w, h);
            float startRadius = origin != null ? Math.max(originRadiusPx, 8 * density) : 24 * density;
            float endRadius = (float) Math.hypot(Math.max(c[0], w - c[0]), Math.max(c[1], h - c[1]));
            touched.clear();
            touched.add(shell);
            shell.setPivotX(c[0]);
            shell.setPivotY(c[1]);

            List<Animator> all = new ArrayList<>();
            Animator fold = ViewAnimationUtils.createCircularReveal(shell, Math.round(c[0]), Math.round(c[1]), endRadius, startRadius);
            fold.setDuration(CLOSE_MS);
            fold.setInterpolator(new AccelerateInterpolator(1.3f));
            all.add(fold);
            ObjectAnimator shrink = ObjectAnimator.ofPropertyValuesHolder(shell,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 0.92f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 0.92f));
            shrink.setDuration(CLOSE_MS);
            shrink.setInterpolator(new AccelerateInterpolator(1.3f));
            all.add(shrink);
            Animator scrim = scrimAnimator(root, 255, 0, CLOSE_MS);
            if (scrim != null) all.add(scrim);

            pendingEnd = end;
            AnimatorSet set = new AnimatorSet();
            set.playTogether(all);
            set.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    shell.setVisibility(View.INVISIBLE);
                    resetTouched();
                    if (running == animation) running = null;
                    runPendingEnd();
                }
            });
            running = set;
            set.start();
            return true;
        } catch (RuntimeException e) {
            pendingEnd = null;
            return false;
        }
    }

    void cancel() {
        AnimatorSet current = running;
        running = null;
        if (current != null) current.cancel();
        resetTouched();
        removeRing();
    }

    private void runPendingEnd() {
        Runnable end = pendingEnd;
        pendingEnd = null;
        if (end != null) end.run();
    }

    private Animator scrimAnimator(View root, int from, int to, long duration) {
        final Drawable scrim = root.getBackground();
        if (scrim == null) return null;
        scrim.mutate();
        ValueAnimator a = ValueAnimator.ofInt(from, to);
        a.setDuration(duration);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(animation -> scrim.setAlpha((Integer) animation.getAnimatedValue()));
        return a;
    }

    /** Reveal centre in the panel's own coordinates: the logo centre, clamped to the panel. */
    private float[] revealCenter(View shell, int[] origin, int w, int h) {
        if (origin == null) return new float[]{w / 2f, h / 2f};
        int[] at = new int[2];
        shell.getLocationOnScreen(at);
        float x = Math.max(0, Math.min(w, origin[0] - at[0]));
        float y = Math.max(0, Math.min(h, origin[1] - at[1]));
        return new float[]{x, y};
    }

    private void resetTouched() {
        for (View v : touched) {
            v.setAlpha(1f);
            v.setTranslationX(0f);
            v.setTranslationY(0f);
            v.setScaleX(1f);
            v.setScaleY(1f);
        }
        touched.clear();
    }

    private void removeRing() {
        View v = ring;
        ring = null;
        if (v != null && v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
    }

    private void restore(View root, View shell) {
        shell.setVisibility(View.VISIBLE);
        shell.setScaleX(1f);
        shell.setScaleY(1f);
        Drawable scrim = root.getBackground();
        if (scrim != null) scrim.mutate().setAlpha(255);
    }
}
