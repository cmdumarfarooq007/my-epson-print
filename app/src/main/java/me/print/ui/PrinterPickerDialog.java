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
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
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
 * Shows ONLY live discovered printers (live mDNS + live DIRECT-*-EPSON* Wi-Fi Direct SSIDs),
 * keeps saved printers strictly as metadata (password, TLS pin key, custom name),
 * highlights the selected/active printer, and provides the horizontal
 * ENTER IP | MANAGE SAVED | CLOSE bar.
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

        float d = activity.getResources().getDisplayMetrics().density;
        Handler mainHandler = new Handler(Looper.getMainLooper());
        PrinterDiscovery discovery = new PrinterDiscovery(activity);
        ExecutorService probePool = Executors.newFixedThreadPool(4);

        // Saved printers kept strictly as metadata (password, TLS pin key, custom name)
        List<PrinterInfo> savedPrinters = LocalPrefs.loadAllPrinters(activity);
        List<PrinterInfo> liveList = new ArrayList<>();
        Map<String, String> liveStatusMap = new HashMap<>();
        final String[] selectedKey = new String[]{
                activePrinter != null ? activePrinter.getUniqueKey() : ""
        };

        boolean hasLocPerm = PrinterWifiHelper.hasLocationPermission(activity);
        boolean locEnabled = PrinterWifiHelper.isLocationEnabled(activity);

        View dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_printers, null);
        TextView titleView = dialogView.findViewById(R.id.txtDlgPrintersTitle);
        if (titleView != null && title != null && !title.isEmpty()) {
            titleView.setText(title);
        }

        // Optional inline Location hint right above the list if permission/GPS is off
        if (!hasLocPerm || !locEnabled) {
            TextView locHint = new TextView(activity);
            String msg = !hasLocPerm
                    ? "Enable Location permission to scan nearby Wi-Fi Direct printers."
                    : "Turn on Location to scan nearby Wi-Fi Direct printers.";
            locHint.setText(msg);
            locHint.setTextColor(Color.parseColor("#9A3412"));
            locHint.setBackgroundColor(Color.parseColor("#FFF7ED"));
            locHint.setTextSize(12f);
            locHint.setPadding((int) (18 * d), (int) (8 * d), (int) (18 * d), (int) (8 * d));
            if (dialogView instanceof LinearLayout) {
                LinearLayout root = (LinearLayout) dialogView;
                int listIdx = root.indexOfChild(dialogView.findViewById(R.id.listPrinters));
                if (listIdx >= 0) {
                    root.addView(locHint, listIdx, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
        }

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
                    // Empty / scanning placeholder row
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
                rows.add("Scanning Wi-Fi for nearby Epson printers...");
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
            List<String> directSsids = PrinterWifiHelper.getVisibleEpsonDirectSsids(activity, false);
            for (String ssid : directSsids) {
                boolean exists = false;
                for (PrinterInfo existing : liveList) {
                    if (existing.wifiSsid != null && existing.wifiSsid.equalsIgnoreCase(ssid)) {
                        exists = true;
                        break;
                    }
                }
                if (exists) continue;

                // Match saved metadata (password, TLS flags, custom name) if present
                PrinterInfo meta = findSavedBySsid(savedPrinters, ssid);
                PrinterInfo dp;
                if (meta != null) {
                    dp = copyPrinter(meta);
                } else {
                    dp = new PrinterInfo(
                            PrinterWifiHelper.extractModelFromDirectSsid(ssid), "192.168.223.1");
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

        final Runnable cleanup = () -> {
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

        listView.setOnItemClickListener((parent, view, which, id) -> {
            if (which >= 0 && which < liveList.size()) {
                PrinterInfo picked = liveList.get(which);
                // Highlight selected printer immediately
                selectedKey[0] = picked.getUniqueKey();
                adapter.notifyDataSetChanged();
                mainHandler.postDelayed(() -> {
                    if (dialog.isShowing()) dialog.dismiss();
                    if (callbacks != null) callbacks.onPick(picked);
                }, 120);
            }
        });

        dialogView.findViewById(R.id.btnDlgEnterIp).setOnClickListener(v -> {
            dialog.dismiss();
            if (useCustomActions && callbacks != null) {
                callbacks.onEnterIp();
            } else {
                showQuickEnterIpDialog(activity, callbacks);
            }
        });

        dialogView.findViewById(R.id.btnDlgManage).setOnClickListener(v -> {
            dialog.dismiss();
            if (useCustomActions && callbacks != null) {
                callbacks.onManageSaved();
            } else {
                showQuickManageSavedDialog(activity);
            }
        });

        dialogView.findViewById(R.id.btnDlgClose).setOnClickListener(v -> dialog.dismiss());

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            int width = Math.min((int) (dm.widthPixels * 0.92f), (int) (420 * d));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setElevation(10f * d);
        }

        // Register BroadcastReceiver for live Wi-Fi Direct scan results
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
            activity.registerReceiver(receiver, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
        } catch (Exception ignored) {}

        dialog.show();

        // Show cached scan results immediately, then trigger a fresh Wi-Fi scan
        mergeDirectSsids.run();
        PrinterWifiHelper.startWifiScan(activity);

        // Live mDNS discovery
        discovery.start(6000, new PrinterDiscovery.Callback() {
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
                    }
                    boolean merged = false;
                    for (int i = 0; i < liveList.size(); i++) {
                        PrinterInfo existing = liveList.get(i);
                        if (existing.host.equalsIgnoreCase(np.host)
                                && (existing.wifiSsid == null || existing.wifiSsid.isEmpty())) {
                            liveList.set(i, np);
                            merged = true;
                            break;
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
                    rows.add("No nearby printers found — tap ENTER IP");
                    adapter.notifyDataSetChanged();
                }
            }
        });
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
        for (PrinterInfo s : saved) {
            if (s.host != null && s.host.equalsIgnoreCase(host)
                    && (s.wifiSsid == null || s.wifiSsid.isEmpty())) {
                return s;
            }
        }
        return null;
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

        new MaterialAlertDialogBuilder(activity)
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
                    LocalPrefs.savePrinter(activity, p);
                    if (callbacks != null) callbacks.onPick(p);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void showQuickManageSavedDialog(Activity activity) {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(activity);
        if (saved.isEmpty()) {
            Toast.makeText(activity, "No saved printers yet", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = new String[saved.size()];
        for (int i = 0; i < saved.size(); i++) {
            PrinterInfo p = saved.get(i);
            names[i] = p.getDisplayModel() + " (" + p.host + ")";
        }
        BoxPickerDialog.show(activity, "Manage Saved Printers", names, -1, idx -> {
            PrinterInfo target = saved.get(idx);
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
