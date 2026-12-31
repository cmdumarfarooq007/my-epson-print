package me.print.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.material.card.MaterialCardView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import me.print.R;
import me.print.model.PrinterInfo;

/**
 * Shared dynamic printer card renderer used identically on Home (MainActivity)
 * and PrintSettingsActivity. Never displays hardcoded placeholder models.
 *
 * States:
 *  - Wi-Fi off or 0 live printers: single full-width "Select Printer" card with outlined "Select" button.
 *  - 1 live printer: single full-width card with model, status dot, outlined "Change" button & BK/C/M/Y pills.
 *  - 2+ live printers: side-by-side live cards (active = #002B80 border + BK/C/M/Y, others = #DCE2EC + "Tap to switch").
 */
public final class DynamicPrinterCardsHelper {
    public interface Callbacks {
        void onSwitchPrinter(PrinterInfo printer);
        void onOpenPicker();
        void onTapActive(PrinterInfo printer);
    }

    private static final int COLOR_NAVY = Color.parseColor("#002B80");
    private static final int COLOR_ACTIVE_BG = Color.parseColor("#EBF2FF");
    private static final int COLOR_ACTIVE_DIVIDER = Color.parseColor("#C7D8F5");
    private static final int COLOR_BORDER = Color.parseColor("#DCE2EC");
    private static final int COLOR_DIVIDER = Color.parseColor("#E5E9F0");
    private static final int COLOR_TEXT = Color.parseColor("#111827");
    private static final int COLOR_MUTED = Color.parseColor("#6B7280");
    private static final int COLOR_GREEN = Color.parseColor("#15803D");
    private static final int COLOR_RED = Color.parseColor("#B42318");
    private static final int COLOR_BLUE = Color.parseColor("#2563EB");

    private DynamicPrinterCardsHelper() {}

    public static void render(Activity activity,
                              LinearLayout container,
                              List<PrinterInfo> livePrinters,
                              PrinterInfo activePrinter,
                              Map<String, PrinterInfo.PrinterStatus> statusMap,
                              boolean wifiConnected,
                              boolean searching,
                              Callbacks callbacks) {
        render(activity, container, livePrinters, activePrinter, statusMap,
                wifiConnected, wifiConnected, searching, callbacks);
    }

