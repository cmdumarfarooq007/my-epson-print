package me.print.ui;

import android.view.View;
import androidx.appcompat.widget.TooltipCompat;

/**
 * Attaches native Android long-press tooltip text (TooltipCompat) and matching
 * accessibility contentDescription labels cleanly and null-safely.
 *
 * Do NOT use on views that already have a custom OnLongClickListener so existing
 * long-press gestures keep working without conflict.
 */
public final class UiTooltips {

    private UiTooltips() {}

    public static void set(View view, String text) {
        if (view == null || text == null || text.isEmpty()) return;
        TooltipCompat.setTooltipText(view, text);
        view.setContentDescription(text);
    }
}
