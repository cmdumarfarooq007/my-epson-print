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
import com.google.android.material.card.MaterialCardView;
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
    private TextView txtWifiModeBadge;
    private MaterialCardView cardPrinterSlot1, cardPrinterSlot2;
    private View headerSlot1, headerSlot2;
    private TextView txtSlot1Name, txtSlot1Status, txtSlot1Footer;
    private TextView txtSlot2Name, txtSlot2Status, txtSlot2Footer;
    private LinearLayout layoutSlot1Ink, layoutSlot2Ink;
    private View cardRecentPrints;
    private LinearLayout layoutRecentRows;

    private PrinterInfo currentPrinter;
    private PrinterInfo slot1Printer, slot2Printer;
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
        if (!PrinterWifiHelper.hasLocationPermission(this)) {
            locationPermissionLauncher.launch(android.Manifest.permission.ACCESS_FINE_LOCATION);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_main);

        txtWifiModeBadge = findViewById(R.id.txtWifiModeBadge);
        cardPrinterSlot1 = findViewById(R.id.cardPrinterSlot1);
        cardPrinterSlot2 = findViewById(R.id.cardPrinterSlot2);
        headerSlot1 = findViewById(R.id.headerSlot1);
        headerSlot2 = findViewById(R.id.headerSlot2);
        txtSlot1Name = findViewById(R.id.txtSlot1Name);
        txtSlot1Status = findViewById(R.id.txtSlot1Status);
        txtSlot1Footer = findViewById(R.id.txtSlot1Footer);
        txtSlot2Name = findViewById(R.id.txtSlot2Name);
        txtSlot2Status = findViewById(R.id.txtSlot2Status);
        txtSlot2Footer = findViewById(R.id.txtSlot2Footer);
        layoutSlot1Ink = findViewById(R.id.layoutSlot1Ink);
        layoutSlot2Ink = findViewById(R.id.layoutSlot2Ink);
        cardRecentPrints = findViewById(R.id.cardRecentPrints);
        layoutRecentRows = findViewById(R.id.layoutRecentRows);

        renderRecentPrintsCard();

        discovery = new PrinterDiscovery(this);
        currentPrinter = LocalPrefs.loadPrinter(this);
        renderPrinterHeader();

        txtWifiModeBadge.setOnClickListener(v -> showDiscoveryDialog());

        cardPrinterSlot1.setOnClickListener(v -> {
            if (slot1Printer == null || (currentPrinter != null
                    && slot1Printer.getUniqueKey().equals(currentPrinter.getUniqueKey()))) {
                showDiscoveryDialog();
            } else {
                selectAndConnectPrinter(slot1Printer);
            }
        });
        cardPrinterSlot1.setOnLongClickListener(v -> {
            showDiscoveryDialog();
            return true;
        });

        cardPrinterSlot2.setOnClickListener(v -> {
            if (slot2Printer == null || (currentPrinter != null
                    && slot2Printer.getUniqueKey().equals(currentPrinter.getUniqueKey()))) {
                showDiscoveryDialog();
            } else {
                selectAndConnectPrinter(slot2Printer);
            }
        });
        cardPrinterSlot2.setOnLongClickListener(v -> {
            showDiscoveryDialog();
            return true;
        });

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
        renderRecentPrintsCard();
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
        int showCount = Math.min(2, history.size());
        for (int i = 0; i < showCount; i++) {
            final LocalPrefs.PrintHistoryItem h = history.get(i);
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(Color.parseColor("#E8EDF3"));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, (int) Math.max(1f, d));
                dlp.leftMargin = (int) (16 * d);
                dlp.rightMargin = (int) (16 * d);
                layoutRecentRows.addView(div, dlp);
            }

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding((int) (16 * d), (int) (10 * d), (int) (16 * d), (int) (10 * d));

            TextView badge = new TextView(this);
            badge.setText(h.isPdf ? "PDF" : "IMG");
            badge.setTextSize(10f);
            badge.setTypeface(null, android.graphics.Typeface.BOLD);
            badge.setTextColor(Color.parseColor(h.isPdf ? "#B42318" : "#002B80"));
            badge.setBackgroundColor(Color.parseColor(h.isPdf ? "#FEE4E2" : "#DCE9FE"));
            badge.setPadding((int) (6 * d), (int) (4 * d), (int) (6 * d), (int) (4 * d));
            row.addView(badge);

            TextView name = new TextView(this);
            String extra = h.copies > 1 ? (" · " + h.copies + "x") : "";
            name.setText(h.title + extra);
            name.setTextColor(Color.parseColor("#111827"));
            name.setTextSize(13.5f);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            nlp.leftMargin = (int) (10 * d);
            nlp.rightMargin = (int) (10 * d);
            row.addView(name, nlp);

            TextView reprintBtn = new TextView(this);
            reprintBtn.setText("Reprint");
            reprintBtn.setTextColor(Color.parseColor("#002B80"));
            reprintBtn.setTextSize(12f);
            reprintBtn.setTypeface(null, android.graphics.Typeface.BOLD);
            reprintBtn.setBackgroundResource(R.drawable.bg_reprint_btn);
            reprintBtn.setPadding((int) (14 * d), (int) (6 * d), (int) (14 * d), (int) (6 * d));
            reprintBtn.setOnClickListener(v -> {
                try {
                    openPrintScreen(Uri.parse(h.uri), h.isPdf);
                } catch (Exception e) {
                    Toast.makeText(this, "Could not reopen file", Toast.LENGTH_SHORT).show();
                }
            });
            row.addView(reprintBtn);

            row.setOnClickListener(v -> showRecentPrintsDialog());
            layoutRecentRows.addView(row);
        }
        cardRecentPrints.setVisibility(View.VISIBLE);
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
            LocalPrefs.PrintHistoryItem chosen = history.get(idx);
            try {
                Uri uri = Uri.parse(chosen.uri);
                openPrintScreen(uri, chosen.isPdf);
            } catch (Exception e) {
                Toast.makeText(this, "Could not reopen file", Toast.LENGTH_SHORT).show();
            }
        });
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

    private String shortModel(PrinterInfo p, String fallback) {
        if (p == null) return fallback;
        String m = p.getDisplayModel().replace("EPSON ", "").replace(" Series", "").trim();
        return m.isEmpty() ? fallback : m;
    }

    private void renderPrinterHeader() {
        if (txtWifiModeBadge != null) {
            boolean onRouter = PrinterWifiHelper.isOnRouterWifi(this);
            txtWifiModeBadge.setText(onRouter ? "Router Wi-Fi" : "Wi-Fi Direct");
        }
        List<PrinterInfo> saved = LocalPrefs.loadAllPrinters(this);
        List<PrinterInfo> deduped = PrinterInfo.deduplicatePreferRouter(saved);

        slot1Printer = currentPrinter;
        slot2Printer = null;
        for (PrinterInfo p : deduped) {
            if (slot1Printer == null) {
                slot1Printer = p;
            } else if (!p.getUniqueKey().equals(slot1Printer.getUniqueKey())
                    && !p.normalizedModelKey().equals(slot1Printer.normalizedModelKey())) {
                slot2Printer = p;
                break;
            }
        }

        float d = getResources().getDisplayMetrics().density;
        boolean hasActive = currentPrinter != null;

        // Slot 1 styling (highlighted active card)
        txtSlot1Name.setText(shortModel(slot1Printer, "Select Printer"));
        txtSlot1Status.setText(hasActive ? "● Active" : "● Tap to add");
        txtSlot1Status.setTextColor(Color.parseColor(hasActive ? "#15803D" : "#5F6B7A"));
        cardPrinterSlot1.setStrokeColor(Color.parseColor(hasActive ? "#002B80" : "#D0D7DE"));
        cardPrinterSlot1.setStrokeWidth((int) ((hasActive ? 2f : 1f) * d));
        headerSlot1.setBackgroundColor(Color.parseColor(hasActive ? "#E8F0FE" : "#FFFFFF"));
        if (layoutSlot1Ink.getChildCount() == 0 && txtSlot1Footer != null) {
            txtSlot1Footer.setText(hasActive ? "Tap to manage" : "Tap to pick");
        }

        // Slot 2 styling (quick-switch second printer card)
        if (slot2Printer != null) {
            txtSlot2Name.setText(shortModel(slot2Printer, "Printer 2"));
            txtSlot2Status.setText("● Nearby");
            txtSlot2Status.setTextColor(Color.parseColor("#2563EB"));
            txtSlot2Footer.setText("Tap to switch");
        } else {
            String otherLabel = (slot1Printer != null && slot1Printer.normalizedModelKey().contains("6460"))
                    ? "L6390" : "L6460";
            txtSlot2Name.setText(otherLabel);
            txtSlot2Status.setText("● Not added");
            txtSlot2Status.setTextColor(Color.parseColor("#64748B"));
            txtSlot2Footer.setText("Tap to connect");
        }
        cardPrinterSlot2.setStrokeColor(Color.parseColor("#D0D7DE"));
        cardPrinterSlot2.setStrokeWidth((int) (1f * d));
        headerSlot2.setBackgroundColor(Color.WHITE);
    }

    private void refreshMiniInkStatus() {
        final PrinterInfo p = currentPrinter;
        if (p == null) return;
        executor.execute(() -> {
            PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(p);
            if (st.ok) {
                LocalPrefs.updatePrinterMetadata(this, p);
            }
            mainHandler.post(() -> {
                if (isFinishing()) return;
                if (!st.ok) {
                    txtSlot1Status.setText("● Offline");
                    txtSlot1Status.setTextColor(Color.parseColor("#B42318"));
                    return;
                }
                if (st.stateCode == 3) {
                    txtSlot1Status.setText("● Ready");
                    txtSlot1Status.setTextColor(Color.parseColor("#15803D"));
                } else if (st.stateCode == 4) {
                    txtSlot1Status.setText("● Busy");
                    txtSlot1Status.setTextColor(Color.parseColor("#002B80"));
                } else if (st.stateCode == 5) {
                    txtSlot1Status.setText("● Check");
                    txtSlot1Status.setTextColor(Color.parseColor("#B42318"));
                } else {
                    txtSlot1Status.setText("● Ready");
                    txtSlot1Status.setTextColor(Color.parseColor("#15803D"));
                }

                List<PrinterInfo.InkLevel> tanks = new ArrayList<>();
                for (PrinterInfo.InkLevel ink : st.inkLevels) {
                    if (!ink.isWaste) tanks.add(ink);
                }
                if (tanks.isEmpty()) return;

                float d = getResources().getDisplayMetrics().density;
                layoutSlot1Ink.removeAllViews();
                for (PrinterInfo.InkLevel ink : tanks) {
                    LinearLayout col = new LinearLayout(this);
                    col.setOrientation(LinearLayout.VERTICAL);
                    col.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    lp.leftMargin = (int) (2 * d);
                    lp.rightMargin = (int) (2 * d);
                    col.setLayoutParams(lp);

                    TextView label = new TextView(this);
                    label.setText(shortenInkName(ink.name));
                    label.setTextSize(9.5f);
                    label.setTypeface(null, android.graphics.Typeface.BOLD);
                    label.setTextColor(Color.parseColor("#334155"));
                    col.addView(label);

                    android.widget.FrameLayout track = new android.widget.FrameLayout(this);
                    GradientDrawable tbg = new GradientDrawable();
                    tbg.setColor(Color.parseColor("#E2E8F0"));
                    tbg.setCornerRadius(3f * d);
                    track.setBackground(tbg);
                    LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, (int) (5 * d));
                    trLp.topMargin = (int) (3 * d);
                    col.addView(track, trLp);

                    int pct = ink.level == -3 ? 100 : Math.max(0, Math.min(100, ink.level));
                    if (pct > 0) {
                        LinearLayout wrap = new LinearLayout(this);
                        wrap.setWeightSum(100f);
                        View fill = new View(this);
                        GradientDrawable fbg = new GradientDrawable();
                        try {
                            fbg.setColor(Color.parseColor(ink.colorHex));
                        } catch (Exception e) {
                            fbg.setColor(Color.DKGRAY);
                        }
                        fbg.setCornerRadius(3f * d);
                        fill.setBackground(fbg);
                        wrap.addView(fill, new LinearLayout.LayoutParams(
                                0, LinearLayout.LayoutParams.MATCH_PARENT, pct));
                        track.addView(wrap, new android.widget.FrameLayout.LayoutParams(
                                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
                    }
                    layoutSlot1Ink.addView(col);
                }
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
            txtSlot1Status.setText("● Connecting...");
            txtSlot1Status.setTextColor(Color.parseColor("#002B80"));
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
        me.print.ui.PrinterPickerDialog.show(this, currentPrinter, "Printers", true,
                new me.print.ui.PrinterPickerDialog.Callbacks() {
                    @Override
                    public void onPick(PrinterInfo picked) {
                        // If newly discovered DIRECT-*-EPSON* with no saved password, let user enter it once
                        if (!picked.isSaved && picked.wifiSsid != null && !picked.wifiSsid.isEmpty()
                                && (picked.wifiPassword == null || picked.wifiPassword.isEmpty())) {
                            showManualIpDialog(picked);
                        } else {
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
        boolean showingAll = LocalPrefs.isShowAllNearbyPrinters(this);
        String toggleLabel = showingAll ? "My Printers Only" : "Show All Nearby";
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
                .setNeutralButton(toggleLabel, (d, w) -> {
                    boolean next = !showingAll;
                    LocalPrefs.setShowAllNearbyPrinters(this, next);
                    Toast.makeText(this, next
                            ? "Showing all nearby printers"
                            : "Showing My Printers only", Toast.LENGTH_SHORT).show();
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