    public static void render(Activity activity,
                              LinearLayout container,
                              List<PrinterInfo> livePrinters,
                              PrinterInfo activePrinter,
                              Map<String, PrinterInfo.PrinterStatus> statusMap,
                              boolean wifiEnabled,
                              boolean wifiConnected,
                              boolean searching,
                              Callbacks callbacks) {
        if (activity == null || container == null) return;
        container.removeAllViews();
        float d = activity.getResources().getDisplayMetrics().density;

        if (!wifiEnabled || livePrinters == null || livePrinters.isEmpty()) {
            String subtitle = !wifiEnabled
                    ? "● Wi-Fi not connected"
                    : (searching ? "● Searching..."
                    : (!wifiConnected ? "● Wi-Fi not connected" : "● No printers found"));
            int subColor = (!wifiEnabled || (!wifiConnected && !searching)) ? COLOR_RED : COLOR_MUTED;
            container.addView(buildEmptyCard(activity, d, subtitle, subColor, callbacks));
            return;
        }

        if (livePrinters.size() == 1) {
            PrinterInfo only = livePrinters.get(0);
            PrinterInfo.PrinterStatus st = statusMap != null ? statusMap.get(only.getUniqueKey()) : null;
            container.addView(buildSinglePrinterCard(activity, d, only, st, callbacks));
            return;
        }

        // 2+ live printers: fixed left/right toggle order (L6460 left, L6390 right) —
        // NEVER reorder when switching so each printer stays on its own side.
        List<PrinterInfo> ordered = orderStableToggle(livePrinters);
        int showCount = Math.min(2, ordered.size());
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < showCount; i++) {
            PrinterInfo p = ordered.get(i);
            boolean isActive = activePrinter != null && activePrinter.getUniqueKey().equals(p.getUniqueKey());
            if (activePrinter == null && i == 0) isActive = true;
            PrinterInfo.PrinterStatus st = statusMap != null ? statusMap.get(p.getUniqueKey()) : null;
            MaterialCardView card = buildMultiCard(activity, d, p, isActive, st, callbacks);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i == 0) lp.rightMargin = (int) (6 * d);
            else lp.leftMargin = (int) (6 * d);
            row.addView(card, lp);
        }
        container.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /**
     * Pure deterministic toggle ordering: keeps L6460 on the left and L6390 on the right
     * regardless of which printer is currently selected.
     */
    public static List<PrinterInfo> orderStableToggle(List<PrinterInfo> printers) {
        List<PrinterInfo> ordered = new ArrayList<>(printers);
        ordered.sort((a, b) -> {
            int ra = toggleRank(a);
            int rb = toggleRank(b);
            if (ra != rb) return Integer.compare(ra, rb);
            String ma = a != null ? a.getDisplayModel() : "";
            String mb = b != null ? b.getDisplayModel() : "";
            int cmp = ma.compareToIgnoreCase(mb);
            if (cmp != 0) return cmp;
            String ka = a != null ? a.getUniqueKey() : "";
            String kb = b != null ? b.getUniqueKey() : "";
            return ka.compareToIgnoreCase(kb);
        });
        return ordered;
    }

    private static int toggleRank(PrinterInfo p) {
        if (p == null) return 3;
        String m = p.getDisplayModel().toLowerCase(java.util.Locale.US);
        String s = p.wifiSsid == null ? "" : p.wifiSsid.toLowerCase(java.util.Locale.US);
        if (m.contains("l6460") || s.contains("l6460")) return 0;
        if (m.contains("l6390") || s.contains("l6390")) return 1;
        return 2;
    }

    private static MaterialCardView makeCard(Activity activity, float d, int strokeColor, float strokeDp) {
        return makeCard(activity, d, Color.WHITE, strokeColor, strokeDp);
    }

    private static MaterialCardView makeCard(Activity activity, float d, int bgColor, int strokeColor, float strokeDp) {
        MaterialCardView card = new MaterialCardView(activity);
        card.setRadius(14f * d);
        card.setCardElevation(0.5f * d);
        card.setCardBackgroundColor(bgColor);
        card.setStrokeColor(strokeColor);
        card.setStrokeWidth((int) Math.max(1f, strokeDp * d));
        card.setClickable(true);
        card.setFocusable(true);
        return card;
    }

    private static MaterialCardView buildEmptyCard(Activity activity, float d,
                                                   String subtitle, int subColor,
                                                   Callbacks callbacks) {
        MaterialCardView card = makeCard(activity, d, COLOR_BORDER, 1f);
        card.setOnClickListener(v -> { if (callbacks != null) callbacks.onOpenPicker(); });

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding((int) (16 * d), (int) (16 * d), (int) (16 * d), (int) (16 * d));

        ImageView icon = new ImageView(activity);
        icon.setImageResource(R.drawable.ic_printer);
        icon.setColorFilter(COLOR_MUTED);
        row.addView(icon, new LinearLayout.LayoutParams((int) (30 * d), (int) (30 * d)));

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setPadding((int) (12 * d), 0, (int) (12 * d), 0);

        TextView title = new TextView(activity);
        title.setText("Select Printer");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(16f);
        title.setTypeface(null, Typeface.BOLD);
        textCol.addView(title);

        TextView sub = new TextView(activity);
        sub.setText(subtitle);
        sub.setTextColor(subColor);
        sub.setTextSize(12.5f);
        sub.setPadding(0, (int) (2 * d), 0, 0);
        textCol.addView(sub);

        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btn = makeOutlinedButton(activity, d, "Select");
        btn.setOnClickListener(v -> { if (callbacks != null) callbacks.onOpenPicker(); });
        row.addView(btn);

        card.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private static MaterialCardView buildSinglePrinterCard(Activity activity, float d,
                                                           PrinterInfo p,
                                                           PrinterInfo.PrinterStatus st,
                                                           Callbacks callbacks) {
        MaterialCardView card = makeCard(activity, d, COLOR_ACTIVE_BG, COLOR_NAVY, 1.5f);
        card.setOnClickListener(v -> { if (callbacks != null) callbacks.onTapActive(p); });
        card.setOnLongClickListener(v -> {
            if (callbacks != null) callbacks.onOpenPicker();
            return true;
        });

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding((int) (16 * d), (int) (14 * d), (int) (16 * d), (int) (14 * d));

        ImageView icon = new ImageView(activity);
        icon.setImageResource(R.drawable.ic_printer);
        icon.setColorFilter(COLOR_NAVY);
        top.addView(icon, new LinearLayout.LayoutParams((int) (30 * d), (int) (30 * d)));

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setPadding((int) (12 * d), 0, (int) (10 * d), 0);

        TextView title = new TextView(activity);
        title.setText(shortModelWithSeries(p));
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(16f);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        textCol.addView(title);

        StatusMeta meta = resolveStatus(p, st, true);
        TextView sub = new TextView(activity);
        sub.setText(meta.text);
        sub.setTextColor(meta.color);
        sub.setTextSize(12.5f);
        sub.setPadding(0, (int) (2 * d), 0, 0);
        textCol.addView(sub);

        top.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView changeBtn = makeOutlinedButton(activity, d, "Change");
        changeBtn.setOnClickListener(v -> { if (callbacks != null) callbacks.onOpenPicker(); });
        top.addView(changeBtn);

        root.addView(top);

        List<PrinterInfo.InkLevel> tanks = extractInkTanks(st);
        if (!tanks.isEmpty()) {
            View divider = new View(activity);
            divider.setBackgroundColor(COLOR_DIVIDER);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (int) Math.max(1f, d));
            dlp.leftMargin = (int) (16 * d);
            dlp.rightMargin = (int) (16 * d);
            root.addView(divider, dlp);

            LinearLayout inkRow = buildInkRow(activity, d, tanks, true);
            inkRow.setPadding((int) (16 * d), (int) (10 * d), (int) (16 * d), (int) (13 * d));
            root.addView(inkRow);
        }

        card.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private static MaterialCardView buildMultiCard(Activity activity, float d,
                                                   PrinterInfo p, boolean isActive,
                                                   PrinterInfo.PrinterStatus st,
                                                   Callbacks callbacks) {
        MaterialCardView card = makeCard(
                activity, d,
                isActive ? COLOR_ACTIVE_BG : Color.WHITE,
                isActive ? COLOR_NAVY : COLOR_BORDER,
                isActive ? 2f : 1f);
        card.setOnClickListener(v -> {
            if (callbacks == null) return;
            if (isActive) callbacks.onTapActive(p);
            else callbacks.onSwitchPrinter(p);
        });
        card.setOnLongClickListener(v -> {
            if (callbacks != null) callbacks.onOpenPicker();
            return true;
        });

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setMinimumHeight((int) (112 * d));
        root.setPadding((int) (12 * d), (int) (12 * d), (int) (12 * d), (int) (11 * d));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(activity);
        icon.setImageResource(R.drawable.ic_printer);
        icon.setColorFilter(isActive ? COLOR_NAVY : COLOR_MUTED);
        top.addView(icon, new LinearLayout.LayoutParams((int) (24 * d), (int) (24 * d)));

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setPadding((int) (8 * d), 0, 0, 0);

        TextView title = new TextView(activity);
        title.setText(shortModelCompact(p));
        title.setTextColor(isActive ? COLOR_NAVY : COLOR_TEXT);
        title.setTextSize(14.5f);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        textCol.addView(title);

        StatusMeta meta = resolveStatus(p, st, isActive);
        TextView sub = new TextView(activity);
        sub.setText(meta.text);
        sub.setTextColor(meta.color);
        sub.setTextSize(11.5f);
        sub.setSingleLine(true);
        textCol.addView(sub);

        top.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top);

        View spacer = new View(activity);
        root.addView(spacer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (10 * d)));

        View divider = new View(activity);
        divider.setBackgroundColor(isActive ? COLOR_ACTIVE_DIVIDER : COLOR_DIVIDER);
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) Math.max(1f, d)));

        List<PrinterInfo.InkLevel> tanks = extractInkTanks(st);
        if (isActive && !tanks.isEmpty()) {
            LinearLayout inkRow = buildInkRow(activity, d, tanks, false);
            inkRow.setPadding(0, (int) (8 * d), 0, 0);
            root.addView(inkRow);
        } else {
            TextView footer = new TextView(activity);
            if (isActive) {
                footer.setText(st != null && !st.ok ? "Offline · Tap to retry" : "Checking ink...");
            } else {
                footer.setText("Tap to switch");
            }
            footer.setTextColor(COLOR_MUTED);
            footer.setTextSize(11.5f);
            footer.setGravity(Gravity.CENTER);
            footer.setPadding(0, (int) (9 * d), 0, 0);
            root.addView(footer);
        }

        card.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private static TextView makeOutlinedButton(Activity activity, float d, String label) {
        TextView btn = new TextView(activity);
        btn.setText(label);
        btn.setTextColor(COLOR_NAVY);
        btn.setTextSize(13f);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setBackgroundResource(R.drawable.bg_outlined_btn);
        btn.setPadding((int) (14 * d), (int) (7 * d), (int) (14 * d), (int) (7 * d));
        btn.setClickable(true);
        btn.setFocusable(true);
        return btn;
    }

    private static LinearLayout buildInkRow(Activity activity, float d,
                                            List<PrinterInfo.InkLevel> tanks, boolean wide) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < tanks.size(); i++) {
            PrinterInfo.InkLevel ink = tanks.get(i);
            LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) clp.leftMargin = (int) ((wide ? 10 : 4) * d);
            col.setLayoutParams(clp);

            TextView lbl = new TextView(activity);
            lbl.setText(shortenInk(ink.name));
            lbl.setTextSize(wide ? 10.5f : 9f);
            lbl.setTypeface(null, Typeface.BOLD);
            lbl.setTextColor(Color.parseColor("#374151"));
            col.addView(lbl);

            FrameLayout track = new FrameLayout(activity);
            GradientDrawable tbg = new GradientDrawable();
            tbg.setColor(Color.parseColor("#D6E4FA"));
            tbg.setCornerRadius((wide ? 4f : 3f) * d);
            track.setBackground(tbg);
            LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (int) ((wide ? 6 : 5) * d));
            trLp.topMargin = (int) (3 * d);
            col.addView(track, trLp);

            int pct = ink.level == -3 ? 100 : Math.max(0, Math.min(100, ink.level));
            if (pct > 0) {
                LinearLayout wrap = new LinearLayout(activity);
                wrap.setWeightSum(100f);
                View fill = new View(activity);
                GradientDrawable fbg = new GradientDrawable();
                try {
                    fbg.setColor(Color.parseColor(ink.colorHex));
                } catch (Exception e) {
                    fbg.setColor(Color.DKGRAY);
                }
                fbg.setCornerRadius((wide ? 4f : 3f) * d);
                fill.setBackground(fbg);
                wrap.addView(fill, new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, pct));
                track.addView(wrap, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            }
            row.addView(col);
        }
        return row;
    }

    private static List<PrinterInfo.InkLevel> extractInkTanks(PrinterInfo.PrinterStatus st) {
        List<PrinterInfo.InkLevel> tanks = new ArrayList<>();
        if (st != null && st.ok && st.inkLevels != null) {
            for (PrinterInfo.InkLevel ink : st.inkLevels) {
                if (!ink.isWaste) tanks.add(ink);
            }
        }
        return tanks;
    }

    private static String shortModelWithSeries(PrinterInfo p) {
        if (p == null) return "Select Printer";
        String m = p.getDisplayModel().replace("EPSON ", "").replace("Epson ", "").trim();
        return m.isEmpty() ? p.host : m;
    }

    private static String shortModelCompact(PrinterInfo p) {
        if (p == null) return "Printer";
        String m = p.getDisplayModel()
                .replace("EPSON ", "")
                .replace("Epson ", "")
                .replace(" Series", "")
                .trim();
        return m.isEmpty() ? p.host : m;
    }

    private static String shortenInk(String name) {
        if (name == null) return "I";
        String l = name.toLowerCase();
        if (l.contains("black") || l.contains("bk")) return "BK";
        if (l.contains("cyan")) return "C";
        if (l.contains("magenta")) return "M";
        if (l.contains("yellow")) return "Y";
        return name.length() > 3 ? name.substring(0, 3) : name;
    }

    private static final class StatusMeta {
        final String text;
        final int color;
        StatusMeta(String text, int color) {
            this.text = text;
            this.color = color;
        }
    }

    private static StatusMeta resolveStatus(PrinterInfo p, PrinterInfo.PrinterStatus st, boolean isActive) {
        if (st != null) {
            if (st.ok) {
                if (st.stateCode == 4) return new StatusMeta("● Busy", COLOR_NAVY);
                if (st.stateCode == 5) return new StatusMeta("● Check Printer", COLOR_RED);
                return new StatusMeta("● Ready", COLOR_GREEN);
            }
            if (p.wifiSsid != null && !p.wifiSsid.isEmpty() && !isActive) {
                return new StatusMeta("● Nearby", COLOR_BLUE);
            }
            return new StatusMeta("● Offline", COLOR_RED);
        }
        if (p.wifiSsid != null && !p.wifiSsid.isEmpty()) {
            return new StatusMeta("● Nearby", COLOR_BLUE);
        }
        return new StatusMeta("● Checking...", COLOR_MUTED);
    }
}
