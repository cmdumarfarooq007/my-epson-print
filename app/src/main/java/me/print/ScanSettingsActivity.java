package me.print;

import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import java.util.List;
import me.print.model.PrinterInfo;
import me.print.net.LocalPrefs;

public class ScanSettingsActivity extends AppCompatActivity {
    private static final String[] SOURCE_LABELS = new String[]{"Document Table", "ADF (Document Feeder)"};
    private static final String[] SIZE_LABELS = new String[]{"A4", "Letter", "Legal", "A5", "4 x 6 in", "Auto / Max Area"};
    private static final String[] COLOR_LABELS = new String[]{"Color", "Grayscale", "Black & White"};
    private static final String[] DPI_LABELS = new String[]{"150dpi", "300dpi", "600dpi", "100dpi", "200dpi", "75dpi"};
    private static final int[] DPI_VALUES = new int[]{150, 300, 600, 100, 200, 75};
    private static final String[] FORMAT_LABELS = new String[]{"JPEG", "PDF"};
    private static final String[] DUPLEX_LABELS = new String[]{"Off (1-Sided)", "On (2-Sided)"};

    private LinearLayout list;
    private LocalPrefs.ScanSettings settings;
    private PrinterInfo printer;
    private boolean hasAdf = true; // default true until probed so ADF doesn't flicker on L6460/L6390
    private boolean supportsAdfDuplex = false;
    private me.print.net.EsclClient.ScanCapabilities probedCaps;
    private final java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_scan_settings);

        list = findViewById(R.id.layoutScanSettingsList);
        printer = LocalPrefs.loadPrinter(this);
        String pKey = printer != null ? printer.getUniqueKey() : "";
        settings = LocalPrefs.loadScanSettings(this, pKey);

        findViewById(R.id.btnScanSettingsBack).setOnClickListener(v -> finishWithSave());
        findViewById(R.id.btnScanSettingsDone).setOnClickListener(v -> finishWithSave());
        me.print.ui.UiTooltips.set(findViewById(R.id.btnScanSettingsBack), "Back");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnScanSettingsDone), "Save scan settings & return");
        renderRows();
        probeScannerCapabilities();
    }

    private void probeScannerCapabilities() {
        if (printer == null) return;
        final PrinterInfo target = printer;
        executor.execute(() -> {
            me.print.net.EsclClient.ScanCapabilities caps = me.print.net.EsclClient.getCapabilities(target);
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed() || target != printer) return;
                probedCaps = caps.available ? caps : null;
                hasAdf = !caps.available || caps.hasAdf;
                supportsAdfDuplex = caps.available && caps.supportsAdfDuplex;
                boolean changed = false;
                if (caps.available && !caps.hasAdf && settings.sourceIdx == 1) {
                    settings.sourceIdx = 0;
                    settings.duplex = false;
                    changed = true;
                }
                if (caps.available && !caps.supportsAdfDuplex && settings.duplex) {
                    settings.duplex = false;
                    changed = true;
                }
                if (changed) {
                    String pKey = printer != null ? printer.getUniqueKey() : "";
                    LocalPrefs.saveScanSettings(this, pKey, settings);
                }
                renderRows();
            });
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    private void finishWithSave() {
        String pKey = printer != null ? printer.getUniqueKey() : "";
        LocalPrefs.saveScanSettings(this, pKey, settings);
        setResult(RESULT_OK);
        finish();
    }

    @Override
    public void onBackPressed() {
        finishWithSave();
    }

    private void renderRows() {
        list.removeAllViews();

        // 1. Scanner
        addRow("Scanner", printer != null ? printer.getDisplayModel() : "Not Selected", v ->
                me.print.ui.PrinterPickerDialog.show(this, printer, "Scanner", false, picked -> {
                    printer = picked;
                    LocalPrefs.savePrinter(this, printer);
                    settings = LocalPrefs.loadScanSettings(this, picked.getUniqueKey());
                    probedCaps = null;
                    hasAdf = true;
                    supportsAdfDuplex = false;
                    renderRows();
                    probeScannerCapabilities();
                }));

        addGap();

        // 2. Source (hide ADF on flatbed-only scanners once capabilities are probed)
        if (hasAdf) {
            addRow("Source", SOURCE_LABELS[Math.max(0, Math.min(1, settings.sourceIdx))], v ->
                    pick("Source", SOURCE_LABELS, settings.sourceIdx, w -> {
                        settings.sourceIdx = w;
                        if (w != 1) settings.duplex = false;
                    }));
        }

        // 2b. 2-Sided Scan (shown ONLY when Source == ADF and scanner advertises AdfDuplexInputCaps)
        if (hasAdf && settings.sourceIdx == 1 && supportsAdfDuplex) {
            addRow("2-Sided Scan", DUPLEX_LABELS[settings.duplex ? 1 : 0], v ->
                    pick("2-Sided Scan", DUPLEX_LABELS, settings.duplex ? 1 : 0, w -> settings.duplex = (w == 1)));
        }

        // 3. Scanning Size
        int safeSize = Math.max(0, Math.min(SIZE_LABELS.length - 1, settings.sizeIdx));
        settings.sizeIdx = safeSize;
        addRow("Scanning Size", SIZE_LABELS[safeSize], v ->
                pick("Scanning Size", SIZE_LABELS, safeSize, w -> settings.sizeIdx = w));

        // 4. Image type (filter to advertised colorModes when available)
        int safeColor = Math.max(0, Math.min(COLOR_LABELS.length - 1, settings.colorIdx));
        settings.colorIdx = safeColor;
        if (probedCaps != null && !probedCaps.colorModes.isEmpty()) {
            java.util.List<String> shown = new java.util.ArrayList<>();
            java.util.List<Integer> origIdx = new java.util.ArrayList<>();
            String[] keys = new String[]{"RGB24", "Grayscale8", "BlackAndWhite1"};
            int sel = 0;
            for (int i = 0; i < COLOR_LABELS.length; i++) {
                boolean ok = false;
                for (String cm : probedCaps.colorModes) {
                    if (cm != null && cm.equalsIgnoreCase(keys[i])) { ok = true; break; }
                }
                if (ok) {
                    if (i == safeColor) sel = shown.size();
                    shown.add(COLOR_LABELS[i]);
                    origIdx.add(i);
                }
            }
            if (shown.size() > 1) {
                final int fSel = sel;
                addRow("Image type", COLOR_LABELS[safeColor], v ->
                        pick("Image type", shown.toArray(new String[0]), fSel, w -> settings.colorIdx = origIdx.get(w)));
            }
        } else {
            addRow("Image type", COLOR_LABELS[safeColor], v ->
                    pick("Image type", COLOR_LABELS, safeColor, w -> settings.colorIdx = w));
        }

        // 5. Resolution (filter to advertised discreteResolutions when available)
        int safeDpi = Math.max(0, Math.min(DPI_LABELS.length - 1, settings.dpiIdx));
        settings.dpiIdx = safeDpi;
        if (probedCaps != null && !probedCaps.discreteResolutions.isEmpty()) {
            java.util.List<String> shown = new java.util.ArrayList<>();
            java.util.List<Integer> origIdx = new java.util.ArrayList<>();
            int sel = 0;
            for (int i = 0; i < DPI_LABELS.length; i++) {
                if (probedCaps.discreteResolutions.contains(DPI_VALUES[i])) {
                    if (i == safeDpi) sel = shown.size();
                    shown.add(DPI_LABELS[i]);
                    origIdx.add(i);
                }
            }
            if (!shown.isEmpty()) {
                final int fSel = sel;
                addRow("Resolution", DPI_LABELS[safeDpi], v ->
                        pick("Resolution", shown.toArray(new String[0]), fSel, w -> settings.dpiIdx = origIdx.get(w)));
            } else {
                addRow("Resolution", DPI_LABELS[safeDpi], v ->
                        pick("Resolution", DPI_LABELS, safeDpi, w -> settings.dpiIdx = w));
            }
        } else {
            addRow("Resolution", DPI_LABELS[safeDpi], v ->
                    pick("Resolution", DPI_LABELS, safeDpi, w -> settings.dpiIdx = w));
        }

        addGap();

        // 6. Format (unused Gamma removed)
        addRow("Format", FORMAT_LABELS[settings.formatIdx], v ->
                pick("Format", FORMAT_LABELS, settings.formatIdx, w -> settings.formatIdx = w));
    }

    private interface Choice {
        void onPick(int which);
    }

    private void pick(String title, String[] options, int current, Choice cb) {
        me.print.ui.BoxPickerDialog.show(this, title, options, current, which -> {
            cb.onPick(which);
            LocalPrefs.saveScanSettings(this, settings);
            renderRows();
        });
    }

    private void addRow(String title, String value, View.OnClickListener click) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Color.WHITE);
        row.setPadding((int) (16 * d), (int) (15 * d), (int) (14 * d), (int) (15 * d));
        row.setMinimumHeight((int) (54 * d));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(Color.BLACK);
        t.setTextSize(16f);
        t.setTypeface(null, Typeface.BOLD);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setText(value + "   ›");
        v.setTextColor(Color.parseColor("#8E959E"));
        v.setTextSize(15f);
        row.addView(v);

        list.addView(row);
        View line = new View(this);
        line.setBackgroundColor(Color.parseColor("#E0E0E0"));
        list.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) d));
    }

    private void addGap() {
        float d = getResources().getDisplayMetrics().density;
        View gap = new View(this);
        gap.setBackgroundColor(Color.parseColor("#F2F2F2"));
        list.addView(gap, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (12 * d)));
    }
}
