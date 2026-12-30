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
    private static final String[] SIZE_LABELS = new String[]{"A4", "Letter"};
    private static final String[] COLOR_LABELS = new String[]{"Color", "Grayscale", "Black & White"};
    private static final String[] DPI_LABELS = new String[]{"150dpi", "300dpi", "600dpi"};
    private static final String[] FORMAT_LABELS = new String[]{"JPEG", "PDF"};
    private static final String[] DUPLEX_LABELS = new String[]{"Off (1-Sided)", "On (2-Sided)"};

    private LinearLayout list;
    private LocalPrefs.ScanSettings settings;
    private PrinterInfo printer;
    private boolean supportsAdfDuplex = false;
    private final java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_scan_settings);

        list = findViewById(R.id.layoutScanSettingsList);
        settings = LocalPrefs.loadScanSettings(this);
        printer = LocalPrefs.loadPrinter(this);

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
                supportsAdfDuplex = caps.available && caps.supportsAdfDuplex;
                if (caps.available && !caps.supportsAdfDuplex && settings.duplex) {
                    settings.duplex = false;
                    LocalPrefs.saveScanSettings(this, settings);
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
        LocalPrefs.saveScanSettings(this, settings);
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
                    supportsAdfDuplex = false;
                    renderRows();
                    probeScannerCapabilities();
                }));

        addGap();

        // 2. Source
        addRow("Source", SOURCE_LABELS[settings.sourceIdx], v ->
                pick("Source", SOURCE_LABELS, settings.sourceIdx, w -> {
                    settings.sourceIdx = w;
                    if (w != 1) settings.duplex = false;
                }));

        // 2b. 2-Sided Scan (shown ONLY when Source == ADF and scanner advertises AdfDuplexInputCaps)
        if (settings.sourceIdx == 1 && supportsAdfDuplex) {
            addRow("2-Sided Scan", DUPLEX_LABELS[settings.duplex ? 1 : 0], v ->
                    pick("2-Sided Scan", DUPLEX_LABELS, settings.duplex ? 1 : 0, w -> settings.duplex = (w == 1)));
        }

        // 3. Scanning Size
        addRow("Scanning Size", SIZE_LABELS[settings.sizeIdx], v ->
                pick("Scanning Size", SIZE_LABELS, settings.sizeIdx, w -> settings.sizeIdx = w));

        // 4. Image type
        addRow("Image type", COLOR_LABELS[settings.colorIdx], v ->
                pick("Image type", COLOR_LABELS, settings.colorIdx, w -> settings.colorIdx = w));

        // 5. Resolution
        addRow("Resolution", DPI_LABELS[settings.dpiIdx], v ->
                pick("Resolution", DPI_LABELS, settings.dpiIdx, w -> settings.dpiIdx = w));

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
