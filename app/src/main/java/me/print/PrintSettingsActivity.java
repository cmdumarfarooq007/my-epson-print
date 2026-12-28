package me.print;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LocalPrefs;
import me.print.net.PrinterWifiHelper;

/**
 * Full-screen Print Settings list matching the exact screenshot order:
 * Printer -> Copies -> Printing Range (PDF) -> Paper Size -> Media Type ->
 * Layout -> Print Quality -> Paper Source -> Color -> 2-Sided Printing -> ...
 */
public class PrintSettingsActivity extends AppCompatActivity {
    public static final String EXTRA_COPIES = "extra_copies";
    public static final String EXTRA_IS_PDF = "extra_is_pdf";
    public static final String EXTRA_NUP = "extra_nup";
    public static final String EXTRA_PAGE_COUNT = "extra_page_count";
    public static final String EXTRA_PAGE_FROM = "extra_page_from";
    public static final String EXTRA_PAGE_TO = "extra_page_to";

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
            "1 photo / page (Separate)", "2 photos / page", "4 photos / page"
    };

    private LinearLayout list;
    private LocalPrefs.PrintSettings settings;
    private PrinterInfo printer;
    private int copies = 1;
    private int nUp = 1;
    private boolean isPdf = false;
    private int pageCount = 1;
    private int pageFrom = 1;
    private int pageTo = 1;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_print_settings);

        list = findViewById(R.id.layoutSettingsList);
        settings = LocalPrefs.loadPrintSettings(this);
        printer = LocalPrefs.loadPrinter(this);
        copies = getIntent().getIntExtra(EXTRA_COPIES, 1);
        nUp = getIntent().getIntExtra(EXTRA_NUP, 1);
        isPdf = getIntent().getBooleanExtra(EXTRA_IS_PDF, false);
        pageCount = Math.max(1, getIntent().getIntExtra(EXTRA_PAGE_COUNT, 1));
        pageFrom = Math.max(1, Math.min(pageCount, getIntent().getIntExtra(EXTRA_PAGE_FROM, 1)));
        pageTo = Math.max(pageFrom, Math.min(pageCount, getIntent().getIntExtra(EXTRA_PAGE_TO, pageCount)));

        findViewById(R.id.btnSettingsBack).setOnClickListener(v -> finishWithResult());
        findViewById(R.id.btnSettingsDone).setOnClickListener(v -> finishWithResult());

        renderRows();
    }

    private void finishWithResult() {
        LocalPrefs.savePrintSettings(this, settings);
        Intent data = new Intent();
        data.putExtra(EXTRA_COPIES, copies);
        data.putExtra(EXTRA_NUP, nUp);
        data.putExtra(EXTRA_PAGE_FROM, pageFrom);
        data.putExtra(EXTRA_PAGE_TO, pageTo);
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

        // 1. Printer (live Free/Busy picker + Wi-Fi auto-connect)
        addRow("Printer", printer != null ? printer.getDisplayModel() : "Not Selected", v -> openPrinterPicker());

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

        // 3. Printing Range (PDFs only, right below Copies!)
        if (isPdf) {
            String rangeLabel = (pageFrom == 1 && pageTo == pageCount)
                    ? "Print All"
                    : ("Pages " + pageFrom + "–" + pageTo);
            addRow("Printing Range", rangeLabel, v -> openPrintingRangeDialog());
        }

        // 4. Paper Size
        addRow("Paper Size", PAPER_LABELS[settings.paper], v ->
                pick("Paper Size", PAPER_LABELS, settings.paper, w -> settings.paper = w));

        // 5. Media Type
        addRow("Media Type", MEDIA_TYPE_LABELS[settings.mediaTypeIdx], v ->
                pick("Media Type", MEDIA_TYPE_LABELS, settings.mediaTypeIdx, w -> settings.mediaTypeIdx = w));

        // 6. Layout (Borders / Borderless)
        addRow("Layout", settings.borderless ? "Borderless" : "Borders", v ->
                pick("Layout", new String[]{"Borders", "Borderless"}, settings.borderless ? 1 : 0,
                        w -> settings.borderless = (w == 1)));

        // 7. Print Quality
        addRow("Print Quality", QUALITY_LABELS[settings.qualityIdx], v ->
                pick("Print Quality", QUALITY_LABELS, settings.qualityIdx, w -> settings.qualityIdx = w));

        // 8. Paper Source
        addRow("Paper Source", PAPER_SOURCE_LABELS[settings.paperSourceIdx], v ->
                pick("Paper Source", PAPER_SOURCE_LABELS, settings.paperSourceIdx, w -> settings.paperSourceIdx = w));

        // 9. Color
        addRow("Color", settings.grayscale ? "B&W" : "Color", v ->
                pick("Color", new String[]{"Color", "B&W"}, settings.grayscale ? 1 : 0,
                        w -> settings.grayscale = (w == 1)));

        // 10. 2-Sided Printing
        addRow("2-Sided Printing", DUPLEX_LABELS[settings.duplexIdx], v ->
                pick("2-Sided Printing", DUPLEX_LABELS, settings.duplexIdx, w -> settings.duplexIdx = w));

        if (!isPdf) {
            addRow("Print Date", settings.printDate ? "On" : "Off", v -> {
                settings.printDate = !settings.printDate;
                renderRows();
            });
            addRow("Auto Correct", settings.autoCorrect ? "On" : "Off", v -> {
                settings.autoCorrect = !settings.autoCorrect;
                renderRows();
            });
            addRow("Sharpness", settings.sharpness ? "On" : "Off", v -> {
                settings.sharpness = !settings.sharpness;
                renderRows();
            });
            int nupIdx = nUp == 4 ? 2 : (nUp == 2 ? 1 : 0);
            addRow("Photos / Page", NUP_LABELS[nupIdx], v ->
                    pick("Photos / Page", NUP_LABELS, nupIdx, w -> nUp = (w == 2 ? 4 : (w == 1 ? 2 : 1))));
        }

        addRow("Print Method", settings.useSystemPrint ? "Android Print Service" : "Direct Wi-Fi IPP", v ->
                pick("Print Method", new String[]{"Direct Wi-Fi IPP", "Android Print Service"},
                        settings.useSystemPrint ? 1 : 0, w -> settings.useSystemPrint = (w == 1)));
    }

    private void openPrinterPicker() {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
        if (saved.isEmpty()) {
            Toast.makeText(this, "No saved printers. Add one from the Home screen.", Toast.LENGTH_LONG).show();
            return;
        }
        List<String> rows = new ArrayList<>();
        for (PrinterInfo p : saved) {
            String active = (printer != null && p.host.equalsIgnoreCase(printer.host)) ? " [Active]" : "";
            rows.add(p.getDisplayModel() + active + "\n" + p.host + " · Checking status...");
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, rows);

        AlertDialog dlg = new MaterialAlertDialogBuilder(this)
                .setTitle("Select Printer")
                .setAdapter(adapter, (d, which) -> {
                    PrinterInfo chosen = saved.get(which);
                    printer = chosen;
                    LocalPrefs.savePrinter(this, chosen);
                    if (chosen.wifiSsid != null && !chosen.wifiSsid.trim().isEmpty()) {
                        PrinterWifiHelper.connect(this, chosen.wifiSsid, chosen.wifiPassword, new PrinterWifiHelper.Callback() {
                            @Override public void onConnected() {
                                if (!isFinishing()) {
                                    Toast.makeText(PrintSettingsActivity.this, "Connected to " + chosen.getDisplayModel(), Toast.LENGTH_SHORT).show();
                                }
                            }
                            @Override public void onUnavailable(String reason) {
                                if (!isFinishing()) {
                                    Toast.makeText(PrintSettingsActivity.this, reason, Toast.LENGTH_LONG).show();
                                }
                            }
                        });
                    } else {
                        PrinterWifiHelper.release(this);
                    }
                    renderRows();
                })
                .setNegativeButton("Close", null)
                .create();
        dlg.show();

        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, saved.size()));
        for (int i = 0; i < saved.size(); i++) {
            final int idx = i;
            final PrinterInfo p = saved.get(i);
            pool.execute(() -> {
                PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(p);
                if (st.ok) LocalPrefs.updatePrinterMetadata(this, p);
                String statusText = !st.ok ? "● Offline"
                        : (st.stateCode == 3 ? "● Free (Ready)"
                        : (st.stateCode == 4 ? "● Busy (Printing)" : "● Online"));
                String active = (printer != null && p.host.equalsIgnoreCase(printer.host)) ? " [Active]" : "";
                mainHandler.post(() -> {
                    if (isFinishing() || !dlg.isShowing()) return;
                    rows.set(idx, p.getDisplayModel() + active + "\n" + p.host + " · " + statusText);
                    adapter.notifyDataSetChanged();
                });
            });
        }
        pool.shutdown();
    }

    private void openPrintingRangeDialog() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding((int) (20 * d), (int) (14 * d), (int) (20 * d), (int) (6 * d));

        TextView lblFrom = new TextView(this);
        lblFrom.setText("From  ");
        lblFrom.setTextSize(15f);
        lblFrom.setTextColor(Color.BLACK);

        EditText edtFrom = new EditText(this);
        edtFrom.setInputType(InputType.TYPE_CLASS_NUMBER);
        edtFrom.setGravity(Gravity.CENTER);
        edtFrom.setText(String.valueOf(pageFrom));
        edtFrom.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView lblTo = new TextView(this);
        lblTo.setText("   to   ");
        lblTo.setTextSize(15f);
        lblTo.setTextColor(Color.BLACK);

        EditText edtTo = new EditText(this);
        edtTo.setInputType(InputType.TYPE_CLASS_NUMBER);
        edtTo.setGravity(Gravity.CENTER);
        edtTo.setText(String.valueOf(pageTo));
        edtTo.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        box.addView(lblFrom);
        box.addView(edtFrom);
        box.addView(lblTo);
        box.addView(edtTo);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Printing Range (1–" + pageCount + ")")
                .setView(box)
                .setPositiveButton("Apply", (dlg, w) -> {
                    try {
                        int f = Integer.parseInt(edtFrom.getText().toString().trim());
                        int t = Integer.parseInt(edtTo.getText().toString().trim());
                        f = Math.max(1, Math.min(pageCount, f));
                        t = Math.max(1, Math.min(pageCount, t));
                        if (f > t) { int tmp = f; f = t; t = tmp; }
                        pageFrom = f;
                        pageTo = t;
                    } catch (Exception ignored) {
                        pageFrom = 1;
                        pageTo = pageCount;
                    }
                    renderRows();
                })
                .setNeutralButton("Print All", (dlg, w) -> {
                    pageFrom = 1;
                    pageTo = pageCount;
                    renderRows();
                })
                .setNegativeButton("Cancel", null)
                .show();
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
        tv.setLayoutParams(new LinearLayout.LayoutParams((int) (42 * d), (int) (34 * d)));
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
