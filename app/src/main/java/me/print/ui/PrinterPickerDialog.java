package me.print.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.R;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LanHttp;
import me.print.net.LocalPrefs;
import me.print.net.PrinterDiscovery;
import me.print.net.PrinterWifiHelper;

/**
 * Single shared boxy white/navy-rule printer picker dialog used across:
 * MainActivity, PrintSettingsActivity, ScanSettingsActivity, ScanActivity, and StatusActivity.
 *
 * - Strictly separates Router Wi-Fi (LAN/mDNS only) vs Wi-Fi Direct (DIRECT-*-EPSON* + active mDNS).
 * - Filters to "My Printers only" by default (saved SSID/host, or L6460/L6390 fallback if none saved);
 *   toggleable via "Show All Nearby Printers" inside MANAGE SAVED.
 * - Includes a crisp spinning Refresh button in the header.
 */
public final class PrinterPickerDialog {

    public interface Callbacks {
        void onPick(PrinterInfo printer);
        default void onEnterIp() {}
        default void onManageSaved() {}
    }

    private static final int COLOR_BORDER = Color.parseColor("#CBD5E1");
    private static final int COLOR_NAVY = Color.parseColor("#002B80");
    private static final int COLOR_SELECTED_BG = Color.parseColor("#E8F0FE");
    private static final int COLOR_TEXT = Color.parseColor("#111827");
    private static final int COLOR_MUTED = Color.parseColor("#5F6B7A");

    private PrinterPickerDialog() {}

    public static void show(Activity activity, PrinterInfo activePrinter, String title,
                            boolean useCustomActions, Callbacks callbacks) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (!PrinterWifiHelper.isWifiEnabled(activity)) {
            PrinterWifiHelper.showWifiDisabledDialog(activity);
            return;
        }

        float d = activity.getResources().getDisplayMetrics().density;
        Handler mainHandler = new Handler(Looper.getMainLooper());
        PrinterDiscovery discovery = new PrinterDiscovery(activity);
        ExecutorService probePool = Executors.newFixedThreadPool(4);

        List<PrinterInfo> savedPrinters = LocalPrefs.loadAllPrinters(activity);
        boolean showAllNearby = LocalPrefs.isShowAllNearbyPrinters(activity);
        List<PrinterInfo> liveList = new ArrayList<>();
        Map<String, String> liveStatusMap = new HashMap<>();
        final String[] selectedKey = new String[]{
                activePrinter != null ? activePrinter.getUniqueKey() : ""
        };
        final boolean[] onRouterWifi = new boolean[]{PrinterWifiHelper.isOnRouterWifi(activity)};

        boolean hasLocPerm = PrinterWifiHelper.hasLocationPermission(activity);
        boolean locEnabled = PrinterWifiHelper.isLocationEnabled(activity);

