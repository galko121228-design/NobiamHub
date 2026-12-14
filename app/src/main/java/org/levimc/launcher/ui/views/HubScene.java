package org.levimc.launcher.ui.views;
import android.content.Context;
import android.graphics.*;
import android.util.AttributeSet;
import android.view.View;
import android.widget.LinearLayout;
import java.util.*;
/** Sky, pixel clouds and voxel island behind every hub screen. */
public class HubScene extends View {
    private static Bitmap blur; private static final int K = 24;
    public HubScene(Context c, AttributeSet a) { super(c, a); }
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w < K || h < K || getTag() != null && !"bare".equals(getTag())) return;
        Bitmap b = Bitmap.createBitmap(w / 8, h / 8, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b); c.scale(1 / 8f, 1 / 8f); paint(c, w, h, getTag() == null);
        blur = Bitmap.createScaledBitmap(b, w / K, h / K, true);
    }
    @Override protected void onDraw(Canvas c) {
        Object tag = getTag();
        if (tag == null || "bare".equals(tag)) paint(c, getWidth(), getHeight(), tag == null);
        else art(c, tag.toString(), getWidth(), getHeight());
    }
    /** "island", a single block ("g", "y", "r", "l") or a block cluster ("cy", "cr"). */
    private static void art(Canvas c, String tag, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (tag.equals("island")) {
            float s = Math.min(w / 17f, h / 15f);
            island(c, p, w / 2f - s / 2, (h - 15 * s) / 2 + 3.5f * s, s);
        } else if (tag.length() == 1) {
            float s = Math.min(w, h) / 2f;
            cube(c, p, w / 2f, h / 2f - s / 2, s, tag.charAt(0));
        } else {
            boolean y = tag.charAt(1) == 'y'; float s = Math.min(w, h) / 4f, x = w / 2f, top = h / 2f - s / 2;
            cube(c, p, x, top, s, tag.charAt(1));
            cube(c, p, x - s, top + s / 2, s, y ? 'w' : 'k');
            cube(c, p, x + s, top + s / 2, s, y ? 'g' : 'd');
            cube(c, p, x, top - s, s, y ? 'r' : 'y');
        }
    }
    public static android.graphics.drawable.Drawable drawable(android.content.res.Resources res, String tag, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.setDensity(res.getDisplayMetrics().densityDpi);
        art(new Canvas(b), tag, w, h);
        return new android.graphics.drawable.BitmapDrawable(res, b);
    }
    private static void cube(Canvas c, Paint p, float x, float y, float s, char k) {
        int col = color(k);
        face(c, p, col, 1f, x, y - s / 2, x + s, y, x, y + s / 2, x - s, y);
        face(c, p, col, .77f, x - s, y, x, y + s / 2, x, y + s * 1.5f, x - s, y + s);
        face(c, p, col, .62f, x, y + s / 2, x + s, y, x + s, y + s, x, y + s * 1.5f);
    }
    private static void paint(Canvas c, int w, int h, boolean land) {
        Paint p = new Paint();
        c.drawColor(0xFF93B9D2);
        float u = h / 780f;
        p.setColor(0xFFD3D9DD);
        for (float[] k : new float[][]{{.467f, 48}, {.894f, 173}, {.379f, 694}}) {
            float x = k[0] * w, y = k[1] * u;
            c.drawRect(x, y, x + 203 * u, y + 35 * u, p); c.drawRect(x + 48 * u, y - 29 * u, x + 160 * u, y, p);
        }
        if (land) island(c, p, w * .70f, 250 * u, 38 * u);
    }
    private static void island(Canvas c, Paint p, float cx, float cy, float s) {
        Map<List<Integer>, Character> v = new HashMap<>();
        for (int x = 0; x < 8; x++) for (int y = 0; y < 8; y++) {
            put(v, x, y, 0, x >= 5 && y >= 2 && y <= 6 ? 'w' : (y == 5 && x < 5) ? 'o' : 'g');
            put(v, x, y, -1, 'd');
            if (x > 0 && x < 7 && y > 0 && y < 7) put(v, x, y, -2, 'd');
        }
        for (int x = 1; x < 4; x++) { for (int y = 1; y < 3; y++) { put(v, x, y, 1, 'y'); put(v, x, y, 2, 'y'); put(v, x, y, 3, 'r'); } put(v, x, 1, 4, 'r'); }
        for (int[] t : new int[][]{{1, 6}, {6, 0}}) {
            put(v, t[0], t[1], 1, 'k');
            for (int a = -1; a < 2; a++) for (int b = -1; b < 2; b++) { put(v, t[0] + a, t[1] + b, 2, 'l'); if (a == 0 || b == 0) put(v, t[0] + a, t[1] + b, 3, 'l'); }
        }
        for (int z = -1; z > -5; z--) put(v, 8, 4, z, 'w');
        List<List<Integer>> keys = new ArrayList<>(v.keySet());
        keys.sort(Comparator.<List<Integer>>comparingInt(k -> k.get(0) + k.get(1) + k.get(2)).thenComparingInt(k -> k.get(2)));
        for (List<Integer> k : keys) {
            float x = cx + (k.get(0) - k.get(1)) * s, y = cy + (k.get(0) + k.get(1)) * s / 2 - k.get(2) * s;
            int col = color(v.get(k));
            face(c, p, col, 1f, x, y - s / 2, x + s, y, x, y + s / 2, x - s, y);
            face(c, p, col, .77f, x - s, y, x, y + s / 2, x, y + s * 1.5f, x - s, y + s);
            face(c, p, col, .62f, x, y + s / 2, x + s, y, x + s, y + s, x, y + s * 1.5f);
        }
    }
    private static void put(Map<List<Integer>, Character> v, int x, int y, int z, char c) { v.put(Arrays.asList(x, y, z), c); }
    private static int color(char c) {
        switch (c) { case 'g': return 0x68A843; case 'w': return 0x3B8CC9; case 'o': return 0xB88F5A; case 'd': return 0x7A5338;
            case 'y': return 0xD9B34A; case 'r': return 0xBB4A37; case 'k': return 0x6B4A31; default: return 0x37853C; }
    }
    private static void face(Canvas c, Paint p, int rgb, float f, float... q) {
        p.setColor(Color.rgb((int) (Color.red(rgb) * f), (int) (Color.green(rgb) * f), (int) (Color.blue(rgb) * f)));
        Path path = new Path(); path.moveTo(q[0], q[1]);
        for (int i = 2; i < q.length; i += 2) path.lineTo(q[i], q[i + 1]);
        c.drawPath(path, p);
    }
    /** Liquid glass panel: blurred scene, blue tint and a light rim. */
    public static class Glass extends LinearLayout {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        public Glass(Context c, AttributeSet a) { super(c, a); setWillNotDraw(false); }
        @Override protected void onDraw(Canvas c) {
            float d = 1.5f, r = Math.min(44, getHeight() / 2f);
            RectF box = new RectF(d, d, getWidth() - d, getHeight() - d);
            Path clip = new Path(); clip.addRoundRect(box, r, r, Path.Direction.CW);
            c.save(); c.clipPath(clip);
            if (blur != null) { int[] at = new int[2];
                for (View v = this; v.getId() != org.levimc.launcher.R.id.hub_root && v.getParent() instanceof View; v = (View) v.getParent()) { at[0] += v.getLeft(); at[1] += v.getTop(); }
                c.drawBitmap(blur, null, new RectF(-at[0], -at[1], blur.getWidth() * K - at[0], blur.getHeight() * K - at[1]), p); }
            c.drawColor(0xD6365672); c.restore();
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * d);
            p.setShader(new LinearGradient(0, 0, getWidth(), getHeight(), new int[]{0x99FFFFFF, 0x22FFFFFF, 0x55FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRoundRect(box, r, r, p); p.setShader(null); p.setStyle(Paint.Style.FILL);
        }
    }
}
