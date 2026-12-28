package me.print;

import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.List;
import me.print.model.PrinterInfo;
import me.print.net.LocalPrefs;

public class ScanSettingsActivity extends AppCompatActivity {
    private static final String[] SOURCE_LABELS = new String[]{"Document Table", "ADF (Document Feeder)"};
    private static final String[] SIZE_LABELS = new String[]{"A4", "Letter"};
    private static final String[] COLOR_LABELS = new String[]{"Color", "Grayscale", "Black & White"};
    private static final String[] DPI_LABELS = new String[]{"150dpi", "300dpi", "600dpi"};
    private static final String[] GAMMA_LABELS = new String[]{"1.0", "1.8", "2.2"};
    private static final String[] FORMAT_LABELS = new String[]{"JPEG", "PDF"};

    private LinearLayout list;
    private LocalPrefs.ScanSettings settings;
    private PrinterInfo printer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_scan_settings);

        list = findViewById(R.id.layoutScanSettingsList);
        settings = LocalPrefs.loadScanSettings(this);
        printer = LocalPrefs.loadPrinter(this);

        findViewById(R.id.btnScanSettingsBack).setOnClickListener(v -> finishWithSave());
        findViewById(R.id.btnScanSettingsDone).setOnClickListener(v -> finishWithSave());
        renderRows();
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
        addRow("Scanner", printer != null ? printer.getDisplayModel() : "Not Selected", v -> {
            List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
            if (saved.isEmpty()) return;
            String[] names = new String[saved.size()];
            int checked = 0;
            for (int i = 0; i < saved.size(); i++) {
                names[i] = saved.get(i).getDisplayModel() + " (" + saved.get(i).host + ")";
                if (printer != null && saved.get(i).host.equalsIgnoreCase(printer.host)) checked = i;
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Scanner")
                    .setSingleChoiceItems(names, checked, (dlg, which) -> {
                        printer = saved.get(which);
                        LocalPrefs.savePrinter(this, printer);
                        dlg.dismiss();
                        renderRows();
                    }).show();
        });

        addGap();

        // 2. Source
        addRow("Source", SOURCE_LABELS[settings.sourceIdx], v ->
                pick("Source", SOURCE_LABELS, settings.sourceIdx, w -> settings.sourceIdx = w));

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

        // 6. Gamma
        addRow("Gamma", GAMMA_LABELS[settings.gammaIdx], v ->
                pick("Gamma", GAMMA_LABELS, settings.gammaIdx, w -> settings.gammaIdx = w));

        // 7. Format
        addRow("Format", FORMAT_LABELS[settings.formatIdx], v ->
                pick("Format", FORMAT_LABELS, settings.formatIdx, w -> settings.formatIdx = w));
    }

    private interface Choice {
        void onPick(int which);
    }

    private void pick(String title, String[] options, int current, Choice cb) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setSingleChoiceItems(options, current, (dlg, which) -> {
                    cb.onPick(which);
                    LocalPrefs.saveScanSettings(this, settings);
                    dlg.dismiss();
                    renderRows();
                }).show();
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
