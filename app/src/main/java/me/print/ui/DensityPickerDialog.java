package me.print.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import me.print.print.PrintDensityHelper;

/**
 * Epson LCD-inspired Density picker dialog:
 * - Header bar: Cancel | Density | OK
 * - Quick preset toggle row: Low (-2) | Standard (±0) | High (+2)
 * - Manual 9-dot bar (-4 .. ±0 .. +4) with light/dark page icons, center triangle markers,
 *   and (-) / (+) step buttons.
 */
public final class DensityPickerDialog {
    public interface Listener {
        void onSelected(int densityLevel);
    }

    private static final int COLOR_NAVY = 0xFF002B80;
    private static final int COLOR_BORDER = 0xFFCBD5E1;
    private static final int COLOR_SOFT_BG = 0xFFF3F5F9;
    private static final int COLOR_TEXT = 0xFF111827;
    private static final int COLOR_MUTED = 0xFF6B7280;

    // 9 dots from -4 (very light blue-gray) to +4 (deep solid navy), matching the printer LCD
    private static final int[] DOT_COLORS = new int[]{
            0xFFD4DEEE, // -4
            0xFFAFC1E2, // -3
            0xFF839FD3, // -2 (Low)
            0xFF567AC0, // -1
            0xFF2B54A3, //  0 (Standard)
            0xFF1A4292, // +1
            0xFF002B80, // +2 (High)
            0xFF002066, // +3
            0xFF001447  // +4
    };

    private DensityPickerDialog() {}

    public static void show(Activity activity, int initialLevel, Listener listener) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        float d = activity.getResources().getDisplayMetrics().density;
        final int[] level = new int[]{PrintDensityHelper.clamp(initialLevel)};

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(10f * d);
        cardBg.setStroke((int) Math.max(1f, d), COLOR_BORDER);
        card.setBackground(cardBg);
        card.setClipToOutline(true);

