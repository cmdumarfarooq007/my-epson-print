package me.print;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterCapabilities;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LocalPrefs;
import me.print.net.PrinterDiscovery;
import me.print.net.PrinterWifiHelper;

/**
 * Dynamic per-printer Print Settings screen:
 * - Inline live printer cards at top (matching Home screen Option B)
 * - Strictly hides unsupported rows (duplex, color, paper source, borderless)
 * - Filters Paper Size / Media Type / Print Quality to supported options
 * - Persists settings & cached capabilities per printer uniqueKey
 */
public class PrintSettingsActivity extends AppCompatActivity {
    public static final String EXTRA_COPIES = "extra_copies";
    public static final String EXTRA_IS_PDF = "extra_is_pdf";
    public static final String EXTRA_NUP = "extra_nup";
    public static final String EXTRA_PAGE_COUNT = "extra_page_count";
    public static final String EXTRA_PAGE_FROM = "extra_page_from";
    public static final String EXTRA_PAGE_TO = "extra_page_to";
    public static final String EXTRA_PRINTER_KEY = "extra_printer_key";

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
    private LinearLayout cardsContainer;
    private ImageButton btnRefresh;

    private PrinterInfo printer;
    private LocalPrefs.PrintSettings settings;
    private PrinterCapabilities caps;

