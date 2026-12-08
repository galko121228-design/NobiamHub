package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;

/** Two-line stat chip text: small muted label above a large value (FPS / CPS / PING). */
final class StatChip {
    private static final int LABEL_COLOR = 0xFF7C8396;
    private static final int VALUE_COLOR = 0xFFF2F4FA;

    private StatChip() {}

    static CharSequence compose(String label, CharSequence value) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(label);
        sb.setSpan(new ForegroundColorSpan(LABEL_COLOR), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new RelativeSizeSpan(0.66f), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append('\n');
        int start = sb.length();
        sb.append(value);
        sb.setSpan(new RelativeSizeSpan(1.4f), start, sb.length(), Spanned.SPAN_INCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), start, sb.length(), Spanned.SPAN_INCLUSIVE_EXCLUSIVE);
        // Keep the number white unless the caller already colored it (ping state).
        ForegroundColorSpan[] existing = sb.getSpans(start, sb.length(), ForegroundColorSpan.class);
        if (existing.length == 0) {
            sb.setSpan(new ForegroundColorSpan(VALUE_COLOR), start, sb.length(), Spanned.SPAN_INCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }
}
