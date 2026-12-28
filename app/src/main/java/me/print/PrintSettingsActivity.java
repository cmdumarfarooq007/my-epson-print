package me.print;

import android.content.Intent;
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

/**
 * Full-screen Print Settings list matching the clean white row order and DONE action.
 */
public class PrintSettingsActivity extends AppCompatActivity {
    public static final String EXTRA_COPIES = "extra_copies";
    public static final String EXTRA_IS_PDF = "extra_is_pdf";
    public static final String EXTRA_NUP = "extra_nup";

    private static final String[] PAPER_LABELS = new String[]{
            "A4 210 x 297 mm", "Letter 8.5 x 11 in", "4 x 6 in Photo"
    };
    private static final String[] MEDIA_TYPE_LABELS = new String[]{
            "Plain Paper / Bright White", "Photo Paper Glossy", "Matte Paper"
    };
    private static final String[] QUALITY_LABELS = new String[]{"Draft", "Standard", "High"};
    private static final String[] PAPER_SOURCE_LABELS = new String[]{
            "Automatic", "Cassette (Main)", "Rear Feed"
    };
    private static final String[] DUPLEX_LABELS = new String[]{"Off", "Long edge", "Short edge"};
    private static final String[] NUP_LABELS = new String[]{
            "1 photo (Free Resize)", "2 photos / page", "4 photos / page"
    };

