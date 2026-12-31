package me.print;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import me.print.ui.AppDialog;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LocalPrefs;
import me.print.net.PrinterDiscovery;
import me.print.net.PrinterWifiHelper;
import me.print.ui.DynamicPrinterCardsHelper;
import me.print.ui.PrinterPickerDialog;

public class MainActivity extends AppCompatActivity {
    private TextView txtWifiModeBadge;
    private LinearLayout layoutDynamicPrinterArea;
    private View cardRecentPrints;
    private LinearLayout layoutRecentRows;

    private PrinterInfo currentPrinter;
    private final List<PrinterInfo> livePrinters = new ArrayList<>();
    private final Map<String, PrinterInfo.PrinterStatus> liveStatusMap = new HashMap<>();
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

    private final ActivityResultLauncher<String[]> photoPicker =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
                if (uris == null || uris.isEmpty()) return;
                if (uris.size() == 1) {
                    openPrintScreen(uris.get(0), false);
                } else {
                    for (Uri u : uris) {
                        try {
                            getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        } catch (Exception ignored) {}
                    }
                    Intent i = new Intent(this, PrintActivity.class);
                    i.setAction(Intent.ACTION_SEND_MULTIPLE);
                    i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<>(uris));
                    i.setType("image/*");
                    i.putExtra("isPdf", false);
                    if (currentPrinter != null) i.putExtra("printer", currentPrinter);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(i);
                }
            });

    private final ActivityResultLauncher<String[]> pdfPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) openPrintScreen(uri, true);
            });

    private final ActivityResultLauncher<String[]> locationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                boolean fine = Boolean.TRUE.equals(result.get(android.Manifest.permission.ACCESS_FINE_LOCATION));
                if (!fine) {
                    Toast.makeText(this, "Location permission helps detect nearby Wi-Fi Direct printers.", Toast.LENGTH_LONG).show();
                } else {
                    refreshLiveDiscovery();
                }
            });

    private void requestLocationIfNeededForWifiDirect() {
        List<String> perms = new ArrayList<>();
        if (!PrinterWifiHelper.hasLocationPermission(this)) {
            perms.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
            perms.add(android.Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
                && androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.NEARBY_WIFI_DEVICES)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            perms.add(android.Manifest.permission.NEARBY_WIFI_DEVICES);
        }
        if (!perms.isEmpty()) {
            locationPermissionLauncher.launch(perms.toArray(new String[0]));
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_main);

        txtWifiModeBadge = findViewById(R.id.txtWifiModeBadge);
        layoutDynamicPrinterArea = findViewById(R.id.layoutDynamicPrinterArea);
        cardRecentPrints = findViewById(R.id.cardRecentPrints);
        layoutRecentRows = findViewById(R.id.layoutRecentRows);

        discovery = new PrinterDiscovery(this);
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        currentPrinter = LocalPrefs.loadPrinter(this);

        txtWifiModeBadge.setOnClickListener(v -> showDiscoveryDialog());
        me.print.ui.UiTooltips.set(txtWifiModeBadge, "Switch or search printers (Router / Wi-Fi Direct)");
        me.print.ui.UiTooltips.set(findViewById(R.id.cardPrintPhoto), "Print photos (JPEG & PNG)");
        me.print.ui.UiTooltips.set(findViewById(R.id.cardPrintPdf), "Print PDF, Word, Excel or PowerPoint");
        me.print.ui.UiTooltips.set(findViewById(R.id.cardScan), "Scan document from flatbed or ADF");
        me.print.ui.UiTooltips.set(findViewById(R.id.cardStatus), "Check ink levels, maintenance box & diagnostics");

        findViewById(R.id.cardPrintPhoto).setOnClickListener(v ->
                photoPicker.launch(new String[]{"image/*"}));
        findViewById(R.id.cardPrintPdf).setOnClickListener(v ->
                pdfPicker.launch(new String[]{
                        "application/pdf",
                        me.print.print.OfficeConverter.MIME_DOCX,
                        me.print.print.OfficeConverter.MIME_XLSX,
                        me.print.print.OfficeConverter.MIME_PPTX,
                        me.print.print.OfficeConverter.MIME_DOC,
                        me.print.print.OfficeConverter.MIME_XLS,
                        me.print.print.OfficeConverter.MIME_PPT
                }));
        findViewById(R.id.cardScan).setOnClickListener(v -> {
            if (!ensurePrinterSelected()) return;
            Intent i = new Intent(this, ScanActivity.class);
            i.putExtra("printer", currentPrinter);
            startActivity(i);
        });
        findViewById(R.id.cardStatus).setOnClickListener(v -> {
            if (!ensurePrinterSelected()) return;
            Intent i = new Intent(this, StatusActivity.class);
            i.putExtra("printer", currentPrinter);
            startActivity(i);
        });

        renderRecentPrintsCard();
        renderPrinterHeader();
        if (!handleIncomingIntent(getIntent())) {
            requestLocationIfNeededForWifiDirect();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    /**
     * Opens incoming VIEW / SEND / SEND_MULTIPLE files inside the single MyPrint task
     * by forwarding them to PrintActivity and clearing the consumed intent so rotation
     * does not re-open the same file.
     */
    private boolean handleIncomingIntent(Intent intent) {
        if (intent == null) return false;
        String action = intent.getAction();
        if (!Intent.ACTION_VIEW.equals(action)
                && !Intent.ACTION_SEND.equals(action)
                && !Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            return false;
        }

        Intent forward = new Intent(this, PrintActivity.class);
        forward.setAction(action);
        String mime = intent.getType();
        if (currentPrinter != null) {
            forward.putExtra("printer", currentPrinter);
        }
        forward.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        boolean hasPayload = false;
        if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if ((uris == null || uris.isEmpty()) && intent.getClipData() != null) {
                uris = new ArrayList<>();
                android.content.ClipData cd = intent.getClipData();
                for (int i = 0; i < cd.getItemCount(); i++) {
                    Uri u = cd.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            }
            if (uris != null && !uris.isEmpty()) {
                forward.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                if (mime != null) forward.setType(mime);
                if (intent.getClipData() != null) forward.setClipData(intent.getClipData());
                hasPayload = true;
            }
        } else if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
                stream = intent.getClipData().getItemAt(0).getUri();
            }
            if (stream != null) {
                forward.putExtra(Intent.EXTRA_STREAM, stream);
                if (mime != null) forward.setType(mime);
                if (intent.getClipData() != null) forward.setClipData(intent.getClipData());
                hasPayload = true;
            }
        } else if (Intent.ACTION_VIEW.equals(action)) {
            Uri data = intent.getData();
            if (data != null) {
                forward.setDataAndType(data, mime);
                if (intent.getClipData() != null) forward.setClipData(intent.getClipData());
                hasPayload = true;
            }
        }

        // Clear consumed intent action/payload so rotating MainActivity won't re-launch PrintActivity
        intent.setAction(null);
        intent.setData(null);
        intent.removeExtra(Intent.EXTRA_STREAM);
        intent.setClipData(null);

        if (!hasPayload) return false;
        startActivity(forward);
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        currentPrinter = LocalPrefs.loadPrinter(this);
        renderRecentPrintsCard();
        registerNetworkWatchers();
        refreshLiveDiscovery();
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

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        unregisterNetworkWatchers();
        if (discovery != null) discovery.stop();
        executor.shutdownNow();
    }

    private void registerNetworkWatchers() {
        if (scanReceiver == null) {
            scanReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (isFinishing() || isDestroyed()) return;
                    String action = intent.getAction();
                    if (WifiManager.WIFI_STATE_CHANGED_ACTION.equals(action)) {
                        int st = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN);
                        if (st != WifiManager.WIFI_STATE_ENABLED && st != WifiManager.WIFI_STATE_DISABLED) {
                            return;
                        }
                        updateWifiBadge();
                        scheduleDebouncedRefresh(true, 600);
                    } else if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(action)) {
                        updateWifiBadge();
                        if (PrinterWifiHelper.isWifiEnabled(MainActivity.this)
                                && !PrinterWifiHelper.isOnRouterWifi(MainActivity.this)) {
                            mergeDirectSsids();
                        }
                    }
                }
            };
            try {
                IntentFilter filter = new IntentFilter();
                filter.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
                filter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
                androidx.core.content.ContextCompat.registerReceiver(
                        this, scanReceiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
            } catch (Exception ignored) {}
        }

        if (connectivityManager != null && wifiCallback == null) {
            ConnectivityManager.NetworkCallback cb;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                cb = new ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
                    @Override
                    public void onAvailable(@NonNull Network network) {
                        mainHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            updateWifiBadge();
                            if (!PrinterWifiHelper.isBoundNetworkAlive(MainActivity.this)) {
                                scheduleDebouncedRefresh(false, 1000);
                            }
                        });
                    }

                    @Override
                    public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
                        if (PrinterWifiHelper.isBoundNetworkAlive(MainActivity.this)
                                && !PrinterWifiHelper.isPrinterNetwork(MainActivity.this, network)) {
                            return;
                        }
                        android.net.TransportInfo ti = caps.getTransportInfo();
                        if (ti instanceof android.net.wifi.WifiInfo) {
                            PrinterWifiHelper.setCachedSsid(((android.net.wifi.WifiInfo) ti).getSSID());
                        }
                        mainHandler.post(() -> {
                            if (!isFinishing() && !isDestroyed()) updateWifiBadge();
                        });
                    }

                    @Override
                    public void onLost(@NonNull Network network) {
                        boolean wasPrinterNet = PrinterWifiHelper.isPrinterNetwork(MainActivity.this, network);
                        if (PrinterWifiHelper.isBoundNetworkAlive(MainActivity.this) && !wasPrinterNet) {
                            return;
                        }
                        if (wasPrinterNet) {
                            PrinterWifiHelper.setCachedSsid("");
                        }
                        mainHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            updateWifiBadge();
                            scheduleDebouncedRefresh(wasPrinterNet, 1200);
                        });
                    }
                };
            } else {
                cb = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(@NonNull Network network) {
                        mainHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            updateWifiBadge();
                            if (!PrinterWifiHelper.isBoundNetworkAlive(MainActivity.this)) {
                                scheduleDebouncedRefresh(false, 1000);
                            }
                        });
                    }

                    @Override
                    public void onLost(@NonNull Network network) {
                        boolean wasPrinterNet = PrinterWifiHelper.isPrinterNetwork(MainActivity.this, network);
                        if (PrinterWifiHelper.isBoundNetworkAlive(MainActivity.this) && !wasPrinterNet) {
                            return;
                        }
                        mainHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            updateWifiBadge();
                            scheduleDebouncedRefresh(wasPrinterNet, 1200);
                        });
                    }
                };
            }
            wifiCallback = cb;
            try {
                NetworkRequest req = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .build();
                connectivityManager.registerNetworkCallback(req, wifiCallback);
            } catch (Exception ignored) {}
        }
    }

    private void scheduleDebouncedRefresh(boolean force, long delayMs) {
        if (debouncedRefreshRunnable != null) {
            mainHandler.removeCallbacks(debouncedRefreshRunnable);
        }
        debouncedRefreshRunnable = () -> {
            debouncedRefreshRunnable = null;
            if (!isFinishing() && !isDestroyed()) {
                refreshLiveDiscovery(force);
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

    private void updateWifiBadge() {
        if (txtWifiModeBadge == null) return;
        if (!PrinterWifiHelper.isWifiEnabled(this)) {
            txtWifiModeBadge.setText("Wi-Fi Off");
        } else if (PrinterWifiHelper.isOnRouterWifi(this)) {
            txtWifiModeBadge.setText("Router");
        } else if (PrinterWifiHelper.isWifiConnected(this)) {
            txtWifiModeBadge.setText("Wi-Fi Direct");
        } else {
            txtWifiModeBadge.setText("Wi-Fi On");
        }
    }

    private void refreshLiveDiscovery() {
        refreshLiveDiscovery(false);
    }

    private void refreshLiveDiscovery(boolean force) {
        updateWifiBadge();
        boolean wifiEnabled = PrinterWifiHelper.isWifiEnabled(this);
        boolean onRouter = PrinterWifiHelper.isOnRouterWifi(this);
        boolean modeChanged = (wifiEnabled != lastWifiEnabled) || (onRouter != lastOnRouterMode);
        boolean boundAlive = currentPrinter != null
                && currentPrinter.wifiSsid != null
                && !currentPrinter.wifiSsid.trim().isEmpty()
                && PrinterWifiHelper.isBoundTo(this, currentPrinter.wifiSsid);
        long elapsed = android.os.SystemClock.elapsedRealtime() - lastDiscoveryMs;

        if (!wifiEnabled) {
            lastWifiEnabled = false;
            lastOnRouterMode = false;
            if (discovery != null) discovery.stop();
            livePrinters.clear();
            liveStatusMap.clear();
            searching = false;
            renderPrinterHeader();
            return;
        }

        // Keep the currently bound printer in livePrinters so switching screens never wipes it
        if (boundAlive) {
            boolean present = false;
            for (PrinterInfo p : livePrinters) {
                if (p.getUniqueKey().equals(currentPrinter.getUniqueKey())) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                livePrinters.add(0, currentPrinter);
            }
        }

        if (!PrinterWifiHelper.shouldTriggerAutoDiscovery(
                force, true, modeChanged, !livePrinters.isEmpty(), boundAlive, elapsed, AUTO_DISCOVERY_COOLDOWN_MS)) {
            renderPrinterHeader();
            if (currentPrinter != null) {
                probePrinterStatus(currentPrinter);
            }
            return;
        }

        lastWifiEnabled = true;
        lastOnRouterMode = onRouter;
        lastDiscoveryMs = android.os.SystemClock.elapsedRealtime();

        if (discovery != null) discovery.stop();
        // Only clear existing cards on an explicit forced refresh or mode switch
        if (force || modeChanged) {
            livePrinters.clear();
            liveStatusMap.clear();
            if (boundAlive) {
                livePrinters.add(currentPrinter);
            }
        }

        searching = livePrinters.isEmpty();
        if (!onRouter) {
            mergeDirectSsids();
            PrinterWifiHelper.startWifiScan(this);
        }
        renderPrinterHeader();

        if (discovery != null && PrinterWifiHelper.isWifiConnected(this)) {
            discovery.start(5000, new PrinterDiscovery.Callback() {
                @Override
                public void onUpdate(List<PrinterInfo> printers) {
                    if (isFinishing() || isDestroyed()) return;
                    mergeMdnsPrinters(printers, onRouter);
                }

                @Override
                public void onFinished(List<PrinterInfo> printers) {
                    if (isFinishing() || isDestroyed()) return;
                    searching = false;
                    renderPrinterHeader();
                }
            });
        } else {
            mainHandler.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed() && searching) {
                    searching = false;
                    renderPrinterHeader();
                }
            }, 5000);
        }
    }

    private void mergeDirectSsids() {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
        boolean showAll = LocalPrefs.isShowAllNearbyPrinters(this);
        List<String> ssids = PrinterWifiHelper.getVisibleEpsonDirectSsids(this, false);
        boolean changed = false;

        for (String ssid : ssids) {
            String model = PrinterWifiHelper.extractModelFromDirectSsid(ssid);
            PrinterInfo meta = null;
            for (PrinterInfo s : saved) {
                if (s.wifiSsid != null && s.wifiSsid.equalsIgnoreCase(ssid)) {
                    meta = s;
                    break;
                }
            }
            if (!showAll && !PrinterPickerDialog.isMyPrinter(saved, "192.168.223.1", ssid, model)) {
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
            PrinterInfo dp = meta != null ? meta : new PrinterInfo(model, "192.168.223.1");
            if (meta == null) {
                dp.wifiSsid = ssid;
                dp.supportsPrint = true;
                dp.supportsScan = true;
            }
            livePrinters.add(dp);
            changed = true;
            probePrinterStatus(dp);
        }
        if (changed) {
            ensureActiveIsLive();
            renderPrinterHeader();
        }
    }

    private void mergeMdnsPrinters(List<PrinterInfo> found, boolean onRouter) {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
        boolean showAll = LocalPrefs.isShowAllNearbyPrinters(this);
        boolean changed = false;

        for (PrinterInfo np : found) {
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
            if (!showAll && !PrinterPickerDialog.isMyPrinter(saved, np.host, np.wifiSsid, np.getDisplayModel())) {
                continue;
            }
            boolean merged = false;
            for (int i = 0; i < livePrinters.size(); i++) {
                PrinterInfo ex = livePrinters.get(i);
                if (ex.getUniqueKey().equals(np.getUniqueKey())
                        || (!onRouter && "192.168.223.1".equals(np.host)
                        && ex.normalizedModelKey().equals(np.normalizedModelKey()))) {
                    merged = true;
                    break;
                }
            }
            if (!merged) {
                livePrinters.add(np);
                changed = true;
                probePrinterStatus(np);
            }
        }
        if (changed) {
            ensureActiveIsLive();
            renderPrinterHeader();
        }
    }

    private void ensureActiveIsLive() {
        if (livePrinters.isEmpty()) return;
        if (currentPrinter != null) {
            for (PrinterInfo p : livePrinters) {
                if (p.getUniqueKey().equals(currentPrinter.getUniqueKey())) return;
            }
            return; // Never overwrite an explicitly selected saved printer silently
        }
        if (LocalPrefs.loadAllPrinters(this).isEmpty() && livePrinters.size() == 1) {
            currentPrinter = livePrinters.get(0);
        }
    }

    private void probePrinterStatus(PrinterInfo target) {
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
                    liveStatusMap.put(key, st);
                    renderPrinterHeader();
                });
            });
        } catch (Exception ignored) {}
    }

    private void renderPrinterHeader() {
        updateWifiBadge();
        boolean wifiEnabled = PrinterWifiHelper.isWifiEnabled(this);
        boolean wifiConnected = PrinterWifiHelper.isWifiConnected(this);
        DynamicPrinterCardsHelper.render(
                this,
                layoutDynamicPrinterArea,
                livePrinters,
                currentPrinter,
                liveStatusMap,
                wifiEnabled,
                wifiConnected,
                searching,
                new DynamicPrinterCardsHelper.Callbacks() {
                    @Override
                    public void onSwitchPrinter(PrinterInfo printer) {
                        selectAndConnectPrinter(printer);
                    }

                    @Override
                    public void onOpenPicker() {
                        showDiscoveryDialog();
                    }

                    @Override
                    public void onTapActive(PrinterInfo printer) {
                        probePrinterStatus(printer);
                    }
                });
    }

    private void renderRecentPrintsCard() {
        if (cardRecentPrints == null || layoutRecentRows == null) return;
        List<LocalPrefs.PrintHistoryItem> history = LocalPrefs.loadPrintHistory(this);
        if (history.isEmpty()) {
            cardRecentPrints.setVisibility(View.GONE);
            return;
        }
        layoutRecentRows.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        int showCount = Math.min(3, history.size());
        for (int i = 0; i < showCount; i++) {
            final LocalPrefs.PrintHistoryItem h = history.get(i);
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(Color.parseColor("#E5E9F0"));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, (int) Math.max(1f, d));
                dlp.leftMargin = (int) (16 * d);
                dlp.rightMargin = (int) (16 * d);
                layoutRecentRows.addView(div, dlp);
            }

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding((int) (16 * d), (int) (11 * d), (int) (16 * d), (int) (11 * d));

            ImageView docIcon = new ImageView(this);
            docIcon.setImageResource(R.drawable.ic_outline_doc);
            docIcon.setColorFilter(Color.parseColor("#6B7280"));
            row.addView(docIcon, new LinearLayout.LayoutParams((int) (18 * d), (int) (18 * d)));

            TextView label = new TextView(this);
            String shortModel = (h.printerName == null || h.printerName.trim().isEmpty())
                    ? ""
                    : (" · " + h.printerName.replace("EPSON ", "").replace("Epson ", "").replace(" Series", "").trim());
            label.setText(h.title + shortModel);
            label.setTextColor(Color.parseColor("#111827"));
            label.setTextSize(13.5f);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            llp.leftMargin = (int) (10 * d);
            llp.rightMargin = (int) (10 * d);
            row.addView(label, llp);

            TextView reprintBtn = new TextView(this);
            reprintBtn.setText("Reprint ›");
            reprintBtn.setTextColor(Color.parseColor("#002B80"));
            reprintBtn.setTextSize(13f);
            reprintBtn.setTypeface(null, Typeface.BOLD);
            reprintBtn.setClickable(true);
            reprintBtn.setFocusable(true);
            reprintBtn.setOnClickListener(v -> reopenHistoryItem(h));
            row.addView(reprintBtn);

            row.setOnClickListener(v -> reopenHistoryItem(h));
            layoutRecentRows.addView(row);
        }
        cardRecentPrints.setVisibility(View.VISIBLE);
    }

    private void reopenHistoryItem(LocalPrefs.PrintHistoryItem h) {
        if (h == null || h.uri == null || h.uri.isEmpty()) return;
        try {
            Uri uri = Uri.parse(h.uri);
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
            PrinterInfo target = currentPrinter;
            if (h.printerName != null && !h.printerName.trim().isEmpty()) {
                for (PrinterInfo s : LocalPrefs.loadAllPrinters(this)) {
                    if (h.printerName.equalsIgnoreCase(s.getDisplayModel())) {
                        target = s;
                        break;
                    }
                }
            }
            Intent i = new Intent(this, PrintActivity.class);
            i.setData(uri);
            i.putExtra("isPdf", h.isPdf);
            i.putExtra("copies", Math.max(1, h.copies));
            if (target != null) i.putExtra("printer", target);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Could not reopen file", Toast.LENGTH_SHORT).show();
        }
    }

    private void showRecentPrintsDialog() {
        List<LocalPrefs.PrintHistoryItem> history = LocalPrefs.loadPrintHistory(this);
        if (history.isEmpty()) return;
        String[] labels = new String[history.size()];
        for (int i = 0; i < history.size(); i++) {
            LocalPrefs.PrintHistoryItem h = history.get(i);
            String kind = h.isPdf ? "PDF" : "Photo";
            labels[i] = h.title + " (" + kind + (h.copies > 1 ? (", " + h.copies + "x") : "") + ")";
        }
        me.print.ui.BoxPickerDialog.show(this, "Recent Prints", labels, -1, idx -> {
            reopenHistoryItem(history.get(idx));
        });
    }

    private boolean ensurePrinterSelected() {
        if (currentPrinter == null) {
            Toast.makeText(this, "Please select a printer first", Toast.LENGTH_SHORT).show();
            showDiscoveryDialog();
            return false;
        }
        return true;
    }

    private void openPrintScreen(Uri uri, boolean isPdf) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {}
        Intent i = new Intent(this, PrintActivity.class);
        i.setData(uri);
        i.putExtra("isPdf", isPdf);
        if (currentPrinter != null) i.putExtra("printer", currentPrinter);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
    }

    private void selectAndConnectPrinter(PrinterInfo target) {
        currentPrinter = target;
        LocalPrefs.savePrinter(this, target);
        renderPrinterHeader();

        if (target.wifiSsid != null && !target.wifiSsid.trim().isEmpty()) {
            PrinterWifiHelper.connect(this, target.wifiSsid, target.wifiPassword, new PrinterWifiHelper.Callback() {
                @Override
                public void onConnected() {
                    if (isFinishing()) return;
                    probePrinterStatus(target);
                    Toast.makeText(MainActivity.this,
                            "Connected to " + target.getDisplayModel(), Toast.LENGTH_SHORT).show();
                }

                @Override
                public void onUnavailable(String reason) {
                    if (isFinishing()) return;
                    Toast.makeText(MainActivity.this, reason, Toast.LENGTH_LONG).show();
                    probePrinterStatus(target);
                }
            });
        } else {
            PrinterWifiHelper.releaseIfNotSameNetwork(this, target);
            probePrinterStatus(target);
            Toast.makeText(this, "Switched to " + target.getDisplayModel(), Toast.LENGTH_SHORT).show();
        }
    }

    private void showDiscoveryDialog() {
        PrinterPickerDialog.show(this, currentPrinter, "Printers", true,
                new PrinterPickerDialog.Callbacks() {
                    @Override
                    public void onPick(PrinterInfo picked) {
                        if (!picked.isSaved && picked.wifiSsid != null && !picked.wifiSsid.isEmpty()
                                && (picked.wifiPassword == null || picked.wifiPassword.isEmpty())) {
                            showManualIpDialog(picked);
                        } else {
                            boolean exists = false;
                            for (PrinterInfo ex : livePrinters) {
                                if (ex.getUniqueKey().equals(picked.getUniqueKey())) {
                                    exists = true;
                                    break;
                                }
                            }
                            if (!exists) livePrinters.add(picked);
                            selectAndConnectPrinter(picked);
                        }
                    }

                    @Override
                    public void onEnterIp() {
                        showManualIpDialog(null);
                    }

                    @Override
                    public void onManageSaved() {
                        showManageSavedDialog();
                    }
                });
    }

    private void showManageSavedDialog() {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
        boolean showingAll = LocalPrefs.isShowAllNearbyPrinters(this);
        String toggleLabel = showingAll ? "My Printers Only" : "Show All Nearby";
        String[] items = new String[saved.size()];
        for (int i = 0; i < saved.size(); i++) {
            PrinterInfo p = saved.get(i);
            String wifi = (p.wifiSsid != null && !p.wifiSsid.isEmpty()) ? (" · " + p.wifiSsid) : "";
            items[i] = p.getDisplayModel() + " (" + p.host + wifi + ")";
        }
        List<String> manageOpts = new ArrayList<>();
        manageOpts.add(toggleLabel);
        for (int i = 0; i < items.length; i++) manageOpts.add(items[i]);
        me.print.ui.BoxPickerDialog.show(this, "Manage Saved Printers",
                manageOpts.toArray(new String[0]), -1, idx -> {
                    if (idx == 0) {
                        boolean next = !showingAll;
                        LocalPrefs.setShowAllNearbyPrinters(this, next);
                        Toast.makeText(this, next
                                ? "Showing all nearby printers"
                                : "Showing My Printers only", Toast.LENGTH_SHORT).show();
                        refreshLiveDiscovery(true);
                        return;
                    }
                    PrinterInfo p = saved.get(idx - 1);
                    String[] actions = new String[]{"Edit IP / Wi-Fi Direct", "Reset TLS Certificate Pin", "Delete Printer"};
                    me.print.ui.BoxPickerDialog.show(this, p.getDisplayModel(), actions, -1, action -> {
                        if (action == 0) {
                            showManualIpDialog(p);
                        } else if (action == 1) {
                            me.print.net.LanHttp.clearPin(this, p.getUniqueKey());
                            Toast.makeText(this, "Cleared pinned cert for " + p.getDisplayModel(), Toast.LENGTH_SHORT).show();
                        } else {
                            LocalPrefs.deletePrinter(this, p.getUniqueKey());
                            currentPrinter = LocalPrefs.loadPrinter(this);
                            refreshLiveDiscovery(true);
                            Toast.makeText(this, "Removed " + p.getDisplayModel(), Toast.LENGTH_SHORT).show();
                        }
                    });
                });
    }

    private void showManualIpDialog(PrinterInfo editing) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        EditText edtIp = new EditText(this);
        edtIp.setHint("Printer IP (e.g. 192.168.1.50 or 192.168.223.1)");
        if (editing != null) edtIp.setText(editing.host);
        box.addView(edtIp);

        EditText edtName = new EditText(this);
        edtName.setHint("Model Name");
        if (editing != null) edtName.setText(editing.name);
        box.addView(edtName);

        EditText edtSsid = new EditText(this);
        edtSsid.setHint("Wi-Fi Direct SSID (optional)");
        if (editing != null && editing.wifiSsid != null) edtSsid.setText(editing.wifiSsid);
        box.addView(edtSsid);

        EditText edtPass = new EditText(this);
        edtPass.setHint("Wi-Fi Direct Password (optional)");
        if (editing != null && editing.wifiPassword != null) edtPass.setText(editing.wifiPassword);
        box.addView(edtPass);

        AppDialog.customView(
                this,
                editing == null ? "Add Printer by IP" : "Edit Printer",
                "Add a Wi-Fi Direct SSID to auto-switch Wi-Fi when you tap this printer.",
                box,
                true,
                "Cancel",
                null,
                "Save & Connect",
                () -> {
                    String ip = edtIp.getText().toString().trim();
                    String name = edtName.getText().toString().trim();
                    String ssid = edtSsid.getText().toString().trim();
                    String pass = edtPass.getText().toString().trim();
                    if (ip.isEmpty()) {
                        Toast.makeText(this, "IP address is required", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (name.isEmpty()) name = "Printer (" + ip + ")";
                    PrinterInfo info = editing != null ? editing : new PrinterInfo(name, ip);
                    info.name = name;
                    info.host = ip;
                    info.wifiSsid = ssid;
                    info.wifiPassword = pass;
                    info.supportsScan = true;
                    info.supportsPrint = true;
                    boolean exists = false;
                    for (PrinterInfo ex : livePrinters) {
                        if (ex.getUniqueKey().equals(info.getUniqueKey())) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) livePrinters.add(info);
                    selectAndConnectPrinter(info);
                    if (!pass.isEmpty() && me.print.net.KeystoreCrypto.didLastEncryptFail()) {
                        Toast.makeText(this, "Warning: Android Keystore failed — Wi-Fi password was not saved.", Toast.LENGTH_LONG).show();
                    }
                    if (!ssid.isEmpty()) {
                        requestLocationIfNeededForWifiDirect();
                    }
                });
    }
}
