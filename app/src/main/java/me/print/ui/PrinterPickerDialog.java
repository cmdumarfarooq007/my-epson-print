package me.print.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * MainActivity, PrintSettingsActivity, ScanSettingsActivity, and StatusActivity.
 *
 * Combines saved printers, live DIRECT-*-EPSON* Wi-Fi Direct SSIDs, mDNS discovery,
 * live Free/Busy IPP status checks, and the horizontal ENTER IP | MANAGE SAVED | CLOSE bar.
 */
public final class PrinterPickerDialog {

    public interface Callbacks {
        void onPick(PrinterInfo printer);
        default void onEnterIp() {}
        default void onManageSaved() {}
    }

    private static final int COLOR_BORDER = Color.parseColor("#CBD5E1");

    private PrinterPickerDialog() {}

    public static void show(Activity activity, PrinterInfo activePrinter, String title,
                            boolean useCustomActions, Callbacks callbacks) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        float d = activity.getResources().getDisplayMetrics().density;
        Handler mainHandler = new Handler(Looper.getMainLooper());
        PrinterDiscovery discovery = new PrinterDiscovery(activity);
        ExecutorService probePool = Executors.newFixedThreadPool(4);

        List<PrinterInfo> combined = new ArrayList<>(LocalPrefs.loadAllPrinters(activity));
        List<String> nearbyDirect = PrinterWifiHelper.getVisibleEpsonDirectSsids(activity);
        Set<String> visibleLower = PrinterWifiHelper.getVisibleSsids(activity);
        Map<String, String> liveStatusMap = new HashMap<>();

        for (String ssid : nearbyDirect) {
            boolean exists = false;
            for (PrinterInfo existing : combined) {
                if (existing.wifiSsid != null && existing.wifiSsid.equalsIgnoreCase(ssid)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                PrinterInfo dp = new PrinterInfo(
                        PrinterWifiHelper.extractModelFromDirectSsid(ssid), "192.168.223.1");
                dp.wifiSsid = ssid;
                dp.supportsPrint = true;
                dp.supportsScan = true;
                dp.isSaved = false;
                combined.add(dp);
            }
        }

        List<String> labels = new ArrayList<>();
        Runnable rebuildLabels = () -> {
            labels.clear();
            for (PrinterInfo p : combined) {
                String activeTag = (activePrinter != null
                        && p.getUniqueKey().equals(activePrinter.getUniqueKey()))
                        ? "  [Active]" : (p.isSaved ? "  [Saved]" : "  [Found]");
                String st = liveStatusMap.get(p.getUniqueKey());
                if (st == null) {
                    if (p.wifiSsid != null && !p.wifiSsid.isEmpty()
                            && visibleLower.contains(p.wifiSsid.trim().toLowerCase())) {
                        st = "● Nearby (Tap to switch)";
                    } else {
                        st = "● Checking...";
                    }
                }
                String wifiLine = (p.wifiSsid != null && !p.wifiSsid.isEmpty())
                        ? ("\nWi-Fi: " + p.wifiSsid) : "";
                labels.add(p.getDisplayModel() + activeTag + "\n" + p.host
                        + (p.supportsScan ? "  ·  Print + Scan" : "  ·  Print")
                        + "  ·  " + st
                        + wifiLine);
            }
            if (labels.isEmpty()) {
                labels.add("Scanning Wi-Fi for Epson printers...");
            }
        };
        rebuildLabels.run();

        View dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_printers, null);
        TextView titleView = dialogView.findViewById(R.id.txtDlgPrintersTitle);
        if (titleView != null && title != null && !title.isEmpty()) {
            titleView.setText(title);
        }

        // Boxy crisp white card with 4dp corners and subtle border
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(4f * d);
        cardBg.setStroke((int) Math.max(1f, d), COLOR_BORDER);
        dialogView.setBackground(cardBg);
        dialogView.setClipToOutline(true);

        ListView listView = dialogView.findViewById(R.id.listPrinters);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                activity, android.R.layout.simple_list_item_1, labels);
        listView.setAdapter(adapter);

        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(dialogView);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        final Runnable cleanup = () -> {
            discovery.stop();
            probePool.shutdownNow();
        };
        dialog.setOnDismissListener(dlg -> cleanup.run());

        listView.setOnItemClickListener((parent, view, which, id) -> {
            if (which >= 0 && which < combined.size()) {
                PrinterInfo picked = combined.get(which);
                dialog.dismiss();
                if (callbacks != null) callbacks.onPick(picked);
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

        dialog.show();

        // Live Free/Busy status probes for initial entries (never changes active printer)
        for (PrinterInfo p : new ArrayList<>(combined)) {
            probeStatus(activity, p, visibleLower, liveStatusMap, rebuildLabels, adapter, dialog, mainHandler, probePool);
        }

        // Live mDNS discovery
        discovery.start(6000, new PrinterDiscovery.Callback() {
            @Override
            public void onUpdate(List<PrinterInfo> printers) {
                if (activity.isFinishing() || !dialog.isShowing()) return;
                for (PrinterInfo np : printers) {
                    boolean merged = false;
                    for (int i = 0; i < combined.size(); i++) {
                        PrinterInfo existing = combined.get(i);
                        if (existing.host.equalsIgnoreCase(np.host)
                                && (existing.wifiSsid == null || existing.wifiSsid.isEmpty())) {
                            np.isSaved = existing.isSaved;
                            np.wifiSsid = existing.wifiSsid;
                            np.wifiPassword = existing.wifiPassword;
                            combined.set(i, np);
                            merged = true;
                            break;
                        }
                    }
                    if (!merged) {
                        combined.add(np);
                        liveStatusMap.put(np.getUniqueKey(), "● Online (mDNS)");
                    }
                }
                rebuildLabels.run();
                adapter.notifyDataSetChanged();
            }

            @Override
            public void onFinished(List<PrinterInfo> printers) {
                if (activity.isFinishing() || !dialog.isShowing()) return;
                if (combined.isEmpty()) {
                    labels.clear();
                    labels.add("No printers found — tap ENTER IP");
                    adapter.notifyDataSetChanged();
                }
            }
        });
    }

    private static void probeStatus(Activity activity, PrinterInfo p, Set<String> visibleLower,
                                    Map<String, String> statusMap, Runnable rebuildLabels,
                                    ArrayAdapter<String> adapter, Dialog dialog,
                                    Handler mainHandler, ExecutorService pool) {
        if (pool.isShutdown()) return;
        try {
            pool.execute(() -> {
                PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(p);
                if (st.ok) {
                    LocalPrefs.updatePrinterMetadata(activity, p);
                }
                String label;
                if (st.ok) {
                    if (st.stateCode == 3) label = "● Free (Ready)";
                    else if (st.stateCode == 4) label = "● Busy (Printing)";
                    else if (st.stateCode == 5) label = "● Check Printer";
                    else label = "● Online";
                } else if (p.wifiSsid != null && !p.wifiSsid.isEmpty()
                        && visibleLower.contains(p.wifiSsid.trim().toLowerCase())) {
                    label = "● Nearby (Tap to switch)";
                } else {
                    label = "● Offline";
                }
                mainHandler.post(() -> {
                    if (activity.isFinishing() || !dialog.isShowing()) return;
                    statusMap.put(p.getUniqueKey(), label);
                    rebuildLabels.run();
                    adapter.notifyDataSetChanged();
                });
            });
        } catch (Exception ignored) {}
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