    private LinearLayout list;
    private LocalPrefs.PrintSettings settings;
    private PrinterInfo printer;
    private int copies = 1;
    private int nUp = 1;
    private boolean isPdf = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_print_settings);

        list = findViewById(R.id.layoutSettingsList);
        settings = LocalPrefs.loadPrintSettings(this);
        printer = LocalPrefs.loadPrinter(this);
        copies = getIntent().getIntExtra(EXTRA_COPIES, 1);
        nUp = getIntent().getIntExtra(EXTRA_NUP, 1);
        isPdf = getIntent().getBooleanExtra(EXTRA_IS_PDF, false);

        findViewById(R.id.btnSettingsBack).setOnClickListener(v -> finishWithResult());
        findViewById(R.id.btnSettingsDone).setOnClickListener(v -> finishWithResult());

        renderRows();
    }

    private void finishWithResult() {
        LocalPrefs.savePrintSettings(this, settings);
        Intent data = new Intent();
        data.putExtra(EXTRA_COPIES, copies);
        data.putExtra(EXTRA_NUP, nUp);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    public void onBackPressed() {
        finishWithResult();
    }

    private void renderRows() {
        list.removeAllViews();
        float d = getResources().getDisplayMetrics().density;

        // 1. Printer
        addRow("Printer", printer != null ? printer.getDisplayModel() : "Not Selected", v -> {
            List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
            if (saved.isEmpty()) return;
            String[] names = new String[saved.size()];
            int checked = 0;
            for (int i = 0; i < saved.size(); i++) {
                names[i] = saved.get(i).getDisplayModel() + " (" + saved.get(i).host + ")";
                if (printer != null && saved.get(i).host.equalsIgnoreCase(printer.host)) checked = i;
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Printer")
                    .setSingleChoiceItems(names, checked, (dlg, which) -> {
                        printer = saved.get(which);
                        LocalPrefs.savePrinter(this, printer);
                        dlg.dismiss();
                        renderRows();
                    }).show();
        });

        // 2. Copies (-  1  +)
        LinearLayout copiesRow = new LinearLayout(this);
        copiesRow.setOrientation(LinearLayout.HORIZONTAL);
        copiesRow.setGravity(Gravity.CENTER_VERTICAL);
        copiesRow.setBackgroundColor(Color.WHITE);
        copiesRow.setPadding((int) (16 * d), (int) (8 * d), (int) (12 * d), (int) (8 * d));
        copiesRow.setMinimumHeight((int) (50 * d));

        TextView cLabel = new TextView(this);
        cLabel.setText("Copies");
        cLabel.setTextColor(Color.BLACK);
        cLabel.setTextSize(15.5f);
        cLabel.setTypeface(null, Typeface.BOLD);
        copiesRow.addView(cLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnMinus = makeStepButton("−");
        TextView txtVal = new TextView(this);
        txtVal.setText(String.valueOf(copies));
        txtVal.setTextColor(Color.BLACK);
        txtVal.setTextSize(16f);
        txtVal.setGravity(Gravity.CENTER);
        txtVal.setMinWidth((int) (40 * d));
        TextView btnPlus = makeStepButton("+");

        btnMinus.setOnClickListener(v -> {
            if (copies > 1) copies--;
            txtVal.setText(String.valueOf(copies));
        });
        btnPlus.setOnClickListener(v -> {
            if (copies < 99) copies++;
            txtVal.setText(String.valueOf(copies));
        });

        copiesRow.addView(btnMinus);
        copiesRow.addView(txtVal);
        copiesRow.addView(btnPlus);
        list.addView(copiesRow);
        addDivider();

        // 3. Paper Size
        addRow("Paper Size", PAPER_LABELS[settings.paper], v ->
                pick("Paper Size", PAPER_LABELS, settings.paper, w -> settings.paper = w));

        // 4. Media Type
        addRow("Media Type", MEDIA_TYPE_LABELS[settings.mediaTypeIdx], v ->
                pick("Media Type", MEDIA_TYPE_LABELS, settings.mediaTypeIdx, w -> settings.mediaTypeIdx = w));

        // 5. Layout (Borders / Borderless)
        if (!isPdf) {
            addRow("Layout", settings.borderless ? "Borderless" : "Borders", v ->
                    pick("Layout", new String[]{"Borders", "Borderless"}, settings.borderless ? 1 : 0,
                            w -> settings.borderless = (w == 1)));
        }

        // 6. Print Quality
        addRow("Print Quality", QUALITY_LABELS[settings.qualityIdx], v ->
                pick("Print Quality", QUALITY_LABELS, settings.qualityIdx, w -> settings.qualityIdx = w));

        // 7. Paper Source
        addRow("Paper Source", PAPER_SOURCE_LABELS[settings.paperSourceIdx], v ->
                pick("Paper Source", PAPER_SOURCE_LABELS, settings.paperSourceIdx, w -> settings.paperSourceIdx = w));

        // 8. Color
        addRow("Color", settings.grayscale ? "B&W" : "Color", v ->
                pick("Color", new String[]{"Color", "B&W"}, settings.grayscale ? 1 : 0,
                        w -> settings.grayscale = (w == 1)));

        // 9. 2-Sided Printing
        addRow("2-Sided Printing", DUPLEX_LABELS[settings.duplexIdx], v ->
                pick("2-Sided Printing", DUPLEX_LABELS, settings.duplexIdx, w -> settings.duplexIdx = w));

        if (!isPdf) {
            // 10. Print Date
            addRow("Print Date", settings.printDate ? "On" : "Off", v -> {
                settings.printDate = !settings.printDate;
                renderRows();
            });

            // 11. Auto Correct
            addRow("Auto Correct", settings.autoCorrect ? "On" : "Off", v -> {
                settings.autoCorrect = !settings.autoCorrect;
                renderRows();
            });

            // 12. Sharpness
            addRow("Sharpness", settings.sharpness ? "On" : "Off", v -> {
                settings.sharpness = !settings.sharpness;
                renderRows();
            });

            // 13. Photos per page
            int nupIdx = nUp == 4 ? 2 : (nUp == 2 ? 1 : 0);
            addRow("Photos / Page", NUP_LABELS[nupIdx], v ->
                    pick("Photos / Page", NUP_LABELS, nupIdx, w -> nUp = (w == 2 ? 4 : (w == 1 ? 2 : 1))));
        }

        // 14. Print Method
        addRow("Print Method", settings.useSystemPrint ? "Android Print Service" : "Direct Wi-Fi IPP", v ->
                pick("Print Method", new String[]{"Direct Wi-Fi IPP", "Android Print Service"},
                        settings.useSystemPrint ? 1 : 0, w -> settings.useSystemPrint = (w == 1)));
    }

    private interface Choice {
        void onPick(int which);
    }

    private void pick(String title, String[] options, int current, Choice cb) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setSingleChoiceItems(options, current, (dlg, which) -> {
                    cb.onPick(which);
                    LocalPrefs.savePrintSettings(this, settings);
                    dlg.dismiss();
                    renderRows();
                }).show();
    }

    private TextView makeStepButton(String sym) {
        float d = getResources().getDisplayMetrics().density;
        TextView tv = new TextView(this);
        tv.setText(sym);
        tv.setTextSize(18f);
        tv.setTextColor(Color.BLACK);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundColor(Color.parseColor("#DCDCDC"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (42 * d), (int) (34 * d));
        tv.setLayoutParams(lp);
        return tv;
    }

    private void addRow(String title, String value, View.OnClickListener click) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Color.WHITE);
        row.setPadding((int) (16 * d), (int) (13 * d), (int) (12 * d), (int) (13 * d));
        row.setMinimumHeight((int) (50 * d));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(Color.BLACK);
        t.setTextSize(15.5f);
        t.setTypeface(null, Typeface.BOLD);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setText(value + "   ›");
        v.setTextColor(Color.parseColor("#8E959E"));
        v.setTextSize(14.5f);
        v.setMaxLines(1);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setGravity(Gravity.END);
        row.addView(v);

        list.addView(row);
        addDivider();
    }

    private void addDivider() {
        View line = new View(this);
        line.setBackgroundColor(Color.parseColor("#E0E0E0"));
        list.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) getResources().getDisplayMetrics().density));
    }
}
