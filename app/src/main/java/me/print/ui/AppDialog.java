package me.print.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Single shared boxy white/navy Epson iPrint-style dialog helper used app-wide:
 * - Pure #FFFFFF card, 4dp corner radius, 1dp #CBD5E1 border, clean elevation
 * - Optional bold navy (#002B80, 18sp) title with crisp 2dp #002B80 underline rule
 * - Message text in #002B80 (compact prompts) or #111827 (body/details), 15sp
 * - Flat uppercase right-aligned buttons (bold #111827, subtle ripple, zero pill rounding)
 */
public final class AppDialog {
    public static final int COLOR_NAVY = Color.parseColor("#002B80");
    public static final int COLOR_BORDER = Color.parseColor("#CBD5E1");
    public static final int COLOR_TEXT = Color.parseColor("#111827");
    public static final int COLOR_MUTED = Color.parseColor("#5F6B7A");
    private static final int COLOR_RIPPLE = Color.parseColor("#E2E8F5");

    private AppDialog() {}

    public static Dialog confirm(Activity activity, String title, String message,
                                 String negativeLabel, String positiveLabel,
                                 Runnable onPositive) {
        return new Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton(negativeLabel, null)
                .setPositiveButton(positiveLabel, onPositive)
                .show();
    }

    public static Dialog confirmNavy(Activity activity, String title, String message,
                                     String negativeLabel, String positiveLabel,
                                     Runnable onPositive) {
        return new Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setMessageColor(COLOR_NAVY)
                .setNegativeButton(negativeLabel, null)
                .setPositiveButton(positiveLabel, onPositive)
                .show();
    }

    public static Dialog info(Activity activity, String title, String message,
                              String buttonLabel, Runnable onClose) {
        return new Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(buttonLabel == null ? "OK" : buttonLabel, onClose)
                .show();
    }

    public static Dialog customView(Activity activity, String title, String message,
                                    View view, boolean cancelable,
                                    String negativeLabel, Runnable onNegative,
                                    String positiveLabel, Runnable onPositive) {
        return new Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setView(view)
                .setCancelable(cancelable)
                .setNegativeButton(negativeLabel, onNegative)
                .setPositiveButton(positiveLabel, onPositive)
                .show();
    }

    public static final class Builder {
        private final Activity activity;
        private String title;
        private String message;
        private int messageColor = COLOR_TEXT;
        private View customView;
        private boolean cancelable = true;

        private String positiveLabel;
        private Runnable positiveAction;
        private boolean positiveAutoDismiss = true;

        private String negativeLabel;
        private Runnable negativeAction;
        private boolean negativeAutoDismiss = true;

        private String neutralLabel;
        private Runnable neutralAction;
        private boolean neutralAutoDismiss = true;

        private Runnable onCancel;

        private TextView positiveBtnView;
        private TextView negativeBtnView;
        private TextView neutralBtnView;

        public Builder(Activity activity) {
            this.activity = activity;
        }

        public Builder setTitle(String title) {
            this.title = title;
            return this;
        }

        public Builder setMessage(String message) {
            this.message = message;
            return this;
        }

        public Builder setMessageColor(int color) {
            this.messageColor = color;
            return this;
        }

        public Builder setView(View view) {
            this.customView = view;
            return this;
        }

        public Builder setCancelable(boolean cancelable) {
            this.cancelable = cancelable;
            return this;
        }

        public Builder setPositiveButton(String label, Runnable action) {
            this.positiveLabel = label;
            this.positiveAction = action;
            this.positiveAutoDismiss = true;
            return this;
        }

        public Builder setPositiveButtonKeepOpen(String label, Runnable action) {
            this.positiveLabel = label;
            this.positiveAction = action;
            this.positiveAutoDismiss = false;
            return this;
        }

        public Builder setNegativeButton(String label, Runnable action) {
            this.negativeLabel = label;
            this.negativeAction = action;
            this.negativeAutoDismiss = true;
            return this;
        }

        public Builder setNegativeButtonKeepOpen(String label, Runnable action) {
            this.negativeLabel = label;
            this.negativeAction = action;
            this.negativeAutoDismiss = false;
            return this;
        }

        public Builder setNeutralButton(String label, Runnable action) {
            this.neutralLabel = label;
            this.neutralAction = action;
            this.neutralAutoDismiss = true;
            return this;
        }

        public Builder setOnCancel(Runnable onCancel) {
            this.onCancel = onCancel;
            return this;
        }

        public TextView getPositiveButtonView() {
            return positiveBtnView;
        }

        public TextView getNegativeButtonView() {
            return negativeBtnView;
        }

        public TextView getNeutralButtonView() {
            return neutralBtnView;
        }

        public Dialog create() {
            float d = activity.getResources().getDisplayMetrics().density;
            final Dialog dialog = new Dialog(activity);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCancelable(cancelable);
            dialog.setCanceledOnTouchOutside(cancelable);
            if (onCancel != null) {
                dialog.setOnCancelListener(dlg -> onCancel.run());
            }

            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setColor(Color.WHITE);
            cardBg.setCornerRadius(4f * d);
            cardBg.setStroke((int) Math.max(1f, d), COLOR_BORDER);

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(cardBg);
            card.setClipToOutline(true);

            // Optional title header with crisp 2dp #002B80 rule
            if (title != null && !title.trim().isEmpty()) {
                TextView titleView = new TextView(activity);
                titleView.setText(title);
                titleView.setTextColor(COLOR_NAVY);
                titleView.setTextSize(18f);
                titleView.setTypeface(null, Typeface.BOLD);
                titleView.setPadding((int) (20 * d), (int) (16 * d), (int) (20 * d), (int) (12 * d));
                card.addView(titleView);

                View rule = new View(activity);
                rule.setBackgroundColor(COLOR_NAVY);
                card.addView(rule, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, (int) Math.max(2f, 2f * d)));
            }

            // Scrollable content area (message and/or custom view)
            ScrollView scroll = new ScrollView(activity);
            LinearLayout body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            boolean hasTitle = title != null && !title.trim().isEmpty();
            int topPad = hasTitle ? (int) (14 * d) : (int) (22 * d);
            body.setPadding(0, topPad, 0, (int) (8 * d));

            if (message != null && !message.isEmpty()) {
                TextView msgView = new TextView(activity);
                msgView.setText(message);
                msgView.setTextColor(messageColor);
                msgView.setTextSize(15f);
                msgView.setLineSpacing(3f * d, 1.0f);
                msgView.setPadding((int) (20 * d), 0, (int) (20 * d), (int) (6 * d));
                body.addView(msgView);
            }

            if (customView != null) {
                if (customView.getParent() instanceof ViewGroup) {
                    ((ViewGroup) customView.getParent()).removeView(customView);
                }
                body.addView(customView, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            scroll.addView(body);
            card.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Flat uppercase action row (Neutral on left; Negative | Positive on right)
            boolean hasNeutral = neutralLabel != null && !neutralLabel.isEmpty();
            boolean hasNeg = negativeLabel != null && !negativeLabel.isEmpty();
            boolean hasPos = positiveLabel != null && !positiveLabel.isEmpty();

            if (hasNeutral || hasNeg || hasPos) {
                LinearLayout btnRow = new LinearLayout(activity);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                btnRow.setGravity(Gravity.CENTER_VERTICAL);
                btnRow.setPadding((int) (10 * d), (int) (6 * d), (int) (12 * d), (int) (10 * d));

                if (hasNeutral) {
                    neutralBtnView = makeFlatButton(activity, d, neutralLabel, COLOR_MUTED, () -> {
                        if (neutralAutoDismiss) dialog.dismiss();
                        if (neutralAction != null) neutralAction.run();
                    });
                    btnRow.addView(neutralBtnView);
                }

                View spacer = new View(activity);
                btnRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

                if (hasNeg) {
                    negativeBtnView = makeFlatButton(activity, d, negativeLabel, COLOR_TEXT, () -> {
                        if (negativeAutoDismiss) dialog.dismiss();
                        if (negativeAction != null) negativeAction.run();
                    });
                    btnRow.addView(negativeBtnView);
                }

                if (hasPos) {
                    positiveBtnView = makeFlatButton(activity, d, positiveLabel, COLOR_TEXT, () -> {
                        if (positiveAutoDismiss) dialog.dismiss();
                        if (positiveAction != null) positiveAction.run();
                    });
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (hasNeg) plp.leftMargin = (int) (8 * d);
                    btnRow.addView(positiveBtnView, plp);
                }

                card.addView(btnRow, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            dialog.setContentView(card);
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                DisplayMetrics dm = activity.getResources().getDisplayMetrics();
                int width = Math.min((int) (dm.widthPixels * 0.90f), (int) (460 * d));
                int maxHeight = (int) (dm.heightPixels * (dm.widthPixels > dm.heightPixels ? 0.84f : 0.78f));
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
            return dialog;
        }

        public Dialog show() {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
            Dialog d = create();
            d.show();
            return d;
        }
    }

    private static TextView makeFlatButton(Activity activity, float d, String label,
                                           int color, Runnable onClick) {
        TextView btn = new TextView(activity);
        btn.setText(label.toUpperCase());
        btn.setTextColor(color);
        btn.setTextSize(14f);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setPadding((int) (14 * d), (int) (10 * d), (int) (14 * d), (int) (10 * d));
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setBackground(new RippleDrawable(
                ColorStateList.valueOf(COLOR_RIPPLE),
                new ColorDrawable(Color.TRANSPARENT),
                null));
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }
}
