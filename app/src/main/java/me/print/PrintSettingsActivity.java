package me.print;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import androidx.annotation.NonNull;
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
import me.print.ui.AppDialog;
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
    public static final String EXTRA_PAGE_RANGE = "extra_page_range";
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

    private LinearLayout list;
    private LinearLayout cardsContainer;
    private ImageButton btnRefresh;

    private PrinterInfo printer;
    private LocalPrefs.PrintSettings settings;
    private PrinterCapabilities caps;

    private final List<PrinterInfo> livePrinters = new ArrayList<>();
    private final Map<String, PrinterInfo.PrinterStatus> liveStatuses = new HashMap<>();
    private boolean searching = false;
    private long lastDiscoveryMs = 0L;
    private boolean lastOnRouterMode = false;
    private boolean lastWifiEnabled = false;
    private Runnable debouncedRefreshRunnable = null;
    private static final long AUTO_DISCOVERY_COOLDOWN_MS = 30_000L;
    private PrinterDiscovery discovery;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private BroadcastReceiver scanReceiver;
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private int copies = 1;
    private int nUp = 1;
    private boolean isPdf = false;
    private int pageCount = 1;
    private int pageFrom = 1;
    private int pageTo = 1;
    private String pageRangeSpec = "";
    private LocalPrefs.PrintSettings initialSettings;
    private String initialPrinterKey = "";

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
        initialPrinterKey = key;
        caps = LocalPrefs.loadCapabilities(this, key);
        settings = LocalPrefs.loadPrintSettings(this, key);
        caps.clamp(settings);
        initialSettings = copyPrintSettings(settings);

        copies = getIntent().getIntExtra(EXTRA_COPIES, 1);
        nUp = 1;
        settings.useSystemPrint = false;
        isPdf = getIntent().getBooleanExtra(EXTRA_IS_PDF, false);
        pageCount = Math.max(1, getIntent().getIntExtra(EXTRA_PAGE_COUNT, 1));
        pageFrom = Math.max(1, Math.min(pageCount, getIntent().getIntExtra(EXTRA_PAGE_FROM, 1)));
        pageTo = Math.max(pageFrom, Math.min(pageCount, getIntent().getIntExtra(EXTRA_PAGE_TO, pageCount)));
        String incomingRange = getIntent().getStringExtra(EXTRA_PAGE_RANGE);
        pageRangeSpec = incomingRange == null ? "" : incomingRange.trim();

        findViewById(R.id.btnSettingsBack).setOnClickListener(v -> cancelAndFinish());
        findViewById(R.id.btnSettingsDone).setOnClickListener(v -> finishWithResult());
        findViewById(R.id.btnSettingsEnterIp).setOnClickListener(v -> showQuickEnterIpDialog());
        btnRefresh.setOnClickListener(v -> {
            if (!PrinterWifiHelper.isWifiEnabled(this)) {
                PrinterWifiHelper.showWifiDisabledDialog(this);
                return;
            }
            v.animate().rotationBy(360f).setDuration(450).start();
            startLiveDiscovery(true);
        });

        me.print.ui.UiTooltips.set(findViewById(R.id.btnSettingsBack), "Back");
        me.print.ui.UiTooltips.set(btnRefresh, "Refresh live printers & status");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnSettingsEnterIp), "Add printer by IP address");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnSettingsDone), "Save settings & return");

        discovery = new PrinterDiscovery(this);
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        renderPrinterCards();
        renderRows();
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerNetworkWatchers();
        startLiveDiscovery();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (debouncedRefreshRunnable != null) {
            mainHandler.removeCallbacks(debouncedRefreshRunnable);
            debouncedRefreshRunnable = null;
        }
        unregisterNetworkWatchers();
        if (discovery != null) discovery.stop();
    }

    private void registerNetworkWatchers() {
        if (scanReceiver == null) {
            scanReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (isFinishing() || isDestroyed()) return;
                    if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction())
                            && PrinterWifiHelper.isWifiConnected(PrintSettingsActivity.this)
                            && !PrinterWifiHelper.isOnRouterWifi(PrintSettingsActivity.this)) {
                        mergeDirectSsids();
                    }
                }
            };
            try {
                registerReceiver(scanReceiver, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
            } catch (Exception ignored) {}
        }

        if (connectivityManager != null && wifiCallback == null) {
            wifiCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (!PrinterWifiHelper.isBoundNetworkAlive(PrintSettingsActivity.this)) {
                            scheduleDebouncedDiscovery(false, 1000);
                        }
                    });
                }

                @Override
                public void onLost(@NonNull Network network) {
                    boolean wasPrinterNet = PrinterWifiHelper.isPrinterNetwork(PrintSettingsActivity.this, network);
                    if (PrinterWifiHelper.isBoundNetworkAlive(PrintSettingsActivity.this) && !wasPrinterNet) {
                        return;
                    }
                    mainHandler.post(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            scheduleDebouncedDiscovery(wasPrinterNet, 1200);
                        }
                    });
                }
            };
            try {
                NetworkRequest req = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .build();
                connectivityManager.registerNetworkCallback(req, wifiCallback);
            } catch (Exception ignored) {}
        }
    }

    private void scheduleDebouncedDiscovery(boolean force, long delayMs) {
        if (debouncedRefreshRunnable != null) {
            mainHandler.removeCallbacks(debouncedRefreshRunnable);
        }
        debouncedRefreshRunnable = () -> {
            debouncedRefreshRunnable = null;
            if (!isFinishing() && !isDestroyed()) {
                startLiveDiscovery(force);
            }
        };
        mainHandler.postDelayed(debouncedRefreshRunnable, delayMs);
    }

    private void unregisterNetworkWatchers() {
        if (scanReceiver != null) {
            try { unregisterReceiver(scanReceiver); } catch (Exception ignored) {}
            scanReceiver = null;
        }
        if (connectivityManager != null && wifiCallback != null) {
            try { connectivityManager.unregisterNetworkCallback(wifiCallback); } catch (Exception ignored) {}
            wifiCallback = null;
        }
    }

    private void startLiveDiscovery() {
        startLiveDiscovery(false);
    }

    private void startLiveDiscovery(boolean force) {
        boolean wifiEnabled = PrinterWifiHelper.isWifiEnabled(this);
        boolean onRouter = PrinterWifiHelper.isOnRouterWifi(this);
        boolean modeChanged = (wifiEnabled != lastWifiEnabled) || (onRouter != lastOnRouterMode);
        boolean boundAlive = printer != null
                && printer.wifiSsid != null
                && !printer.wifiSsid.trim().isEmpty()
                && PrinterWifiHelper.isBoundTo(this, printer.wifiSsid);
        long elapsed = android.os.SystemClock.elapsedRealtime() - lastDiscoveryMs;

        if (!wifiEnabled) {
            lastWifiEnabled = false;
            lastOnRouterMode = false;
            if (discovery != null) discovery.stop();
            livePrinters.clear();
            liveStatuses.clear();
            searching = false;
            renderPrinterCards();
            return;
        }

        if (boundAlive) {
            boolean present = false;
            for (PrinterInfo p : livePrinters) {
                if (p.getUniqueKey().equals(printer.getUniqueKey())) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                livePrinters.add(0, printer);
            }
        }

        if (!PrinterWifiHelper.shouldTriggerAutoDiscovery(
                force, true, modeChanged, !livePrinters.isEmpty(), boundAlive, elapsed, AUTO_DISCOVERY_COOLDOWN_MS)) {
            renderPrinterCards();
            if (printer != null) {
                fetchPrinterStatusAndCaps(printer);
            }
            return;
        }

        lastWifiEnabled = true;
        lastOnRouterMode = onRouter;
        lastDiscoveryMs = android.os.SystemClock.elapsedRealtime();

        if (discovery != null) discovery.stop();
        if (force || modeChanged) {
            livePrinters.clear();
            liveStatuses.clear();
            if (boundAlive) {
                livePrinters.add(printer);
            }
        }

        searching = livePrinters.isEmpty();
        if (!onRouter) {
            mergeDirectSsids();
            PrinterWifiHelper.startWifiScan(this);
        }
        renderPrinterCards();
        if (discovery != null && PrinterWifiHelper.isWifiConnected(this)) {
            discovery.start(5000, new PrinterDiscovery.Callback() {
                @Override
                public void onUpdate(List<PrinterInfo> printers) {
                    if (isFinishing() || isDestroyed()) return;
                    List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(PrintSettingsActivity.this);
                    boolean showAll = LocalPrefs.isShowAllNearbyPrinters(PrintSettingsActivity.this);
                    for (PrinterInfo np : printers) {
                        for (PrinterInfo s : saved) {
                            if (s.host != null && s.host.equalsIgnoreCase(np.host)
                                    && (s.wifiSsid == null || s.wifiSsid.isEmpty())) {
                                np.isSaved = true;
                                if (s.name != null && !s.name.isEmpty()) np.name = s.name;
                                np.wifiSsid = s.wifiSsid;
                                np.wifiPassword = s.wifiPassword;
                                if (s.ippUseTls) np.ippUseTls = true;
                                if (s.esclUseTls) np.esclUseTls = true;
                                break;
                            }
                        }
                        if (!showAll && !me.print.ui.PrinterPickerDialog.isMyPrinter(
                                saved, np.host, np.wifiSsid, np.getDisplayModel())) {
                            continue;
                        }
                        boolean exists = false;
                        for (int i = 0; i < livePrinters.size(); i++) {
                            PrinterInfo ex = livePrinters.get(i);
                            if (ex.getUniqueKey().equals(np.getUniqueKey())
                                    || (!onRouter && "192.168.223.1".equals(np.host)
                                    && ex.normalizedModelKey().equals(np.normalizedModelKey()))) {
                                exists = true;
                                break;
                            }
                        }
                        if (!exists) {
                            livePrinters.add(np);
                            fetchPrinterStatusAndCaps(np);
                        }
                    }
                    renderPrinterCards();
                }

                @Override
                public void onFinished(List<PrinterInfo> printers) {
                    if (isFinishing() || isDestroyed()) return;
                    searching = false;
                    renderPrinterCards();
                }
            });
        }
    }

    private void mergeDirectSsids() {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
        boolean showAll = LocalPrefs.isShowAllNearbyPrinters(this);
        List<String> ssids = PrinterWifiHelper.getVisibleEpsonDirectSsids(this, false);
        for (String ssid : ssids) {
            String model = PrinterWifiHelper.extractModelFromDirectSsid(ssid);
            if (!showAll && !me.print.ui.PrinterPickerDialog.isMyPrinter(saved, "192.168.223.1", ssid, model)) {
                continue;
            }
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
            PrinterInfo dp = match != null ? match : new PrinterInfo(model, "192.168.223.1");
            if (match == null) {
                dp.wifiSsid = ssid;
                dp.supportsPrint = true;
                dp.supportsScan = true;
            }
            livePrinters.add(dp);
            fetchPrinterStatusAndCaps(dp);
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
            PrinterWifiHelper.releaseIfNotSameNetwork(this, chosen);
            fetchPrinterStatusAndCaps(chosen);
        }
    }

    private void renderPrinterCards() {
        boolean wifiEnabled = PrinterWifiHelper.isWifiEnabled(this);
        boolean wifiConnected = PrinterWifiHelper.isWifiConnected(this);
        me.print.ui.DynamicPrinterCardsHelper.render(
                this,
                cardsContainer,
                livePrinters,
                printer,
                liveStatuses,
                wifiEnabled,
                wifiConnected,
                searching,
                new me.print.ui.DynamicPrinterCardsHelper.Callbacks() {
                    @Override
                    public void onSwitchPrinter(PrinterInfo chosen) {
                        switchToPrinter(chosen);
                    }

                    @Override
                    public void onOpenPicker() {
                        me.print.ui.PrinterPickerDialog.show(PrintSettingsActivity.this, printer, "Printers", false, picked -> {
                            boolean exists = false;
                            for (PrinterInfo ex : livePrinters) {
                                if (ex.getUniqueKey().equals(picked.getUniqueKey())) {
                                    exists = true;
                                    break;
                                }
                            }
                            if (!exists) livePrinters.add(picked);
                            switchToPrinter(picked);
                        });
                    }

                    @Override
                    public void onTapActive(PrinterInfo active) {
                        fetchPrinterStatusAndCaps(active);
                    }
                });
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

        AppDialog.customView(
                this,
                "Enter Printer IP",
                null,
                box,
                true,
                "Cancel",
                null,
                "Save & Select",
                () -> {
                    String ip = edtIp.getText().toString().trim();
                    if (ip.isEmpty()) return;
                    String name = edtName.getText().toString().trim();
                    if (name.isEmpty()) name = "EPSON Printer (" + ip + ")";
                    PrinterInfo p = new PrinterInfo(name, ip);
                    p.supportsPrint = true;
                    p.supportsScan = true;
                    livePrinters.add(p);
                    switchToPrinter(p);
                });
    }

    private void finishWithResult() {
        String key = printer != null ? printer.getUniqueKey() : "";
        settings.useSystemPrint = false;
        nUp = 1;
        caps.clamp(settings);
        LocalPrefs.savePrintSettings(this, key, settings);
        Intent data = new Intent();
        data.putExtra(EXTRA_COPIES, copies);
        data.putExtra(EXTRA_NUP, 1);
        data.putExtra(EXTRA_PAGE_FROM, pageFrom);
        data.putExtra(EXTRA_PAGE_TO, pageTo);
        data.putExtra(EXTRA_PAGE_RANGE, pageRangeSpec);
        data.putExtra(EXTRA_PRINTER_KEY, key);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    public void onBackPressed() {
        cancelAndFinish();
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
        me.print.ui.UiTooltips.set(btnMinus, "Decrease copies");
        TextView txtVal = new TextView(this);
        txtVal.setText(String.valueOf(copies));
        txtVal.setTextColor(Color.BLACK);
        txtVal.setTextSize(16f);
        txtVal.setGravity(Gravity.CENTER);
        txtVal.setMinWidth((int) (40 * d));
        TextView btnPlus = makeStepButton("+");
        me.print.ui.UiTooltips.set(btnPlus, "Increase copies");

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

        // 2. Printing Range (multi-page PDFs only)
        if (isPdf && pageCount > 1) {
            String rangeLabel;
            if (pageRangeSpec != null && !pageRangeSpec.isEmpty() && !"All".equalsIgnoreCase(pageRangeSpec)) {
                rangeLabel = "Pages " + pageRangeSpec;
            } else if (pageFrom == 1 && pageTo == pageCount) {
                rangeLabel = "Print All";
            } else {
                rangeLabel = "Pages " + pageFrom + "–" + pageTo;
            }
            addRow("Printing Range", rangeLabel, v -> openPrintingRangeDialog());
        }

        // 3. Paper Size (dynamic full list from IPP media-supported via PaperSizeMapper)
        List<me.print.print.PaperSizeMapper.PaperOption> paperOptions =
                me.print.print.PaperSizeMapper.fromSupportedMedia(caps.supportedMedia);
        String activeKw = (settings.mediaKeyword != null && !settings.mediaKeyword.trim().isEmpty())
                ? settings.mediaKeyword
                : me.print.print.PrintHelper.getIppMediaKeyword(settings.paper);
        int curPaperIdx = me.print.print.PaperSizeMapper.indexForKeyword(paperOptions, activeKw);
        String[] paperLabels = new String[paperOptions.size()];
        for (int i = 0; i < paperOptions.size(); i++) {
            paperLabels[i] = paperOptions.get(i).label;
        }
        if (paperOptions.size() > 1) {
            addRow("Paper Size", paperLabels[curPaperIdx], v ->
                    pick("Paper Size", paperLabels, curPaperIdx, which -> {
                        me.print.print.PaperSizeMapper.PaperOption chosen = paperOptions.get(which);
                        settings.mediaKeyword = chosen.keyword;
                        settings.paper = me.print.print.PaperSizeMapper.legacyPaperIndex(chosen.keyword);
                    }));
        } else if (paperOptions.size() == 1) {
            settings.mediaKeyword = paperOptions.get(0).keyword;
            settings.paper = me.print.print.PaperSizeMapper.legacyPaperIndex(settings.mediaKeyword);
        }

        // 4. Media Type (filtered to supported)
        addFilteredRow("Media Type", MEDIA_TYPE_LABELS,
                new boolean[]{caps.supportsMediaTypeIndex(0), caps.supportsMediaTypeIndex(1), caps.supportsMediaTypeIndex(2)},
                settings.mediaTypeIdx, w -> settings.mediaTypeIdx = w);

        // 5. Layout (Photos on compatible sizes only — hide for PDFs, Envelopes, Legal, B5, A5, A6)
        String activeKwLower = activeKw == null ? "" : activeKw.toLowerCase(java.util.Locale.US);
        boolean sizeAllowsBorderless = !(activeKwLower.contains("envelope")
                || activeKwLower.contains("number-10")
                || activeKwLower.contains("_legal_")
                || activeKwLower.contains("_b5_")
                || activeKwLower.contains("_b6_")
                || activeKwLower.contains("_a5_")
                || activeKwLower.contains("_a6_"));
        if (!isPdf && caps.supportsBorderless && sizeAllowsBorderless) {
            addRow("Layout", settings.borderless ? "Borderless" : "Borders", v ->
                    pick("Layout", new String[]{"Borders", "Borderless"}, settings.borderless ? 1 : 0,
                            w -> settings.borderless = (w == 1)));
        } else if (settings.borderless && (!sizeAllowsBorderless || isPdf)) {
            settings.borderless = false;
        }

        // 6. Print Quality (filtered to supported)
        addFilteredRow("Print Quality", QUALITY_LABELS,
                new boolean[]{caps.supportsQualityIndex(0), caps.supportsQualityIndex(1), caps.supportsQualityIndex(2)},
                settings.qualityIdx, w -> settings.qualityIdx = w);

        // 6b. Density (Low / Standard / High presets + manual 9-dot -4..+4 bar)
        addRow("Density", me.print.print.PrintDensityHelper.formatRowSummary(settings.density), v ->
                me.print.ui.DensityPickerDialog.show(this, settings.density, chosenDensity -> {
                    settings.density = chosenDensity;
                    String key = printer != null ? printer.getUniqueKey() : "";
                    LocalPrefs.savePrintSettings(this, key, settings);
                    renderRows();
                }));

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

        // 9. 2-Sided Printing (Documents only & strictly hide if printer does not support duplex)
        if (isPdf && caps.supportsAnyDuplex()) {
            addFilteredRow("2-Sided Printing", DUPLEX_LABELS,
                    new boolean[]{true, caps.supportsDuplexLongEdge, caps.supportsDuplexShortEdge},
                    settings.duplexIdx, w -> settings.duplexIdx = w);
        }

        if (!isPdf) {
            addSwitchRow("Print Date", settings.printDate,
                    "Stamp today's date in the corner of printed photos",
                    checked -> {
                        settings.printDate = checked;
                        String key = printer != null ? printer.getUniqueKey() : "";
                        LocalPrefs.savePrintSettings(this, key, settings);
                    });
            addSwitchRow("Auto Correct", settings.autoCorrect,
                    "Automatically enhance brightness and contrast",
                    checked -> {
                        settings.autoCorrect = checked;
                        String key = printer != null ? printer.getUniqueKey() : "";
                        LocalPrefs.savePrintSettings(this, key, settings);
                    });
            addSwitchRow("Sharpness", settings.sharpness,
                    "Boost image crispness before printing",
                    checked -> {
                        settings.sharpness = checked;
                        String key = printer != null ? printer.getUniqueKey() : "";
                        LocalPrefs.savePrintSettings(this, key, settings);
                    });
        }
        // Remove trailing divider so the bottom edge of the rounded card stays clean
        int count = list.getChildCount();
        if (count > 0 && "divider".equals(list.getChildAt(count - 1).getTag())) {
            list.removeViewAt(count - 1);
        }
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
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (20 * d), (int) (12 * d), (int) (20 * d), (int) (6 * d));

        TextView hint = new TextView(this);
        hint.setText("Enter pages or ranges, e.g. 2-5 or 1,3,5-7 (max " + pageCount + ")");
        hint.setTextSize(13f);
        hint.setTextColor(Color.parseColor("#5F6B7A"));
        box.addView(hint);

        EditText edtRange = new EditText(this);
        edtRange.setSingleLine(true);
        edtRange.setHint("e.g. 1,3,5-7");
        String cur = (pageRangeSpec != null && !pageRangeSpec.isEmpty())
                ? pageRangeSpec
                : ((pageFrom == 1 && pageTo == pageCount) ? "" : (pageFrom + "-" + pageTo));
        edtRange.setText(cur);
        edtRange.setSelection(edtRange.getText().length());
        box.addView(edtRange);

        final AppDialog.Builder rangeBuilder = new AppDialog.Builder(this)
                .setTitle("Printing Range (1–" + pageCount + ")")
                .setView(box)
                .setNeutralButton("Print All", () -> {
                    pageFrom = 1;
                    pageTo = pageCount;
                    pageRangeSpec = "";
                    renderRows();
                })
                .setNegativeButton("Cancel", null);
        final android.app.Dialog[] dlgRef = new android.app.Dialog[1];
        rangeBuilder.setPositiveButtonKeepOpen("Apply", () -> {
            String raw = edtRange.getText() == null ? "" : edtRange.getText().toString().trim();
            if (raw.isEmpty() || "all".equalsIgnoreCase(raw)) {
                pageFrom = 1;
                pageTo = pageCount;
                pageRangeSpec = "";
                if (dlgRef[0] != null && dlgRef[0].isShowing()) dlgRef[0].dismiss();
                renderRows();
                return;
            }
            if (!raw.matches("^[0-9,\\-\\s]+$")) {
                edtRange.setError("Use numbers, commas, and dashes (e.g. 1,3,5-7)");
                return;
            }
            List<Integer> parsed = me.print.print.PrintHelper.parsePageRange(raw, pageCount);
            if (parsed.isEmpty()) {
                edtRange.setError("No valid pages between 1 and " + pageCount);
                return;
            }
            int minP = parsed.get(0) + 1;
            int maxP = minP;
            for (int idx : parsed) {
                int p = idx + 1;
                if (p < minP) minP = p;
                if (p > maxP) maxP = p;
            }
            pageFrom = minP;
            pageTo = maxP;
            pageRangeSpec = raw.replaceAll("\\s+", "");
            if (dlgRef[0] != null && dlgRef[0].isShowing()) dlgRef[0].dismiss();
            renderRows();
        });
        dlgRef[0] = rangeBuilder.show();
    }

    private static LocalPrefs.PrintSettings copyPrintSettings(LocalPrefs.PrintSettings src) {
        LocalPrefs.PrintSettings c = new LocalPrefs.PrintSettings();
        if (src == null) return c;
        c.paper = src.paper;
        c.mediaKeyword = src.mediaKeyword;
        c.borderless = src.borderless;
        c.grayscale = src.grayscale;
        c.qualityIdx = src.qualityIdx;
        c.duplexIdx = src.duplexIdx;
        c.useSystemPrint = src.useSystemPrint;
        c.mediaTypeIdx = src.mediaTypeIdx;
        c.paperSourceIdx = src.paperSourceIdx;
        c.printDate = src.printDate;
        c.autoCorrect = src.autoCorrect;
        c.sharpness = src.sharpness;
        c.density = src.density;
        return c;
    }

    private void cancelAndFinish() {
        String curKey = printer != null ? printer.getUniqueKey() : "";
        if (initialSettings != null && curKey.equals(initialPrinterKey)) {
            LocalPrefs.savePrintSettings(this, initialPrinterKey, initialSettings);
        }
        setResult(RESULT_CANCELED);
        finish();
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
        btn.setTextSize(19f);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setTextColor(Color.parseColor("#002B80"));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#F1F5F9"));
        bg.setCornerRadius(8f * d);
        btn.setBackground(bg);
        btn.setGravity(Gravity.CENTER);
        btn.setWidth((int) (40 * d));
        btn.setHeight((int) (34 * d));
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

    private interface SwitchCallback {
        void onToggle(boolean checked);
    }

    private void addSwitchRow(String title, boolean initialChecked, String tooltipText, SwitchCallback cb) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Color.WHITE);
        row.setPadding((int) (16 * d), (int) (10 * d), (int) (12 * d), (int) (10 * d));
        row.setMinimumHeight((int) (50 * d));
        row.setClickable(false);
        row.setFocusable(false);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(Color.BLACK);
        t.setTextSize(15.5f);
        t.setTypeface(null, Typeface.BOLD);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        androidx.appcompat.widget.SwitchCompat sw = new androidx.appcompat.widget.SwitchCompat(this);
        sw.setChecked(initialChecked);
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{-android.R.attr.state_checked}
        };
        android.content.res.ColorStateList thumbColors = new android.content.res.ColorStateList(
                states, new int[]{Color.parseColor("#002B80"), Color.WHITE});
        android.content.res.ColorStateList trackColors = new android.content.res.ColorStateList(
                states, new int[]{Color.parseColor("#8CA8DB"), Color.parseColor("#CBD5E1")});
        sw.setThumbTintList(thumbColors);
        sw.setTrackTintList(trackColors);
        me.print.ui.UiTooltips.set(sw, tooltipText);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> cb.onToggle(isChecked));
        row.addView(sw);

        list.addView(row);
        addDivider();
    }

    private void addDivider() {
        float d = getResources().getDisplayMetrics().density;
        View line = new View(this);
        line.setTag("divider");
        line.setBackgroundColor(Color.parseColor("#E5EAF2"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) Math.max(1f, d));
        lp.leftMargin = (int) (16 * d);
        lp.rightMargin = (int) (16 * d);
        list.addView(line, lp);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        unregisterNetworkWatchers();
        if (discovery != null) discovery.stop();
        executor.shutdownNow();
    }
}
