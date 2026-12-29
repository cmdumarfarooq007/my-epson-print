package me.print;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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
import me.print.net.PrinterDiscovery;
import me.print.net.PrinterWifiHelper;

public class MainActivity extends AppCompatActivity {
    private TextView txtPrinterName, txtPrinterSub, txtPrinterBadge;
    private View cardInkSummary;
    private LinearLayout layoutInkMini;

    private PrinterInfo currentPrinter;
    private PrinterDiscovery discovery;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<String[]> photoPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) openPrintScreen(uri, false);
            });

    private final ActivityResultLauncher<String[]> pdfPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) openPrintScreen(uri, true);
            });

    private final ActivityResultLauncher<String> locationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (!granted) {
                    Toast.makeText(this, "Location permission helps detect which Wi-Fi Direct printer is powered on.", Toast.LENGTH_LONG).show();
                }
            });

    private void requestLocationIfNeededForWifiDirect() {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
        boolean hasWifiDirect = false;
        for (PrinterInfo p : saved) {
            if (p.wifiSsid != null && !p.wifiSsid.trim().isEmpty()) {
                hasWifiDirect = true;
                break;
            }
        }
        if (hasWifiDirect && androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            locationPermissionLauncher.launch(android.Manifest.permission.ACCESS_FINE_LOCATION);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_main);

        txtPrinterName = findViewById(R.id.txtPrinterName);
        txtPrinterSub = findViewById(R.id.txtPrinterSub);
        txtPrinterBadge = findViewById(R.id.txtPrinterBadge);
        cardInkSummary = findViewById(R.id.cardInkSummary);
        layoutInkMini = findViewById(R.id.layoutInkMini);

        discovery = new PrinterDiscovery(this);
        currentPrinter = LocalPrefs.loadPrinter(this);
        renderPrinterHeader();

        findViewById(R.id.cardPrinter).setOnClickListener(v -> showDiscoveryDialog());

        findViewById(R.id.cardPrintPhoto).setOnClickListener(v ->
                photoPicker.launch(new String[]{"image/*"}));
        findViewById(R.id.cardPrintPdf).setOnClickListener(v ->
                pdfPicker.launch(new String[]{"application/pdf"}));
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

        if (currentPrinter != null) {
            refreshMiniInkStatus();
        }
        requestLocationIfNeededForWifiDirect();
    }

    @Override
    protected void onResume() {
        super.onResume();
        currentPrinter = LocalPrefs.loadPrinter(this);
        renderPrinterHeader();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        discovery.stop();
        executor.shutdownNow();
    }

    private boolean ensurePrinterSelected() {
        if (currentPrinter == null) {
            Toast.makeText(this, "Please select or add a printer first", Toast.LENGTH_SHORT).show();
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

    private void renderPrinterHeader() {
        if (currentPrinter == null) {
            txtPrinterName.setText(R.string.no_printer);
            txtPrinterSub.setText(R.string.tap_to_select);
            txtPrinterBadge.setText("Select");
            cardInkSummary.setVisibility(View.GONE);
        } else {
            txtPrinterName.setText(currentPrinter.getDisplayModel());
            txtPrinterSub.setText(currentPrinter.host + " · IPP"
                    + (currentPrinter.supportsScan ? " + eSCL Scan" : ""));
            txtPrinterBadge.setText("Change");
        }
    }

    private void refreshMiniInkStatus() {
        final PrinterInfo p = currentPrinter;
        if (p == null) return;
        executor.execute(() -> {
            PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(p);
            if (st.ok) {
                // Persist IPPS/TLS metadata WITHOUT changing the active printer
                LocalPrefs.updatePrinterMetadata(this, p);
            }
            mainHandler.post(() -> {
                if (isFinishing() || !st.ok || st.inkLevels.isEmpty()) return;
                layoutInkMini.removeAllViews();
                for (PrinterInfo.InkLevel ink : st.inkLevels) {
                    LinearLayout col = new LinearLayout(this);
                    col.setOrientation(LinearLayout.VERTICAL);
                    col.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    col.setLayoutParams(lp);

                    View dot = new View(this);
                    int size = (int) (18 * getResources().getDisplayMetrics().density);
                    LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(size, size);
                    dot.setLayoutParams(dp);
                    GradientDrawable bg = new GradientDrawable();
                    bg.setShape(GradientDrawable.OVAL);
                    try {
                        bg.setColor(Color.parseColor(ink.colorHex));
                    } catch (Exception e) {
                        bg.setColor(Color.DKGRAY);
                    }
                    bg.setStroke(2, Color.parseColor("#D0D7DE"));
                    dot.setBackground(bg);
                    col.addView(dot);

                    TextView label = new TextView(this);
                    String shortName = shortenInkName(ink.name);
                    String pct = ink.level >= 0 ? (ink.level + "%") : "?";
                    label.setText(shortName + " " + pct);
                    label.setTextSize(11f);
                    label.setTextColor(Color.parseColor("#1A1F2B"));
                    label.setPadding(0, 6, 0, 0);
                    col.addView(label);

                    layoutInkMini.addView(col);
                }
                cardInkSummary.setVisibility(View.VISIBLE);
            });
        });
    }

    private String shortenInkName(String name) {
        if (name == null) return "Ink";
        String l = name.toLowerCase();
        if (l.contains("black")) return "BK";
        if (l.contains("cyan")) return "C";
        if (l.contains("magenta")) return "M";
        if (l.contains("yellow")) return "Y";
        return name.length() > 4 ? name.substring(0, 4) : name;
    }

    private void selectAndConnectPrinter(PrinterInfo target) {
        currentPrinter = target;
        LocalPrefs.savePrinter(this, target);
        renderPrinterHeader();

        if (target.wifiSsid != null && !target.wifiSsid.trim().isEmpty()) {
            txtPrinterSub.setText("Connecting to Wi-Fi " + target.wifiSsid + "...");
            PrinterWifiHelper.connect(this, target.wifiSsid, target.wifiPassword, new PrinterWifiHelper.Callback() {
                @Override
                public void onConnected() {
                    if (isFinishing()) return;
                    renderPrinterHeader();
                    refreshMiniInkStatus();
                    Toast.makeText(MainActivity.this,
                            "Connected to " + target.getDisplayModel(), Toast.LENGTH_SHORT).show();
                }

                @Override
                public void onUnavailable(String reason) {
                    if (isFinishing()) return;
                    renderPrinterHeader();
                    Toast.makeText(MainActivity.this,
                            reason + " (trying current Wi-Fi...)", Toast.LENGTH_LONG).show();
                    refreshMiniInkStatus();
                }
            });
        } else {
            PrinterWifiHelper.release(this);
            refreshMiniInkStatus();
            Toast.makeText(this, "Switched to " + target.getDisplayModel(), Toast.LENGTH_SHORT).show();
        }
    }

    private void showDiscoveryDialog() {
        List<PrinterInfo> combined = new ArrayList<>(LocalPrefs.loadAllPrinters(this));
        List<String> labels = new ArrayList<>();
        Runnable rebuildLabels = () -> {
            labels.clear();
            for (PrinterInfo p : combined) {
                String tag = (currentPrinter != null && p.getUniqueKey().equals(currentPrinter.getUniqueKey()))
                        ? "  [Active]" : (p.isSaved ? "  [Saved]" : "  [Found]");
                String wifiTag = (p.wifiSsid != null && !p.wifiSsid.isEmpty())
                        ? ("\nWi-Fi: " + p.wifiSsid) : "";
                labels.add(p.getDisplayModel() + tag + "\n" + p.host
                        + (p.supportsScan ? "  ·  Print + Scan" : "  ·  Print")
                        + (p.ippUseTls ? "  ·  IPPS" : "")
                        + wifiTag);
            }
            if (labels.isEmpty()) {
                labels.add("Scanning Wi-Fi for Epson printers...");
            }
        };
        rebuildLabels.run();

        // Merge any nearby DIRECT-*-EPSON* Wi-Fi Direct SSIDs right into the list alongside saved & mDNS printers
        List<String> nearbyDirect = PrinterWifiHelper.getVisibleEpsonDirectSsids(this);
        for (String ssid : nearbyDirect) {
            boolean exists = false;
            for (PrinterInfo existing : combined) {
                if (existing.wifiSsid != null && existing.wifiSsid.equalsIgnoreCase(ssid)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                PrinterInfo dp = new PrinterInfo(PrinterWifiHelper.extractModelFromDirectSsid(ssid), "192.168.223.1");
                dp.wifiSsid = ssid;
                dp.supportsPrint = true;
                dp.supportsScan = true;
                dp.isSaved = false;
                combined.add(dp);
            }
        }
        rebuildLabels.run();

        View dialogView = getLayoutInflater().inflate(R.layout.dialog_printers, null);
        android.widget.ListView listView = dialogView.findViewById(R.id.listPrinters);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_list_item_1, labels);
        listView.setAdapter(adapter);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setView(dialogView)
                .setOnCancelListener(d -> discovery.stop())
                .create();

        listView.setOnItemClickListener((parent, view, which, id) -> {
            if (which >= 0 && which < combined.size()) {
                discovery.stop();
                dialog.dismiss();
                PrinterInfo picked = combined.get(which);
                // If newly discovered DIRECT-*-EPSON* with no saved password, let user enter it once
                if (!picked.isSaved && picked.wifiSsid != null && !picked.wifiSsid.isEmpty()
                        && (picked.wifiPassword == null || picked.wifiPassword.isEmpty())) {
                    showManualIpDialog(picked);
                } else {
                    selectAndConnectPrinter(picked);
                }
            }
        });

        dialogView.findViewById(R.id.btnDlgEnterIp).setOnClickListener(v -> {
            discovery.stop();
            dialog.dismiss();
            showManualIpDialog(null);
        });
        dialogView.findViewById(R.id.btnDlgManage).setOnClickListener(v -> {
            discovery.stop();
            dialog.dismiss();
            showManageSavedDialog();
        });
        dialogView.findViewById(R.id.btnDlgClose).setOnClickListener(v -> {
            discovery.stop();
            dialog.dismiss();
        });

        dialog.show();

        discovery.start(7000, new PrinterDiscovery.Callback() {
            @Override
            public void onUpdate(List<PrinterInfo> printers) {
                for (PrinterInfo np : printers) {
                    boolean merged = false;
                    for (int i = 0; i < combined.size(); i++) {
                        PrinterInfo existing = combined.get(i);
                        if (existing.host.equalsIgnoreCase(np.host)) {
                            np.isSaved = existing.isSaved;
                            np.wifiSsid = existing.wifiSsid;
                            np.wifiPassword = existing.wifiPassword;
                            combined.set(i, np);
                            merged = true;
                            break;
                        }
                    }
                    if (!merged) combined.add(np);
                }
                rebuildLabels.run();
                adapter.notifyDataSetChanged();
            }

            @Override
            public void onFinished(List<PrinterInfo> printers) {
                if (combined.isEmpty() && !isFinishing() && dialog.isShowing()) {
                    labels.clear();
                    labels.add("No printers found via mDNS.\nTap 'ENTER IP' below.");
                    adapter.notifyDataSetChanged();
                }
            }
        });
    }

    private void showManageSavedDialog() {
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
        if (saved.isEmpty()) {
            Toast.makeText(this, "No saved printers yet", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[saved.size()];
        for (int i = 0; i < saved.size(); i++) {
            PrinterInfo p = saved.get(i);
            String wifi = (p.wifiSsid != null && !p.wifiSsid.isEmpty()) ? (" · " + p.wifiSsid) : "";
            items[i] = p.getDisplayModel() + " (" + p.host + wifi + ")";
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("Manage Saved Printers")
                .setItems(items, (d, which) -> {
                    PrinterInfo p = saved.get(which);
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(p.getDisplayModel())
                            .setItems(new String[]{"Edit IP / Wi-Fi Direct", "Reset TLS Certificate Pin", "Delete Printer"}, (d2, action) -> {
                                if (action == 0) {
                                    showManualIpDialog(p);
                                } else if (action == 1) {
                                    me.print.net.LanHttp.clearPin(this, p.getUniqueKey());
                                    Toast.makeText(this, "Cleared pinned cert for " + p.getDisplayModel(), Toast.LENGTH_SHORT).show();
                                } else {
                                    LocalPrefs.deletePrinter(this, p.getUniqueKey());
                                    currentPrinter = LocalPrefs.loadPrinter(this);
                                    renderPrinterHeader();
                                    refreshMiniInkStatus();
                                    Toast.makeText(this, "Removed " + p.getDisplayModel(), Toast.LENGTH_SHORT).show();
                                }
                            }).show();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void showManualIpDialog() {
        showManualIpDialog(null);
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
        edtName.setHint("Model Name (e.g. EPSON L6390 or L6460)");
        if (editing != null) edtName.setText(editing.name);
        box.addView(edtName);

        EditText edtSsid = new EditText(this);
        edtSsid.setHint("Wi-Fi Direct SSID (optional, for auto-connect)");
        if (editing != null && editing.wifiSsid != null) edtSsid.setText(editing.wifiSsid);
        box.addView(edtSsid);

        EditText edtPass = new EditText(this);
        edtPass.setHint("Wi-Fi Direct Password (optional)");
        if (editing != null && editing.wifiPassword != null) edtPass.setText(editing.wifiPassword);
        box.addView(edtPass);

        new MaterialAlertDialogBuilder(this)
                .setTitle(editing == null ? "Add Printer by IP" : "Edit Printer")
                .setMessage("Add a Wi-Fi Direct SSID to auto-switch Wi-Fi when you tap this printer.")
                .setView(box)
                .setPositiveButton("Save & Connect", (d, w) -> {
                    String ip = edtIp.getText().toString().trim();
                    String name = edtName.getText().toString().trim();
                    String ssid = edtSsid.getText().toString().trim();
                    String pass = edtPass.getText().toString().trim();
                    if (ip.isEmpty()) {
                        Toast.makeText(this, "IP address is required", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (name.isEmpty()) name = "Epson EcoTank (" + ip + ")";
                    PrinterInfo info = editing != null ? editing : new PrinterInfo(name, ip);
                    info.name = name;
                    info.host = ip;
                    info.wifiSsid = ssid;
                    info.wifiPassword = pass;
                    info.supportsScan = true;
                    info.supportsPrint = true;
                    selectAndConnectPrinter(info);
                    if (!pass.isEmpty() && me.print.net.KeystoreCrypto.didLastEncryptFail()) {
                        Toast.makeText(this, "Warning: Android Keystore failed — Wi-Fi password was not saved.", Toast.LENGTH_LONG).show();
                    }
                    if (!ssid.isEmpty()) {
                        requestLocationIfNeededForWifiDirect();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }
}
