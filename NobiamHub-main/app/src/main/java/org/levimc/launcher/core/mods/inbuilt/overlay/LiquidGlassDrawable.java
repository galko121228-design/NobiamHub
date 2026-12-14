package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Black "liquid glass" plate for the HUD panel. Pure Canvas work (gradients and strokes, no blur
 * or offscreen buffers), so it costs next to nothing per frame:
 * translucent dark body, soft glow along the inner bezel, top sheen, and a specular rim that is
 * bright at the top-left / bottom-right corners and dim in between.
 */
final class LiquidGlassDrawable extends Drawable {
    private final float radius;
    private final float density;
    private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimInner = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editor = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF tmp = new RectF();
    private final Path clip = new Path();
    private boolean editorMode;
    private static final int COLS = 48, ROWS = 16;
    private final float[] mesh = new float[(COLS + 1) * (ROWS + 1) * 2];
    private final Paint backdropPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private Bitmap backdrop;
    private int alpha = 255;

    LiquidGlassDrawable(float radiusPx, float density) {
        this.radius = radiusPx;
        this.density = density;
        glow.setStyle(Paint.Style.STROKE);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.4f * density);
        rimInner.setStyle(Paint.Style.STROKE);
        rimInner.setStrokeWidth(1f * density);
        editor.setStyle(Paint.Style.STROKE);
        editor.setStrokeWidth(2f * density);
        editor.setColor(0x66FFFFFF);
        editorFill.setColor(0x33FFFFFF);
        ColorMatrix saturation = new ColorMatrix();
        saturation.setSaturation(1.5f);
        backdropPaint.setColorFilter(new ColorMatrixColorFilter(saturation));
    }

    void setBackdrop(Bitmap bitmap) {
        backdrop = bitmap;
        invalidateSelf();
    }

    /** Where a source coordinate lands: identity in the middle, squeezed (lens-like) at both edges. */
    private static float bend(float s, float size, float pad, float band) {
        if (s > size / 2f) return size - bend(size - s, size, pad, band);
        if (s >= band) return s;
        float t = (s + pad) / (band + pad);
        float m0 = 0.3f, m1 = (band + pad) / band;
        return band * (m0 * t * (1 - t) * (1 - t) + t * t * (3 - 2 * t) + m1 * t * t * (t - 1));
    }

    private void buildMesh(float w, float h) {
        float pad = GlassBackdrop.PAD_DP * density;
        float bandX = Math.min(18f * density, w / 3f);
        float bandY = Math.min(12f * density, h / 3f);
        int i = 0;
        for (int y = 0; y <= ROWS; y++) {
            float sy = -pad + (h + 2 * pad) * y / ROWS;
            for (int x = 0; x <= COLS; x++) {
                float sx = -pad + (w + 2 * pad) * x / COLS;
                mesh[i++] = bend(sx, w, pad, bandX);
                mesh[i++] = bend(sy, h, pad, bandY);
            }
        }
    }

    void setEditorMode(boolean active) {
        if (editorMode == active) return;
        editorMode = active;
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(@NonNull Rect bounds) {
        float w = bounds.width();
        float h = bounds.height();
        rect.set(0, 0, w, h);
        clip.reset();
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
        buildMesh(w, h);

        body.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0xA6101624, 0xB3080B12, 0xBF05070C}, new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP));
        sheen.setShader(new LinearGradient(0, 0, 0, h * 0.55f,
                0x3CFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        // Diagonal specular rim: strong at the top-left and bottom-right corners.
        rim.setShader(new LinearGradient(0, 0, w, h,
                new int[]{0xF2FFFFFF, 0x55FFFFFF, 0x38FFFFFF, 0xCCFFFFFF},
                new float[]{0f, 0.34f, 0.7f, 1f}, Shader.TileMode.CLAMP));
        rimInner.setShader(new LinearGradient(0, 0, w, h,
                new int[]{0x78FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x4CFFFFFF},
                new float[]{0f, 0.3f, 0.72f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        if (rect.isEmpty()) return;
        int save = canvas.save();
        canvas.clipPath(clip);
        if (backdrop != null) {
            backdropPaint.setAlpha(alpha);
            canvas.drawBitmapMesh(backdrop, COLS, ROWS, mesh, 0, null, 0, backdropPaint);
            canvas.drawColor(0x55080C16); // light tint keeps white text readable
        } else {
            body.setAlpha(alpha);
            canvas.drawRoundRect(rect, radius, radius, body);
        }
        if (editorMode) {
            canvas.drawRoundRect(rect, radius, radius, editorFill);
        }
        canvas.drawRoundRect(rect, radius, radius, sheen);

        // Bezel glow: three widening, fading strokes read as a soft inner light.
        float[] widths = {1.2f, 2.6f, 4.2f};
        int[] alphas = {0x2A, 0x18, 0x0C};
        float inset = 0.7f * density;
        RectF r = tmp;
        r.set(inset, inset, rect.width() - inset, rect.height() - inset);
        for (int i = 0; i < widths.length; i++) {
            glow.setShader(null);
            glow.setColor(0xFFFFFF);
            glow.setAlpha(alphas[i]);
            glow.setStrokeWidth(widths[i] * density);
            canvas.drawRoundRect(r, radius - inset, radius - inset, glow);
        }
        canvas.restoreToCount(save);

        float half = rim.getStrokeWidth() / 2f;
        RectF outer = tmp;
        outer.set(half, half, rect.width() - half, rect.height() - half);
        canvas.drawRoundRect(outer, radius - half, radius - half, rim);
        float in = 2.4f * density;
        RectF inner = tmp;
        inner.set(in, in, rect.width() - in, rect.height() - in);
        canvas.drawRoundRect(inner, Math.max(1f, radius - in), Math.max(1f, radius - in), rimInner);
        if (editorMode) {
            tmp.set(half, half, rect.width() - half, rect.height() - half);
            canvas.drawRoundRect(tmp, radius - half, radius - half, editor);
        }
    }

    @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
    @Override public void setColorFilter(@Nullable ColorFilter colorFilter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
