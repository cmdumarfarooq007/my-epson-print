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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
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
        findViewById(R.id.btnDiscover).setOnClickListener(v -> showDiscoveryDialog());
        findViewById(R.id.btnManualIp).setOnClickListener(v -> showManualIpDialog());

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
        findViewById(R.id.cardCapture).setOnClickListener(v -> {
            Intent i = new Intent(this, CaptureActivity.class);
            if (currentPrinter != null) i.putExtra("printer", currentPrinter);
            startActivity(i);
        });
        findViewById(R.id.cardWebPrint).setOnClickListener(v ->
                startActivity(new Intent(this, WebPrintActivity.class)));
        findViewById(R.id.btnHelp).setOnClickListener(v ->
                startActivity(new Intent(this, HelpActivity.class)));

        if (currentPrinter != null) {
            refreshMiniInkStatus();
        }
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
                // Persist any HTTP 426 -> IPPS/HTTPS upgrade
                LocalPrefs.savePrinter(this, p);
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

    private void showDiscoveryDialog() {
        List<PrinterInfo> combined = new ArrayList<>(LocalPrefs.loadAllPrinters(this));
        List<String> labels = new ArrayList<>();
        Runnable rebuildLabels = () -> {
            labels.clear();
            for (PrinterInfo p : combined) {
                String tag = (currentPrinter != null && p.host.equalsIgnoreCase(currentPrinter.host))
                        ? "  [Active]" : (p.isSaved ? "  [Saved]" : "  [Found]");
                labels.add(p.getDisplayModel() + tag + "\n" + p.host
                        + (p.supportsScan ? "  ·  Print + Scan" : "  ·  Print")
                        + (p.ippUseTls ? "  ·  IPPS" : ""));
            }
            if (labels.isEmpty()) {
                labels.add("Scanning Wi-Fi for Epson printers...");
            }
        };
        rebuildLabels.run();

        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_list_item_1, labels);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Printers (Tap to switch)")
                .setAdapter(adapter, (d, which) -> {
                    if (which >= 0 && which < combined.size()) {
                        discovery.stop();
                        currentPrinter = combined.get(which);
                        LocalPrefs.savePrinter(this, currentPrinter);
                        renderPrinterHeader();
                        refreshMiniInkStatus();
                        Toast.makeText(this, "Switched to " + currentPrinter.getDisplayModel(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("Enter IP", (d, w) -> {
                    discovery.stop();
                    showManualIpDialog();
                })
                .setPositiveButton("Manage Saved", (d, w) -> {
                    discovery.stop();
                    showManageSavedDialog();
                })
                .setNegativeButton("Close", (d, w) -> discovery.stop())
                .setOnCancelListener(d -> discovery.stop())
                .create();

        dialog.show();

        discovery.start(7000, new PrinterDiscovery.Callback() {
            @Override
            public void onUpdate(List<PrinterInfo> printers) {
                for (PrinterInfo np : printers) {
                    boolean merged = false;
                    for (int i = 0; i < combined.size(); i++) {
                        if (combined.get(i).host.equalsIgnoreCase(np.host)) {
                            np.isSaved = combined.get(i).isSaved;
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
                    labels.add("No printers found via mDNS.\nTap 'Enter IP' below.");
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
            items[i] = "Delete " + saved.get(i).getDisplayModel() + " (" + saved.get(i).host + ")";
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("Remove Saved Printer")
                .setItems(items, (d, which) -> {
                    LocalPrefs.deletePrinter(this, saved.get(which).host);
                    currentPrinter = LocalPrefs.loadPrinter(this);
                    renderPrinterHeader();
                    refreshMiniInkStatus();
                    Toast.makeText(this, "Removed " + saved.get(which).getDisplayModel(), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showManualIpDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        EditText edtIp = new EditText(this);
        edtIp.setHint("Printer IP (e.g. 192.168.1.50)");
        if (currentPrinter != null) edtIp.setText(currentPrinter.host);
        box.addView(edtIp);

        EditText edtName = new EditText(this);
        edtName.setHint("Model Name (e.g. Epson L6460 / L6390)");
        if (currentPrinter != null) edtName.setText(currentPrinter.name);
        box.addView(edtName);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Add Printer by IP")
                .setMessage("Find the IP on your printer screen under Wi-Fi Settings → Network Status.")
                .setView(box)
                .setPositiveButton("Connect", (d, w) -> {
                    String ip = edtIp.getText().toString().trim();
                    String name = edtName.getText().toString().trim();
                    if (ip.isEmpty()) {
                        Toast.makeText(this, "IP address is required", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (name.isEmpty()) name = "Epson EcoTank (" + ip + ")";
                    PrinterInfo info = new PrinterInfo(name, ip);
                    info.supportsScan = true;
                    info.supportsPrint = true;
                    currentPrinter = info;
                    LocalPrefs.savePrinter(this, info);
                    renderPrinterHeader();
                    refreshMiniInkStatus();
                    Toast.makeText(this, "Saved " + name, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }
}