        View dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_printers, null);
        TextView titleView = dialogView.findViewById(R.id.txtDlgPrintersTitle);
        TextView subtitleView = dialogView.findViewById(R.id.txtDlgPrintersSubtitle);
        ImageButton btnRefresh = dialogView.findViewById(R.id.btnDlgRefresh);
        if (titleView != null && title != null && !title.isEmpty()) {
            titleView.setText(title);
        }

        Runnable updateSubtitle = () -> {
            if (subtitleView == null) return;
            String mode = onRouterWifi[0] ? "Router Wi-Fi" : "Wi-Fi Direct";
            String scope = showAllNearby ? " · Showing all nearby" : "";
            subtitleView.setText(mode + scope + " · Tap a printer to select");
        };
        updateSubtitle.run();

        // Inline Location banner only when in Wi-Fi Direct mode and Location is unavailable
        TextView locHint = null;
        if (!hasLocPerm || !locEnabled) {
            locHint = new TextView(activity);
            String msg = !hasLocPerm
                    ? "Enable Location permission to scan nearby Wi-Fi Direct printers."
                    : "Turn on Location to scan nearby Wi-Fi Direct printers.";
            locHint.setText(msg);
            locHint.setTextColor(Color.parseColor("#9A3412"));
            locHint.setBackgroundColor(Color.parseColor("#FFF7ED"));
            locHint.setTextSize(12f);
            locHint.setPadding((int) (18 * d), (int) (8 * d), (int) (18 * d), (int) (8 * d));
            locHint.setVisibility(onRouterWifi[0] ? View.GONE : View.VISIBLE);
            if (dialogView instanceof LinearLayout) {
                LinearLayout root = (LinearLayout) dialogView;
                int listIdx = root.indexOfChild(dialogView.findViewById(R.id.listPrinters));
                if (listIdx >= 0) {
                    root.addView(locHint, listIdx, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
        }
        final TextView finalLocHint = locHint;

        // Boxy crisp white card with 4dp corners and subtle border
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(4f * d);
        cardBg.setStroke((int) Math.max(1f, d), COLOR_BORDER);
        dialogView.setBackground(cardBg);
        dialogView.setClipToOutline(true);

        List<String> rows = new ArrayList<>();
        ListView listView = dialogView.findViewById(R.id.listPrinters);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                activity, android.R.layout.simple_list_item_2, android.R.id.text1, rows) {
            @NonNull
            @Override
            public View getView(int position, View convertView, @NonNull ViewGroup parent) {
                View v = convertView;
                if (v == null) {
                    v = LayoutInflater.from(activity).inflate(
                            android.R.layout.simple_list_item_2, parent, false);
                }
                TextView t1 = v.findViewById(android.R.id.text1);
                TextView t2 = v.findViewById(android.R.id.text2);
                int padH = (int) (18 * d);
                int padV = (int) (11 * d);
                v.setPadding(padH, padV, padH, padV);

                if (position >= liveList.size()) {
                    v.setBackgroundColor(Color.WHITE);
                    t1.setText(rows.get(position));
                    t1.setTextColor(COLOR_MUTED);
                    t1.setTextSize(14f);
                    t1.setTypeface(null, Typeface.NORMAL);
                    t2.setVisibility(View.GONE);
                    return v;
                }

                PrinterInfo p = liveList.get(position);
                boolean isActive = selectedKey[0] != null
                        && !selectedKey[0].isEmpty()
                        && p.getUniqueKey().equals(selectedKey[0]);

                v.setBackgroundColor(isActive ? COLOR_SELECTED_BG : Color.WHITE);
                String nameLine = p.getDisplayModel() + (isActive ? "  [Active]" : "");
                t1.setText(nameLine);
                t1.setTextColor(isActive ? COLOR_NAVY : COLOR_TEXT);
                t1.setTextSize(15.5f);
                t1.setTypeface(null, Typeface.BOLD);

                String status = liveStatusMap.get(p.getUniqueKey());
                if (status == null) {
                    status = (p.wifiSsid != null && !p.wifiSsid.isEmpty()) ? "● Nearby" : "● Online";
                }
                t2.setVisibility(View.VISIBLE);
                t2.setText(p.host + "  ·  " + status);
                t2.setTextColor(isActive ? COLOR_NAVY : COLOR_MUTED);
                t2.setTextSize(13f);
                return v;
            }
        };
        listView.setAdapter(adapter);

        Runnable rebuildRows = () -> {
            rows.clear();
            if (liveList.isEmpty()) {
                rows.add(onRouterWifi[0]
                        ? "Scanning router Wi-Fi for printers..."
                        : "Scanning for nearby Wi-Fi Direct printers...");
            } else {
                for (PrinterInfo p : liveList) {
                    rows.add(p.getDisplayModel());
                }
            }
            adapter.notifyDataSetChanged();
        };

        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(dialogView);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        final BroadcastReceiver[] scanReceiverRef = new BroadcastReceiver[1];

        Runnable mergeDirectSsids = () -> {
            // Strictly skip Wi-Fi Direct beacon scanning while on a normal router Wi-Fi
            if (onRouterWifi[0]) return;
            List<String> directSsids = PrinterWifiHelper.getVisibleEpsonDirectSsids(activity, false);
            for (String ssid : directSsids) {
                PrinterInfo meta = findSavedBySsid(savedPrinters, ssid);
                String candidateModel = meta != null
                        ? meta.getDisplayModel()
                        : PrinterWifiHelper.extractModelFromDirectSsid(ssid);
                if (!showAllNearby && !isMyPrinter(savedPrinters, meta != null ? meta.host : "192.168.223.1", ssid, candidateModel)) {
                    continue;
                }
                boolean exists = false;
                for (PrinterInfo existing : liveList) {
                    if (existing.wifiSsid != null && existing.wifiSsid.equalsIgnoreCase(ssid)) {
                        exists = true;
                        break;
                    }
                }
                if (exists) continue;

                PrinterInfo dp;
                if (meta != null) {
                    dp = copyPrinter(meta);
                } else {
                    dp = new PrinterInfo(candidateModel, "192.168.223.1");
                    dp.wifiSsid = ssid;
                    dp.supportsPrint = true;
                    dp.supportsScan = true;
                    dp.isSaved = false;
                }
                liveList.add(dp);
                liveStatusMap.put(dp.getUniqueKey(), "● Nearby");
                probeStatus(activity, dp, true, liveStatusMap, rebuildRows, dialog, mainHandler, probePool);
            }
            rebuildRows.run();
        };

        Runnable startMdnsScan = () -> discovery.start(6000, new PrinterDiscovery.Callback() {
            @Override
            public void onUpdate(List<PrinterInfo> printers) {
                if (activity.isFinishing() || !dialog.isShowing()) return;
                for (PrinterInfo np : printers) {
                    PrinterInfo meta = findSavedByHost(savedPrinters, np.host);
                    if (meta != null) {
                        np.isSaved = true;
                        if (meta.name != null && !meta.name.isEmpty()) np.name = meta.name;
                        np.wifiSsid = meta.wifiSsid;
                        np.wifiPassword = meta.wifiPassword;
                        if (meta.ippUseTls) np.ippUseTls = true;
                        if (meta.esclUseTls) np.esclUseTls = true;
                    }
                    if (!showAllNearby && !isMyPrinter(savedPrinters, np.host, np.wifiSsid, np.getDisplayModel())) {
                        continue;
                    }
                    boolean merged = false;
                    for (int i = 0; i < liveList.size(); i++) {
                        PrinterInfo existing = liveList.get(i);
                        if (existing.host.equalsIgnoreCase(np.host)
                                && (existing.wifiSsid == null || existing.wifiSsid.isEmpty())) {
                            if (existing.ippUseTls) np.ippUseTls = true;
                            if (existing.esclUseTls) np.esclUseTls = true;
                            liveList.set(i, np);
                            merged = true;
                            break;
                        }
                    }
                    // Deduplicate Wi-Fi Direct mDNS against matching DIRECT-* entry on 192.168.223.1
                    if (!merged && !onRouterWifi[0] && "192.168.223.1".equals(np.host)) {
                        String modelKey = np.normalizedModelKey();
                        for (int i = 0; i < liveList.size(); i++) {
                            PrinterInfo existing = liveList.get(i);
                            if (existing.normalizedModelKey().equals(modelKey)) {
                                merged = true;
                                break;
                            }
                        }
                    }
                    if (!merged) {
                        liveList.add(np);
                        liveStatusMap.put(np.getUniqueKey(), "● Online");
                        probeStatus(activity, np, false, liveStatusMap, rebuildRows, dialog, mainHandler, probePool);
                    }
                }
                rebuildRows.run();
            }

            @Override
            public void onFinished(List<PrinterInfo> printers) {
                if (activity.isFinishing() || !dialog.isShowing()) return;
                if (liveList.isEmpty()) {
                    rows.clear();
                    rows.add("No matching printers found — tap Refresh or ENTER IP");
                    adapter.notifyDataSetChanged();
                }
            }
        });

        final Runnable cleanup = () -> {
            mainHandler.removeCallbacksAndMessages(null);
            discovery.stop();
            probePool.shutdownNow();
            if (scanReceiverRef[0] != null) {
                try {
                    activity.unregisterReceiver(scanReceiverRef[0]);
                } catch (Exception ignored) {}
                scanReceiverRef[0] = null;
            }
        };
        dialog.setOnDismissListener(dlg -> cleanup.run());

        // Crisp 360° spinning Refresh button
        if (btnRefresh != null) {
            btnRefresh.setOnClickListener(v -> {
                v.animate().rotationBy(360f).setDuration(450).start();
                discovery.stop();
                liveList.clear();
                liveStatusMap.clear();
                onRouterWifi[0] = PrinterWifiHelper.isOnRouterWifi(activity);
                updateSubtitle.run();
                if (finalLocHint != null) {
                    finalLocHint.setVisibility(onRouterWifi[0] ? View.GONE : View.VISIBLE);
                }
                rebuildRows.run();
                if (!onRouterWifi[0]) {
                    mergeDirectSsids.run();
                    PrinterWifiHelper.startWifiScan(activity);
                }
                startMdnsScan.run();
            });
        }

        listView.setOnItemClickListener((parent, view, which, id) -> {
            if (which >= 0 && which < liveList.size()) {
                PrinterInfo picked = liveList.get(which);
                selectedKey[0] = picked.getUniqueKey();
                adapter.notifyDataSetChanged();
                mainHandler.postDelayed(() -> {
                    if (dialog.isShowing()) dialog.dismiss();
                    if (callbacks != null) callbacks.onPick(picked);
                }, 120);
            }
        });

        View btnEnterIp = dialogView.findViewById(R.id.btnDlgEnterIp);
        View btnManage = dialogView.findViewById(R.id.btnDlgManage);
        View btnClose = dialogView.findViewById(R.id.btnDlgClose);
        UiTooltips.set(btnRefresh, "Refresh printer search");
        UiTooltips.set(btnEnterIp, "Add printer manually by IP");
        UiTooltips.set(btnManage, "Manage saved printers & filter");
        UiTooltips.set(btnClose, "Close");

        btnEnterIp.setOnClickListener(v -> {
            dialog.dismiss();
            if (useCustomActions && callbacks != null) {
                callbacks.onEnterIp();
            } else {
                showQuickEnterIpDialog(activity, callbacks);
            }
        });

        btnManage.setOnClickListener(v -> {
            dialog.dismiss();
            if (useCustomActions && callbacks != null) {
                callbacks.onManageSaved();
            } else {
                showQuickManageSavedDialog(activity);
            }
        });

        btnClose.setOnClickListener(v -> dialog.dismiss());

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            int width = Math.min((int) (dm.widthPixels * 0.92f), (int) (500 * d));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setElevation(10f * d);
        }

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (activity.isFinishing() || !dialog.isShowing()) return;
                if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction())) {
                    mergeDirectSsids.run();
                }
            }
        };
        scanReceiverRef[0] = receiver;
        try {
            androidx.core.content.ContextCompat.registerReceiver(
                    activity,
                    receiver,
                    new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                    androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
        } catch (Exception ignored) {}

        dialog.show();

        // Initial scan strictly matching current mode (Router Wi-Fi vs Wi-Fi Direct)
        me.print.net.AppLog.log("DISCOVERY", "Opened picker mode=" + (onRouterWifi[0] ? "Router" : "Wi-Fi Direct")
                + " locPerm=" + hasLocPerm + " locOn=" + locEnabled);
        rebuildRows.run();
        if (!onRouterWifi[0]) {
            mergeDirectSsids.run();
            PrinterWifiHelper.startWifiScan(activity);
        }
        startMdnsScan.run();
    }

    /**
     * Filters out neighbor/unknown printers by default:
     * matches saved wifiSsid, saved host, or falls back to L6460/L6390 when none are saved yet.
     */
    public static boolean isMyPrinter(List<PrinterInfo> saved, String host, String ssid, String model) {
        if (saved == null || saved.isEmpty()) {
            String m = model == null ? "" : model.toLowerCase();
            return m.contains("l6460") || m.contains("l6390");
        }
        for (PrinterInfo s : saved) {
            if (ssid != null && !ssid.isEmpty()
                    && s.wifiSsid != null && s.wifiSsid.equalsIgnoreCase(ssid)) {
                return true;
            }
            if (host != null && !host.isEmpty()
                    && s.host != null && s.host.equalsIgnoreCase(host)) {
                return true;
            }
        }
        String m = model == null ? "" : model.toLowerCase();
        return m.contains("l6460") || m.contains("l6390");
    }

    private static void probeStatus(Activity activity, PrinterInfo p, boolean isNearbyDirect,
                                    Map<String, String> statusMap, Runnable rebuildRows,
                                    Dialog dialog, Handler mainHandler, ExecutorService pool) {
        if (pool.isShutdown()) return;
        try {
            pool.execute(() -> {
                PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(p);
                if (st.ok) {
                    LocalPrefs.updatePrinterMetadata(activity, p);
                }
                String label;
                if (st.ok) {
                    if (st.stateCode == 3) label = "● Ready";
                    else if (st.stateCode == 4) label = "● Busy";
                    else if (st.stateCode == 5) label = "● Check Printer";
                    else label = "● Online";
                } else if (isNearbyDirect) {
                    label = "● Nearby";
                } else {
                    label = "● Offline";
                }
                mainHandler.post(() -> {
                    if (activity.isFinishing() || !dialog.isShowing()) return;
                    statusMap.put(p.getUniqueKey(), label);
                    rebuildRows.run();
                });
            });
        } catch (Exception ignored) {}
    }

    private static PrinterInfo findSavedBySsid(List<PrinterInfo> saved, String ssid) {
        for (PrinterInfo s : saved) {
            if (s.wifiSsid != null && s.wifiSsid.equalsIgnoreCase(ssid)) return s;
        }
        return null;
    }

    private static PrinterInfo findSavedByHost(List<PrinterInfo> saved, String host) {
        PrinterInfo fallback = null;
        for (PrinterInfo s : saved) {
            if (s.host != null && s.host.equalsIgnoreCase(host)) {
                if (s.wifiSsid == null || s.wifiSsid.isEmpty()) return s;
                if (fallback == null) fallback = s;
            }
        }
        return fallback;
    }

    private static PrinterInfo copyPrinter(PrinterInfo src) {
        PrinterInfo c = new PrinterInfo(src.name, src.host);
        c.ippPort = src.ippPort;
        c.ippPath = src.ippPath;
        c.esclPort = src.esclPort;
        c.esclPath = src.esclPath;
        c.ippUseTls = src.ippUseTls;
        c.esclUseTls = src.esclUseTls;
        c.supportsScan = src.supportsScan;
        c.supportsPrint = src.supportsPrint;
        c.isSaved = src.isSaved;
        c.wifiSsid = src.wifiSsid;
        c.wifiPassword = src.wifiPassword;
        return c;
    }

    private static void showQuickEnterIpDialog(Activity activity, Callbacks callbacks) {
        int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        EditText edtIp = new EditText(activity);
        edtIp.setHint("Printer IP (e.g. 192.168.1.50 or 192.168.223.1)");
        edtIp.setSingleLine(true);
        edtIp.setInputType(InputType.TYPE_CLASS_TEXT);
        box.addView(edtIp);

        EditText edtName = new EditText(activity);
        edtName.setHint("Name (e.g. EPSON L6460 Series)");
        edtName.setSingleLine(true);
        box.addView(edtName);

        AppDialog.customView(
                activity,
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
                    LocalPrefs.savePrinter(activity, p);
                    if (callbacks != null) callbacks.onPick(p);
                });
    }

    private static void showQuickManageSavedDialog(Activity activity) {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(activity);
        boolean showingAll = LocalPrefs.isShowAllNearbyPrinters(activity);
        List<String> options = new ArrayList<>();
        options.add("Show All Nearby Printers: " + (showingAll ? "ON" : "OFF"));
        for (PrinterInfo p : saved) {
            options.add(p.getDisplayModel() + " (" + p.host + ")");
        }
        String[] names = options.toArray(new String[0]);
        BoxPickerDialog.show(activity, "Manage Saved Printers", names, -1, idx -> {
            if (idx == 0) {
                boolean next = !showingAll;
                LocalPrefs.setShowAllNearbyPrinters(activity, next);
                Toast.makeText(activity, next
                        ? "Showing all nearby printers"
                        : "Showing My Printers only", Toast.LENGTH_SHORT).show();
                return;
            }
            PrinterInfo target = saved.get(idx - 1);
            String[] actions = new String[]{"Reset TLS Certificate Pin", "Delete Printer"};
            BoxPickerDialog.show(activity, target.getDisplayModel(), actions, -1, act -> {
                if (act == 0) {
                    LanHttp.clearPin(activity, target.getUniqueKey());
                    Toast.makeText(activity, "TLS certificate pin reset", Toast.LENGTH_SHORT).show();
                } else if (act == 1) {
                    LocalPrefs.deletePrinter(activity, target.getUniqueKey());
                    Toast.makeText(activity, "Deleted " + target.getDisplayModel(), Toast.LENGTH_SHORT).show();
                }
            });
        });
    }
}
