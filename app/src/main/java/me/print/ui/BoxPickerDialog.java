package me.print.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Classy, boxy white popup picker modeled after Epson iPrint's clean list style:
 * - Sharp 4dp corners, pure #FFFFFF background (no Material You lavender tint)
 * - Navy #002B80 title header with thin 2dp navy underline and close button
 * - Crisp 1dp #E0E4EA dividers, bold black labels, and a right-aligned checkmark
 *   on the currently selected option.
 */
public final class BoxPickerDialog {

    public interface OnPickListener {
        void onPick(int index);
    }

    private static final int COLOR_NAVY = Color.parseColor("#002B80");
    private static final int COLOR_BORDER = Color.parseColor("#CBD5E1");
    private static final int COLOR_DIVIDER = Color.parseColor("#E0E4EA");
    private static final int COLOR_SELECTED_BG = Color.parseColor("#F2F6FC");
    private static final int COLOR_TEXT = Color.parseColor("#111827");
    private static final int COLOR_MUTED = Color.parseColor("#6B7280");
    private static final int COLOR_RIPPLE = Color.parseColor("#E2E8F5");

    private BoxPickerDialog() {}

    public static Dialog show(Activity activity, String title, String[] options,
                              int selectedIndex, OnPickListener listener) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()
                || options == null || options.length == 0) return null;

        float d = activity.getResources().getDisplayMetrics().density;
        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        // Outer boxy white card with crisp 4dp corners and subtle border
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(4f * d);
        cardBg.setStroke((int) Math.max(1f, d), COLOR_BORDER);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBg);
        card.setClipToOutline(true);

        // Header bar
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Color.WHITE);
        header.setPadding((int) (18 * d), (int) (14 * d), (int) (12 * d), (int) (14 * d));

        TextView titleView = new TextView(activity);
        titleView.setText(title);
        titleView.setTextColor(COLOR_NAVY);
        titleView.setTextSize(18f);
        titleView.setTypeface(null, Typeface.BOLD);
        header.addView(titleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = new TextView(activity);
        closeBtn.setText("✕");
        closeBtn.setTextColor(COLOR_MUTED);
        closeBtn.setTextSize(17f);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding((int) (10 * d), (int) (4 * d), (int) (10 * d), (int) (4 * d));
        closeBtn.setClickable(true);
        closeBtn.setFocusable(true);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        header.addView(closeBtn);
        card.addView(header);

        // Thin navy divider under header
        View navyRule = new View(activity);
        navyRule.setBackgroundColor(COLOR_NAVY);
        card.addView(navyRule, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) Math.max(2f, 2f * d)));

        // Scrollable options list
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackgroundColor(Color.WHITE);

        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            final boolean isSelected = (i == selectedIndex);

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight((int) (52 * d));
            row.setPadding((int) (18 * d), (int) (13 * d), (int) (18 * d), (int) (13 * d));

            ColorDrawable baseBg = new ColorDrawable(isSelected ? COLOR_SELECTED_BG : Color.WHITE);
            row.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(COLOR_RIPPLE), baseBg, null));
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> {
                dialog.dismiss();
                if (listener != null) listener.onPick(idx);
            });

            TextView label = new TextView(activity);
            label.setText(options[i]);
            label.setTextColor(isSelected ? COLOR_NAVY : COLOR_TEXT);
            label.setTextSize(15.5f);
            label.setTypeface(null, Typeface.BOLD);
            row.addView(label, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (isSelected) {
                TextView check = new TextView(activity);
                check.setText("✓");
                check.setTextColor(COLOR_NAVY);
                check.setTextSize(19f);
                check.setTypeface(null, Typeface.BOLD);
                check.setPadding((int) (12 * d), 0, 0, 0);
                row.addView(check);
            }

            list.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            if (i < options.length - 1) {
                View divider = new View(activity);
                divider.setBackgroundColor(COLOR_DIVIDER);
                list.addView(divider, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, (int) Math.max(1f, d)));
            }
        }

        scroll.addView(list);
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(card);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            int width = Math.min((int) (dm.widthPixels * 0.88f), (int) (440 * d));
            int maxHeight = (int) (dm.heightPixels * (dm.widthPixels > dm.heightPixels ? 0.82f : 0.70f));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setElevation(10f * d);
            card.post(() -> {
                if (dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed()
                        && card.getHeight() > maxHeight && window != null) {
                    scroll.setLayoutParams(new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
                    window.setLayout(width, maxHeight);
                    card.requestLayout();
                }
            });
        }
        dialog.show();
        return dialog;
    }
}