        // Header bar: Cancel | Density | OK
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Color.WHITE);
        header.setPadding((int) (12 * d), (int) (10 * d), (int) (12 * d), (int) (10 * d));

        TextView btnCancel = makePillButton(activity, d, "Cancel", false);
        TextView title = new TextView(activity);
        title.setText("Density");
        title.setTextColor(COLOR_NAVY);
        title.setTextSize(17.5f);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        TextView btnOk = makePillButton(activity, d, "OK", true);

        header.addView(btnCancel);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(btnOk);
        card.addView(header);

        // Thin navy divider rule under header
        View rule = new View(activity);
        rule.setBackgroundColor(COLOR_NAVY);
        card.addView(rule, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) Math.max(2f, 2f * d)));

        // Content area (soft cool tint echoing the printer LCD)
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(COLOR_SOFT_BG);
        body.setPadding((int) (14 * d), (int) (16 * d), (int) (14 * d), (int) (20 * d));

        // 1. Quick presets row: Low | Standard | High
        LinearLayout presetRow = new LinearLayout(activity);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetRow.setGravity(Gravity.CENTER);
        GradientDrawable presetWrapBg = new GradientDrawable();
        presetWrapBg.setColor(0xFFE5EAF2);
        presetWrapBg.setCornerRadius(8f * d);
        presetRow.setBackground(presetWrapBg);
        int pPad = (int) (3 * d);
        presetRow.setPadding(pPad, pPad, pPad, pPad);

        TextView tabLow = makePresetTab(activity, d, "Low (-2)");
        TextView tabStd = makePresetTab(activity, d, "Standard (±0)");
        TextView tabHigh = makePresetTab(activity, d, "High (+2)");
        presetRow.addView(tabLow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        presetRow.addView(tabStd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        presetRow.addView(tabHigh, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(presetRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Icons + live value row: [Light Page]   ±0   [Dark Page]
        LinearLayout valueRow = new LinearLayout(activity);
        valueRow.setOrientation(LinearLayout.HORIZONTAL);
        valueRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = (int) (18 * d);

        FrameLayout lightWrap = new FrameLayout(activity);
        DensityPageIconView lightIcon = new DensityPageIconView(activity, false);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams((int) (40 * d), (int) (44 * d), Gravity.CENTER);
        lightWrap.addView(lightIcon, ilp);

        TextView txtVal = new TextView(activity);
        txtVal.setTextSize(20f);
        txtVal.setTypeface(null, Typeface.BOLD);
        txtVal.setTextColor(COLOR_NAVY);
        txtVal.setGravity(Gravity.CENTER);

        FrameLayout darkWrap = new FrameLayout(activity);
        DensityPageIconView darkIcon = new DensityPageIconView(activity, true);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams((int) (40 * d), (int) (44 * d), Gravity.CENTER);
        darkWrap.addView(darkIcon, dlp);

        valueRow.addView(lightWrap, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        valueRow.addView(txtVal, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        valueRow.addView(darkWrap, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(valueRow, vlp);

        // 3. Manual 9-dot bar: (-)  [ o o o o ▼●▲ o o o o ]  (+)
        LinearLayout sliderRow = new LinearLayout(activity);
        sliderRow.setOrientation(LinearLayout.HORIZONTAL);
        sliderRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = (int) (14 * d);

        TextView btnMinus = makeCircleStepBtn(activity, d, "−");
        TextView btnPlus = makeCircleStepBtn(activity, d, "+");
        UiTooltips.set(btnMinus, "Lighter density");
        UiTooltips.set(btnPlus, "Darker density");

        LinearLayout dotsContainer = new LinearLayout(activity);
        dotsContainer.setOrientation(LinearLayout.HORIZONTAL);
        dotsContainer.setGravity(Gravity.CENTER);

        final DensityDotView[] dotViews = new DensityDotView[9];
        for (int i = 0; i < 9; i++) {
            final int stepLevel = i - 4;
            DensityDotView dv = new DensityDotView(activity, DOT_COLORS[i], stepLevel == 0);
            dotViews[i] = dv;
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                    0, (int) (44 * d), 1f);
            dotsContainer.addView(dv, dotLp);
        }

        sliderRow.addView(btnMinus);
        sliderRow.addView(dotsContainer, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sliderRow.addView(btnPlus);
        body.addView(sliderRow, slp);

        TextView hint = new TextView(activity);
        hint.setText("Tap a preset or any dot for manual adjustment (-4 lighter to +4 darker)");
        hint.setTextSize(11.5f);
        hint.setTextColor(COLOR_MUTED);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = (int) (10 * d);
        body.addView(hint, hlp);

        card.addView(body);

        Runnable render = () -> {
            int cur = level[0];
            txtVal.setText(PrintDensityHelper.formatValue(cur));
            stylePresetTab(tabLow, d, cur == PrintDensityHelper.PRESET_LOW);
            stylePresetTab(tabStd, d, cur == PrintDensityHelper.PRESET_STANDARD);
            stylePresetTab(tabHigh, d, cur == PrintDensityHelper.PRESET_HIGH);
            for (int i = 0; i < 9; i++) {
                dotViews[i].setSelectedDot(i - 4 == cur);
            }
            btnMinus.setAlpha(cur <= PrintDensityHelper.MIN_LEVEL ? 0.35f : 1f);
            btnPlus.setAlpha(cur >= PrintDensityHelper.MAX_LEVEL ? 0.35f : 1f);
        };

        tabLow.setOnClickListener(v -> {
            level[0] = PrintDensityHelper.PRESET_LOW;
            render.run();
        });
        tabStd.setOnClickListener(v -> {
            level[0] = PrintDensityHelper.PRESET_STANDARD;
            render.run();
        });
        tabHigh.setOnClickListener(v -> {
            level[0] = PrintDensityHelper.PRESET_HIGH;
            render.run();
        });
        for (int i = 0; i < 9; i++) {
            final int stepLevel = i - 4;
            dotViews[i].setOnClickListener(v -> {
                level[0] = stepLevel;
                render.run();
            });
        }
        btnMinus.setOnClickListener(v -> {
            if (level[0] > PrintDensityHelper.MIN_LEVEL) {
                level[0]--;
                render.run();
            }
        });
        btnPlus.setOnClickListener(v -> {
            if (level[0] < PrintDensityHelper.MAX_LEVEL) {
                level[0]++;
                render.run();
            }
        });
        lightWrap.setOnClickListener(v -> {
            if (level[0] > PrintDensityHelper.MIN_LEVEL) {
                level[0]--;
                render.run();
            }
        });
        darkWrap.setOnClickListener(v -> {
            if (level[0] < PrintDensityHelper.MAX_LEVEL) {
                level[0]++;
                render.run();
            }
        });

        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnOk.setOnClickListener(v -> {
            dialog.dismiss();
            if (listener != null) listener.onSelected(level[0]);
        });

        render.run();
        dialog.setContentView(card);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            int width = Math.min((int) (dm.widthPixels * 0.92f), (int) (460 * d));
            win.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setElevation(10f * d);
        }
        dialog.show();
    }

    private static TextView makePillButton(Activity activity, float d, String label, boolean primary) {
        TextView btn = new TextView(activity);
        btn.setText(label);
        btn.setTextSize(13.5f);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setMinWidth((int) (68 * d));
        btn.setPadding((int) (14 * d), (int) (6 * d), (int) (14 * d), (int) (6 * d));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(16f * d);
        if (primary) {
            bg.setColor(COLOR_NAVY);
            btn.setTextColor(Color.WHITE);
        } else {
            bg.setColor(0xFF4B5563);
            btn.setTextColor(Color.WHITE);
        }
        btn.setBackground(bg);
        btn.setClickable(true);
        btn.setFocusable(true);
        return btn;
    }

    private static TextView makePresetTab(Activity activity, float d, String label) {
        TextView tab = new TextView(activity);
        tab.setText(label);
        tab.setTextSize(12.5f);
        tab.setGravity(Gravity.CENTER);
        tab.setPadding((int) (6 * d), (int) (8 * d), (int) (6 * d), (int) (8 * d));
        tab.setClickable(true);
        tab.setFocusable(true);
        return tab;
    }

    private static void stylePresetTab(TextView tab, float d, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(6f * d);
        if (active) {
            bg.setColor(COLOR_NAVY);
            tab.setTextColor(Color.WHITE);
            tab.setTypeface(null, Typeface.BOLD);
        } else {
            bg.setColor(Color.TRANSPARENT);
            tab.setTextColor(COLOR_TEXT);
            tab.setTypeface(null, Typeface.NORMAL);
        }
        tab.setBackground(bg);
    }

    private static TextView makeCircleStepBtn(Activity activity, float d, String symbol) {
        TextView btn = new TextView(activity);
        btn.setText(symbol);
        btn.setTextSize(20f);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setTextColor(Color.WHITE);
        btn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xFF334155);
        btn.setBackground(bg);
        int size = (int) (34 * d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        btn.setLayoutParams(lp);
        btn.setClickable(true);
        btn.setFocusable(true);
        return btn;
    }

    /** Single dot in the 9-step density bar, with tiny center ▲/▼ markers at ±0. */
    private static final class DensityDotView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int dotColor;
        private final boolean isCenter;
        private boolean selected;

        DensityDotView(Context ctx, int dotColor, boolean isCenter) {
            super(ctx);
            this.dotColor = dotColor;
            this.isCenter = isCenter;
            setClickable(true);
            setFocusable(true);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setColor(COLOR_NAVY);
        }

        void setSelectedDot(boolean sel) {
            if (this.selected != sel) {
                this.selected = sel;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float r = (selected ? 9.5f : 7f) * d;

            if (isCenter) {
                // Top downward triangle ▼
                paint.setColor(COLOR_NAVY);
                android.graphics.Path topTri = new android.graphics.Path();
                float triY = cy - 13.5f * d;
                topTri.moveTo(cx - 4f * d, triY - 4.5f * d);
                topTri.lineTo(cx + 4f * d, triY - 4.5f * d);
                topTri.lineTo(cx, triY);
                topTri.close();
                canvas.drawPath(topTri, paint);

                // Bottom upward triangle ▲
                android.graphics.Path botTri = new android.graphics.Path();
                float bY = cy + 13.5f * d;
                botTri.moveTo(cx - 3.2f * d, bY + 3.5f * d);
                botTri.lineTo(cx + 3.2f * d, bY + 3.5f * d);
                botTri.lineTo(cx, bY);
                botTri.close();
                canvas.drawPath(botTri, paint);
            }

            paint.setColor(dotColor);
            canvas.drawCircle(cx, cy, r, paint);
            if (selected) {
                ringPaint.setStrokeWidth(2f * d);
                canvas.drawCircle(cx, cy, r + 2.2f * d, ringPaint);
            }
        }
    }

    /** Crisp vector icon echoing the printer LCD's light (left) / dark (right) sample pages. */
    private static final class DensityPageIconView extends View {
        private final boolean dark;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DensityPageIconView(Context ctx, boolean dark) {
            super(ctx);
            this.dark = dark;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth();
            float h = getHeight();
            float pad = 4f * d;
            RectF page = new RectF(pad, pad, w - pad, h - pad);

            int ink = dark ? COLOR_NAVY : 0xFF7B95C4;
            int lineInk = dark ? 0xFF1E3A8A : 0xFF9EB3D8;

            // Paper frame
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawRect(page, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f * d);
            paint.setColor(ink);
            canvas.drawRect(page, paint);

            // Top mini photo box
            float boxL = page.left + 4f * d;
            float boxT = page.top + 4f * d;
            float boxR = page.right - 4f * d;
            float boxB = page.top + (page.height() * 0.48f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(dark ? COLOR_NAVY : 0xFFCBD5E1);
            canvas.drawRect(boxL, boxT, boxR, boxB, paint);

            // Silhouette circle inside box
            paint.setColor(Color.WHITE);
            canvas.drawCircle(boxL + 6f * d, boxT + 6f * d, 2.5f * d, paint);
            canvas.drawCircle(boxR - 6f * d, boxT + 7f * d, 1.8f * d, paint);

            // Bottom sample text lines
            paint.setColor(lineInk);
            float lineH = (dark ? 2.4f : 1.5f) * d;
            for (int i = 0; i < 3; i++) {
                float ly = boxB + (4.5f + i * 4.5f) * d;
                if (ly + lineH < page.bottom - 2f * d) {
                    canvas.drawRect(boxL, ly, boxR - (i == 2 ? 6f * d : 0f), ly + lineH, paint);
                }
            }
        }
    }
}