    private final List<PrinterInfo> livePrinters = new ArrayList<>();
    private final Map<String, PrinterInfo.PrinterStatus> liveStatuses = new HashMap<>();
    private PrinterDiscovery discovery;
    private BroadcastReceiver scanReceiver;
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private int copies = 1;
    private int nUp = 1;
    private boolean isPdf = false;
    private int pageCount = 1;
    private int pageFrom = 1;
    private int pageTo = 1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_print_settings);

        list = findViewById(R.id.layoutSettingsList);
        cardsContainer = findViewById(R.id.layoutInlinePrinterCards);
        btnRefresh = findViewById(R.id.btnSettingsRefresh);

        printer = LocalPrefs.loadPrinter(this);
        String key = printer != null ? printer.getUniqueKey() : "";
        caps = LocalPrefs.loadCapabilities(this, key);
        settings = LocalPrefs.loadPrintSettings(this, key);
        caps.clamp(settings);

        copies = getIntent().getIntExtra(EXTRA_COPIES, 1);
        nUp = getIntent().getIntExtra(EXTRA_NUP, 1);
        isPdf = getIntent().getBooleanExtra(EXTRA_IS_PDF, false);
        pageCount = Math.max(1, getIntent().getIntExtra(EXTRA_PAGE_COUNT, 1));
        pageFrom = Math.max(1, Math.min(pageCount, getIntent().getIntExtra(EXTRA_PAGE_FROM, 1)));
        pageTo = Math.max(pageFrom, Math.min(pageCount, getIntent().getIntExtra(EXTRA_PAGE_TO, pageCount)));

        findViewById(R.id.btnSettingsBack).setOnClickListener(v -> finishWithResult());
        findViewById(R.id.btnSettingsDone).setOnClickListener(v -> finishWithResult());
        findViewById(R.id.btnSettingsEnterIp).setOnClickListener(v -> showQuickEnterIpDialog());
        btnRefresh.setOnClickListener(v -> {
            v.animate().rotationBy(360f).setDuration(450).start();
            startLiveDiscovery();
        });

        discovery = new PrinterDiscovery(this);
        registerScanReceiver();
        renderPrinterCards();
        renderRows();

        if (printer != null) {
            fetchPrinterStatusAndCaps(printer);
        }
        startLiveDiscovery();
    }

    private void registerScanReceiver() {
        scanReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (isFinishing() || isDestroyed()) return;
                if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction())
                        && !PrinterWifiHelper.isOnRouterWifi(PrintSettingsActivity.this)) {
                    mergeDirectSsids();
                }
            }
        };
        try {
            registerReceiver(scanReceiver, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
        } catch (Exception ignored) {}
    }

    private void startLiveDiscovery() {
        if (discovery != null) discovery.stop();
        livePrinters.clear();
        if (printer != null) {
            livePrinters.add(printer);
        }
        boolean onRouter = PrinterWifiHelper.isOnRouterWifi(this);
        if (!onRouter) {
            mergeDirectSsids();
            PrinterWifiHelper.startWifiScan(this);
        }
        renderPrinterCards();
        if (discovery != null) {
            discovery.start(5000, new PrinterDiscovery.Callback() {
                @Override
                public void onUpdate(List<PrinterInfo> printers) {
                    if (isFinishing() || isDestroyed()) return;
                    List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(PrintSettingsActivity.this);
                    for (PrinterInfo np : printers) {
                        boolean exists = false;
                        for (int i = 0; i < livePrinters.size(); i++) {
                            PrinterInfo ex = livePrinters.get(i);
                            if (ex.getUniqueKey().equals(np.getUniqueKey())
                                    || (ex.host.equalsIgnoreCase(np.host) && ex.normalizedModelKey().equals(np.normalizedModelKey()))) {
                                exists = true;
                                break;
                            }
                        }
                        if (!exists) {
                            for (PrinterInfo s : saved) {
                                if (s.host.equalsIgnoreCase(np.host) && (s.wifiSsid == null || s.wifiSsid.isEmpty())) {
                                    np.isSaved = true;
                                    if (s.name != null && !s.name.isEmpty()) np.name = s.name;
                                    break;
                                }
                            }
                            livePrinters.add(np);
                            fetchPrinterStatusAndCaps(np);
                        }
                    }
                    renderPrinterCards();
                }

                @Override
                public void onFinished(List<PrinterInfo> printers) {}
            });
        }
    }

    private void mergeDirectSsids() {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
        List<String> ssids = PrinterWifiHelper.getVisibleEpsonDirectSsids(this, false);
        for (String ssid : ssids) {
            boolean exists = false;
            for (PrinterInfo ex : livePrinters) {
                if (ex.wifiSsid != null && ex.wifiSsid.equalsIgnoreCase(ssid)) {
                    exists = true;
                    break;
                }
            }
            if (exists) continue;
            PrinterInfo match = null;
            for (PrinterInfo s : saved) {
                if (s.wifiSsid != null && s.wifiSsid.equalsIgnoreCase(ssid)) {
                    match = s;
                    break;
                }
            }
            PrinterInfo dp = match != null ? match
                    : new PrinterInfo(PrinterWifiHelper.extractModelFromDirectSsid(ssid), "192.168.223.1");
            if (match == null) {
                dp.wifiSsid = ssid;
                dp.supportsPrint = true;
                dp.supportsScan = true;
            }
            livePrinters.add(dp);
        }
        renderPrinterCards();
    }

    private void fetchPrinterStatusAndCaps(PrinterInfo target) {
        if (target == null || executor.isShutdown()) return;
        final String key = target.getUniqueKey();
        try {
            executor.execute(() -> {
                PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(target);
                if (st.ok) {
                    LocalPrefs.updatePrinterMetadata(this, target);
                    LocalPrefs.saveCapabilities(this, key, st.capabilities);
                }
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    liveStatuses.put(key, st);
                    if (printer != null && printer.getUniqueKey().equals(key) && st.ok) {
                        caps = st.capabilities;
                        caps.clamp(settings);
                        LocalPrefs.savePrintSettings(this, key, settings);
                        renderRows();
                    }
                    renderPrinterCards();
                });
            });
        } catch (Exception ignored) {}
    }

    private void switchToPrinter(PrinterInfo chosen) {
        if (chosen == null) return;
        // Save outgoing printer's settings first
        if (printer != null) {
            LocalPrefs.savePrintSettings(this, printer.getUniqueKey(), settings);
        }
        printer = chosen;
        LocalPrefs.savePrinter(this, chosen);
        String key = chosen.getUniqueKey();
        caps = LocalPrefs.loadCapabilities(this, key);
        settings = LocalPrefs.loadPrintSettings(this, key);
        caps.clamp(settings);
        renderPrinterCards();
        renderRows();

        if (chosen.wifiSsid != null && !chosen.wifiSsid.trim().isEmpty()) {
            PrinterWifiHelper.connect(this, chosen.wifiSsid, chosen.wifiPassword, new PrinterWifiHelper.Callback() {
                @Override public void onConnected() {
                    if (!isFinishing()) fetchPrinterStatusAndCaps(chosen);
                }
                @Override public void onUnavailable(String reason) {
                    if (!isFinishing()) Toast.makeText(PrintSettingsActivity.this, reason, Toast.LENGTH_LONG).show();
                }
            });
        } else {
            PrinterWifiHelper.release(this);
            fetchPrinterStatusAndCaps(chosen);
        }
    }

    private void renderPrinterCards() {
        cardsContainer.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        int cardW = (int) (164 * d);
        int cardH = (int) (102 * d);

        if (livePrinters.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No live printers found — tap Refresh or IP");
            empty.setTextColor(Color.parseColor("#5F6B7A"));
            empty.setTextSize(13f);
            empty.setPadding((int) (8 * d), (int) (12 * d), (int) (8 * d), (int) (12 * d));
            cardsContainer.addView(empty);
            return;
        }

        for (int i = 0; i < livePrinters.size(); i++) {
            final PrinterInfo p = livePrinters.get(i);
            final String key = p.getUniqueKey();
            final boolean isSelected = printer != null && printer.getUniqueKey().equals(key);
            final PrinterInfo.PrinterStatus st = liveStatuses.get(key);

            MaterialCardView card = new MaterialCardView(this);
            card.setRadius(12f * d);
            card.setCardElevation(isSelected ? 2f * d : 1f * d);
            card.setCardBackgroundColor(isSelected ? Color.parseColor("#F0F5FF") : Color.WHITE);
            card.setStrokeColor(Color.parseColor(isSelected ? "#002B80" : "#CBD5E1"));
            card.setStrokeWidth((int) ((isSelected ? 2f : 1f) * d));
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(v -> {
                if (!isSelected) switchToPrinter(p);
                else fetchPrinterStatusAndCaps(p);
            });

            LinearLayout inner = new LinearLayout(this);
            inner.setOrientation(LinearLayout.VERTICAL);
            inner.setPadding((int) (10 * d), (int) (9 * d), (int) (10 * d), (int) (8 * d));

            // Header row: icon + short model + status dot
            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_printer);
            icon.setColorFilter(Color.parseColor(isSelected ? "#002B80" : "#64748B"));
            top.addView(icon, new LinearLayout.LayoutParams((int) (24 * d), (int) (24 * d)));

            LinearLayout txtCol = new LinearLayout(this);
            txtCol.setOrientation(LinearLayout.VERTICAL);
            txtCol.setPadding((int) (7 * d), 0, 0, 0);

            TextView nameView = new TextView(this);
            String shortName = p.getDisplayModel().replace("EPSON ", "").replace(" Series", "").trim();
            nameView.setText(shortName);
            nameView.setTextColor(Color.parseColor(isSelected ? "#002B80" : "#111827"));
            nameView.setTextSize(14f);
            nameView.setTypeface(null, Typeface.BOLD);
            nameView.setSingleLine(true);
            txtCol.addView(nameView);

            TextView stView = new TextView(this);
            String stText;
            int stColor;
            if (st != null && st.ok) {
                if (st.stateCode == 4) { stText = "● Busy"; stColor = Color.parseColor("#002B80"); }
                else if (st.stateCode == 5) { stText = "● Check"; stColor = Color.parseColor("#B42318"); }
                else { stText = "● Ready"; stColor = Color.parseColor("#15803D"); }
            } else if (p.wifiSsid != null && !p.wifiSsid.isEmpty()) {
                stText = "● Nearby"; stColor = Color.parseColor("#2563EB");
            } else {
                stText = isSelected ? "● Active" : "● Online"; stColor = Color.parseColor("#5F6B7A");
            }
            stView.setText(stText);
            stView.setTextColor(stColor);
            stView.setTextSize(11f);
            stView.setSingleLine(true);
            txtCol.addView(stView);

            top.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            inner.addView(top);

            View spacer = new View(this);
            inner.addView(spacer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // Bottom area: compact BK/C/M/Y ink bars if selected & available, otherwise "Tap to switch"
            List<PrinterInfo.InkLevel> tanks = new ArrayList<>();
            if (st != null && st.ok) {
                for (PrinterInfo.InkLevel il : st.inkLevels) {
                    if (!il.isWaste) tanks.add(il);
                }
            }
            if (isSelected && !tanks.isEmpty()) {
                LinearLayout inkRow = new LinearLayout(this);
                inkRow.setOrientation(LinearLayout.HORIZONTAL);
                inkRow.setGravity(Gravity.CENTER_VERTICAL);
                for (PrinterInfo.InkLevel il : tanks) {
                    LinearLayout c = new LinearLayout(this);
                    c.setOrientation(LinearLayout.VERTICAL);
                    c.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    clp.leftMargin = (int) (1.5f * d);
                    clp.rightMargin = (int) (1.5f * d);

                    TextView lbl = new TextView(this);
                    lbl.setText(shortenInk(il.name));
                    lbl.setTextSize(8.5f);
                    lbl.setTypeface(null, Typeface.BOLD);
                    lbl.setTextColor(Color.parseColor("#334155"));
                    c.addView(lbl);

                    FrameLayout tr = new FrameLayout(this);
                    GradientDrawable tbg = new GradientDrawable();
                    tbg.setColor(Color.parseColor("#E2E8F0"));
                    tbg.setCornerRadius(2f * d);
                    tr.setBackground(tbg);
                    c.addView(tr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (4 * d)));

                    int pct = il.level == -3 ? 100 : Math.max(0, Math.min(100, il.level));
                    if (pct > 0) {
                        LinearLayout fw = new LinearLayout(this);
                        fw.setWeightSum(100f);
                        View fill = new View(this);
                        try { fill.setBackgroundColor(Color.parseColor(il.colorHex)); }
                        catch (Exception e) { fill.setBackgroundColor(Color.DKGRAY); }
                        fw.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, pct));
                        tr.addView(fw, new FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                    }
                    inkRow.addView(c, clp);
                }
                inner.addView(inkRow);
            } else {
                TextView footer = new TextView(this);
                footer.setText(isSelected ? "Active printer" : "Tap to switch");
                footer.setTextColor(Color.parseColor("#5F6B7A"));
                footer.setTextSize(11f);
                footer.setGravity(Gravity.CENTER);
                inner.addView(footer);
            }

            card.addView(inner, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardW, cardH);
            if (i < livePrinters.size() - 1) lp.rightMargin = (int) (10 * d);
            cardsContainer.addView(card, lp);
        }
    }

    private String shortenInk(String name) {
        if (name == null) return "I";
        String l = name.toLowerCase();
        if (l.contains("black") || l.contains("bk")) return "BK";
        if (l.contains("cyan")) return "C";
        if (l.contains("magenta")) return "M";
        if (l.contains("yellow")) return "Y";
        return name.length() > 2 ? name.substring(0, 2) : name;
    }

    private void showQuickEnterIpDialog() {
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        EditText edtIp = new EditText(this);
        edtIp.setHint("Printer IP (e.g. 192.168.1.50 or 192.168.223.1)");
        edtIp.setSingleLine(true);
        edtIp.setInputType(InputType.TYPE_CLASS_TEXT);
        box.addView(edtIp);

        EditText edtName = new EditText(this);
        edtName.setHint("Model (e.g. EPSON L6460 Series)");
        edtName.setSingleLine(true);
        box.addView(edtName);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Enter Printer IP")
                .setView(box)
                .setPositiveButton("Save & Select", (d, w) -> {
                    String ip = edtIp.getText().toString().trim();
                    if (ip.isEmpty()) return;
                    String name = edtName.getText().toString().trim();
                    if (name.isEmpty()) name = "EPSON Printer (" + ip + ")";
                    PrinterInfo p = new PrinterInfo(name, ip);
                    p.supportsPrint = true;
                    p.supportsScan = true;
                    livePrinters.add(p);
                    switchToPrinter(p);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void finishWithResult() {
        String key = printer != null ? printer.getUniqueKey() : "";
        caps.clamp(settings);
        LocalPrefs.savePrintSettings(this, key, settings);
        Intent data = new Intent();
        data.putExtra(EXTRA_COPIES, copies);
        data.putExtra(EXTRA_NUP, nUp);
        data.putExtra(EXTRA_PAGE_FROM, pageFrom);
        data.putExtra(EXTRA_PAGE_TO, pageTo);
        data.putExtra(EXTRA_PRINTER_KEY, key);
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

        // 1. Copies (-  1  +)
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

        // 2. Printing Range (PDFs only)
        if (isPdf) {
            String rangeLabel = (pageFrom == 1 && pageTo == pageCount)
                    ? "Print All"
                    : ("Pages " + pageFrom + "–" + pageTo);
            addRow("Printing Range", rangeLabel, v -> openPrintingRangeDialog());
        }

        // 3. Paper Size (filtered to supported)
        addFilteredRow("Paper Size", PAPER_LABELS,
                new boolean[]{caps.supportsPaperIndex(0), caps.supportsPaperIndex(1), caps.supportsPaperIndex(2)},
                settings.paper, w -> settings.paper = w);

        // 4. Media Type (filtered to supported)
        addFilteredRow("Media Type", MEDIA_TYPE_LABELS,
                new boolean[]{caps.supportsMediaTypeIndex(0), caps.supportsMediaTypeIndex(1), caps.supportsMediaTypeIndex(2)},
                settings.mediaTypeIdx, w -> settings.mediaTypeIdx = w);

        // 5. Layout (hide row completely if borderless is unsupported)
        if (caps.supportsBorderless) {
            addRow("Layout", settings.borderless ? "Borderless" : "Borders", v ->
                    pick("Layout", new String[]{"Borders", "Borderless"}, settings.borderless ? 1 : 0,
                            w -> settings.borderless = (w == 1)));
        }

        // 6. Print Quality (filtered to supported)
        addFilteredRow("Print Quality", QUALITY_LABELS,
                new boolean[]{caps.supportsQualityIndex(0), caps.supportsQualityIndex(1), caps.supportsQualityIndex(2)},
                settings.qualityIdx, w -> settings.qualityIdx = w);

        // 7. Paper Source (strictly hide if <= 1 supported source)
        if (caps.supportedMediaSources.isEmpty() || caps.supportedMediaSources.size() > 1) {
            addFilteredRow("Paper Source", PAPER_SOURCE_LABELS,
                    new boolean[]{caps.supportsPaperSourceIndex(0), caps.supportsPaperSourceIndex(1), caps.supportsPaperSourceIndex(2)},
                    settings.paperSourceIdx, w -> settings.paperSourceIdx = w);
        }

        // 8. Color (strictly hide & force B&W if monochrome printer)
        if (caps.supportsColor) {
            addRow("Color", settings.grayscale ? "B&W" : "Color", v ->
                    pick("Color", new String[]{"Color", "B&W"}, settings.grayscale ? 1 : 0,
                            w -> settings.grayscale = (w == 1)));
        }

        // 9. 2-Sided Printing (strictly hide if printer does not support duplex)
        if (caps.supportsAnyDuplex()) {
            addFilteredRow("2-Sided Printing", DUPLEX_LABELS,
                    new boolean[]{true, caps.supportsDuplexLongEdge, caps.supportsDuplexShortEdge},
                    settings.duplexIdx, w -> settings.duplexIdx = w);
        }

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

    private void addFilteredRow(String title, String[] allLabels, boolean[] allowed,
                                int currentIdx, Choice cb) {
        List<String> shown = new ArrayList<>();
        List<Integer> origIdx = new ArrayList<>();
        int selectedShown = 0;
        for (int i = 0; i < allLabels.length; i++) {
            if (i < allowed.length && allowed[i]) {
                if (i == currentIdx) selectedShown = shown.size();
                shown.add(allLabels[i]);
                origIdx.add(i);
            }
        }
        if (shown.isEmpty()) return;
        String curLabel = allLabels[Math.max(0, Math.min(currentIdx, allLabels.length - 1))];
        if (shown.size() == 1) {
            // Only one supported option -> hide row so settings stay uncluttered
            cb.onPick(origIdx.get(0));
            return;
        }
        final int sel = selectedShown;
        final String[] opts = shown.toArray(new String[0]);
        addRow(title, curLabel, v -> pick(title, opts, sel, which -> cb.onPick(origIdx.get(which))));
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
        me.print.ui.BoxPickerDialog.show(this, title, options, current, which -> {
            cb.onPick(which);
            String key = printer != null ? printer.getUniqueKey() : "";
            LocalPrefs.savePrintSettings(this, key, settings);
            renderRows();
        });
    }

    private TextView makeStepButton(String symbol) {
        float d = getResources().getDisplayMetrics().density;
        TextView btn = new TextView(this);
        btn.setText(symbol);
        btn.setTextSize(20f);
        btn.setTextColor(Color.parseColor("#333333"));
        btn.setBackgroundColor(Color.parseColor("#D6D6D6"));
        btn.setGravity(Gravity.CENTER);
        btn.setWidth((int) (46 * d));
        btn.setHeight((int) (36 * d));
        btn.setClickable(true);
        btn.setFocusable(true);
        return btn;
    }

    private void addRow(String title, String value, View.OnClickListener click) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Color.WHITE);
        row.setPadding((int) (16 * d), (int) (14 * d), (int) (14 * d), (int) (14 * d));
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
        row.addView(v);

        list.addView(row);
        addDivider();
    }

    private void addDivider() {
        float d = getResources().getDisplayMetrics().density;
        View line = new View(this);
        line.setBackgroundColor(Color.parseColor("#E0E0E0"));
        list.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) Math.max(1f, d)));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (discovery != null) discovery.stop();
        executor.shutdownNow();
        if (scanReceiver != null) {
            try { unregisterReceiver(scanReceiver); } catch (Exception ignored) {}
            scanReceiver = null;
        }
    }
}
