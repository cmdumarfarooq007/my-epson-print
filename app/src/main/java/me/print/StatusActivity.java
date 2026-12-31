package me.print;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import me.print.ui.AppDialog;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LanHttp;
import me.print.net.LocalPrefs;
import me.print.net.PrinterWifiHelper;
import me.print.print.PrintHelper;

public class StatusActivity extends AppCompatActivity {
    private PrinterInfo printer;
    private boolean pendingAutoStatus = false;
    private TextView txtStatusModel, txtStatusState, txtStatusReasons;
    private LinearLayout layoutInkBars, layoutMaintBox;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LanHttp.init(this);
        setContentView(R.layout.activity_status);

        printer = (PrinterInfo) getIntent().getSerializableExtra("printer");
        if (printer == null) printer = LocalPrefs.loadPrinter(this);

        txtStatusModel = findViewById(R.id.txtStatusModel);
        txtStatusState = findViewById(R.id.txtStatusState);
        txtStatusReasons = findViewById(R.id.txtStatusReasons);
        layoutInkBars = findViewById(R.id.layoutInkBars);
        layoutMaintBox = findViewById(R.id.layoutMaintBox);

        findViewById(R.id.btnStatusBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnRefreshStatus).setOnClickListener(v -> {
            if (!PrinterWifiHelper.isWifiEnabled(this)) {
                PrinterWifiHelper.showWifiDisabledDialog(this);
                return;
            }
            v.animate().rotationBy(360f).setDuration(450).start();
            loadStatus();
        });
        findViewById(R.id.rowPrinterSelect).setOnClickListener(v -> openPrinterPicker());
        findViewById(R.id.btnNozzleCheck).setOnClickListener(v -> printNozzleCheck());
        findViewById(R.id.btnWebConfig).setOnClickListener(v -> openHardwareMaintenance());
        findViewById(R.id.btnDiagnostics).setOnClickListener(v -> runDiagnostics());

        me.print.ui.UiTooltips.set(findViewById(R.id.btnStatusBack), "Back");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnRefreshStatus), "Refresh ink & printer status");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnWebConfig), "Open printer web page");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnNozzleCheck), "Print CMYK test page / check maintenance");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnDiagnostics), "Run connection diagnostics");

        if (printer != null) {
            txtStatusModel.setText(printer.getDisplayModel());
            loadStatus();
        } else {
            txtStatusState.setText("No printer selected");
            txtStatusReasons.setText("Tap Printer above to select one.");
        }
    }

    private void openPrinterPicker() {
        me.print.ui.PrinterPickerDialog.show(this, printer, "Printers", false, picked -> {
            printer = picked;
            LocalPrefs.savePrinter(this, printer);
            txtStatusModel.setText(printer.getDisplayModel());
            if (picked.wifiSsid != null && !picked.wifiSsid.trim().isEmpty()) {
                PrinterWifiHelper.connect(this, picked.wifiSsid, picked.wifiPassword, new PrinterWifiHelper.Callback() {
                    @Override public void onConnected() { if (!isFinishing()) loadStatus(); }
                    @Override public void onUnavailable(String reason) { if (!isFinishing()) loadStatus(); }
                });
            } else {
                PrinterWifiHelper.releaseIfNotSameNetwork(this, picked);
                loadStatus();
            }
        });
    }

    private void loadStatus() {
        if (printer == null) return;
        if (!PrinterWifiHelper.isWifiConnected(this)) {
            pendingAutoStatus = true;
            txtStatusState.setText("Not Connected");
            txtStatusState.setTextColor(Color.parseColor("#C5221F"));
            txtStatusReasons.setText("Wi-Fi is off or disconnected.");
            PrinterWifiHelper.showConnectToPrinterDialog(this, printer, () -> pendingAutoStatus = false);
            return;
        }
        txtStatusState.setText("Checking...");
        txtStatusState.setTextColor(Color.BLACK);
        txtStatusReasons.setText("Contacting " + printer.getDisplayModel() + "...");

        final PrinterInfo target = printer;
        executor.execute(() -> {
            PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(target);
            if (st.ok) {
                LocalPrefs.updatePrinterMetadata(this, target);
            }
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed() || target != printer) return;
                if (!st.ok) {
                    me.print.ui.FriendlyError.Described d = me.print.ui.FriendlyError.describe(st.errorMessage);
                    txtStatusState.setText(d.title);
                    txtStatusState.setTextColor(Color.parseColor("#C5221F"));
                    txtStatusReasons.setText(d.message);
                    layoutInkBars.removeAllViews();
                    layoutMaintBox.removeAllViews();
                    return;
                }
                txtStatusModel.setText(st.model);
                if (st.stateCode == 3) {
                    txtStatusState.setText("Ready");
                    txtStatusState.setTextColor(Color.BLACK);
                    txtStatusReasons.setText("Ready to print.");
                } else if (st.stateCode == 4) {
                    txtStatusState.setText("Busy");
                    txtStatusState.setTextColor(Color.parseColor("#002B80"));
                    txtStatusReasons.setText("Printing or processing a job.");
                } else if (st.stateCode == 5) {
                    txtStatusState.setText("Attention");
                    txtStatusState.setTextColor(Color.parseColor("#C5221F"));
                    me.print.model.PrinterAlertMapper.Alert alert =
                            me.print.model.PrinterAlertMapper.mostSevere(st.stateReasons);
                    if (alert != null) {
                        txtStatusReasons.setText(alert.title + " — " + alert.guidance);
                    } else {
                        txtStatusReasons.setText(st.stateReasons.isEmpty()
                                ? "Check printer display."
                                : String.join(", ", st.stateReasons));
                    }
                } else {
                    txtStatusState.setText("Ready");
                    txtStatusState.setTextColor(Color.BLACK);
                    txtStatusReasons.setText("Ready to print.");
                }

                layoutInkBars.removeAllViews();
                layoutMaintBox.removeAllViews();
                boolean foundMaintBox = false;
                for (PrinterInfo.InkLevel ink : st.inkLevels) {
                    if (ink.isWaste) {
                        foundMaintBox = true;
                        if (ink.level == -3) {
                            TextView ok = new TextView(this);
                            ok.setText("OK (exact % not reported)");
                            ok.setTextColor(Color.parseColor("#15803D"));
                            ok.setPadding(16, 16, 16, 16);
                            layoutMaintBox.addView(ok);
                        } else if (ink.level < 0) {
                            TextView unk = new TextView(this);
                            unk.setText("Service life not reported by printer.");
                            unk.setTextColor(Color.parseColor("#5F6B7A"));
                            unk.setPadding(16, 16, 16, 16);
                            layoutMaintBox.addView(unk);
                        } else {
                            int pct = Math.max(0, Math.min(100, ink.level));
                            addSplitBar(layoutMaintBox, pct + "%", pct, "#B59E49");
                        }
                    } else {
                        String shortLabel = cleanInkLabel(ink.name);
                        addSplitBar(layoutInkBars, shortLabel, ink.level, ink.colorHex);
                    }
                }
                if (layoutInkBars.getChildCount() == 0) {
                    TextView empty = new TextView(this);
                    empty.setText("Ink levels not reported by printer.");
                    empty.setTextColor(Color.parseColor("#8E959E"));
                    empty.setPadding(16, 16, 16, 16);
                    layoutInkBars.addView(empty);
                }
                if (!foundMaintBox) {
                    TextView empty = new TextView(this);
                    empty.setText("Not reported by this printer.");
                    empty.setTextColor(Color.parseColor("#8E959E"));
                    empty.setPadding(16, 16, 16, 16);
                    layoutMaintBox.addView(empty);
                }
            });
        });
    }

    private String cleanInkLabel(String raw) {
        if (raw == null) return "Ink";
        String l = raw.toLowerCase(java.util.Locale.US);
        if (l.contains("photo") && (l.contains("black") || l.contains("bk"))) return "Photo Black";
        if (l.contains("matte") && (l.contains("black") || l.contains("bk"))) return "Matte Black";
        if (l.contains("pigment") && (l.contains("black") || l.contains("bk"))) return "Pigment Black";
        if (l.contains("black") || l.contains("bk")) return "Black";
        if (l.contains("cyan")) return "Cyan";
        if (l.contains("magenta")) return "Magenta";
        if (l.contains("yellow")) return "Yellow";
        return raw;
    }

    private void addSplitBar(LinearLayout parent, String labelText, int level, String hexColor) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (34 * d));
        rlp.bottomMargin = (int) (3 * d);
        row.setLayoutParams(rlp);

        // Left gray label block (matching screenshot)
        TextView lbl = new TextView(this);
        lbl.setText(labelText);
        lbl.setTextColor(Color.parseColor("#222222"));
        lbl.setTextSize(14f);
        lbl.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        lbl.setBackgroundColor(Color.parseColor("#C2C2C2"));
        lbl.setPadding(0, 0, (int) (10 * d), 0);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.44f);
        row.addView(lbl, llp);

        // Right framed flat gauge bar
        FrameLayout gauge = new FrameLayout(this);
        GradientDrawable border = new GradientDrawable();
        border.setColor(Color.WHITE);
        border.setStroke((int) (1.2f * d), Color.parseColor("#BDBDBD"));
        gauge.setBackground(border);
        int pad = (int) (3 * d);
        gauge.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.56f);
        row.addView(gauge, glp);

        int pct = level < 0 ? 0 : Math.max(0, Math.min(100, level));
        if (level == -3) {
            TextView note = new TextView(this);
            note.setText("OK");
            note.setTextColor(Color.parseColor("#15803D"));
            note.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            note.setPadding((int) (8 * d), 0, 0, 0);
            gauge.addView(note);
        } else if (level < 0) {
            TextView note = new TextView(this);
            note.setText("Unknown");
            note.setTextColor(Color.parseColor("#5F6B7A"));
            note.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            note.setPadding((int) (8 * d), 0, 0, 0);
            gauge.addView(note);
        } else {
            if (pct > 0) {
                LinearLayout fillWrap = new LinearLayout(this);
                fillWrap.setOrientation(LinearLayout.HORIZONTAL);
                fillWrap.setWeightSum(100f);

                View fill = new View(this);
                int color;
                try {
                    color = Color.parseColor(hexColor);
                } catch (Exception e) {
                    color = Color.BLACK;
                }
                fill.setBackgroundColor(color);
                fillWrap.addView(fill, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, pct));
                gauge.addView(fillWrap, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            }
            TextView pctLbl = new TextView(this);
            pctLbl.setText(pct + "%");
            pctLbl.setTextSize(11.5f);
            pctLbl.setTypeface(null, Typeface.BOLD);
            pctLbl.setTextColor(Color.parseColor("#111827"));
            pctLbl.setBackgroundColor(Color.parseColor("#D9FFFFFF"));
            pctLbl.setPadding((int) (5 * d), 0, (int) (5 * d), 0);
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.END | Gravity.CENTER_VERTICAL);
            plp.rightMargin = (int) (4 * d);
            gauge.addView(pctLbl, plp);
        }

        parent.addView(row);
    }

    private void printNozzleCheck() {
        if (printer == null) return;
        Toast.makeText(this, "Sending CMYK Test Page...", Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            try {
                byte[] pdf = PrintHelper.renderNozzleCheckPdf(printer.getDisplayModel());
                IppClient.PrintOptions opts = new IppClient.PrintOptions();
                opts.jobName = "Print Test Page (CMYK)";
                opts.documentFormat = "application/pdf";
                opts.copies = 1;
                opts.media = "iso_a4_210x297mm";
                opts.colorMode = "color";
                opts.quality = 5;
                IppClient.PrintResult res = IppClient.printJob(printer, pdf, opts);
                if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED) {
                    byte[] jpeg = PrintHelper.renderPdfBytesToJpeg(this, pdf, 0);
                    opts.documentFormat = "image/jpeg";
                    res = IppClient.printJob(printer, jpeg, opts);
                }
                final IppClient.PrintResult finalRes = res;
                mainHandler.post(() -> {
                    if (finalRes.ok) {
                        Toast.makeText(this, "CMYK test page sent!", Toast.LENGTH_SHORT).show();
                    } else {
                        me.print.ui.FriendlyError.show(this, finalRes.message, "Retry", this::printNozzleCheck);
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void runDiagnostics() {
        if (printer == null) {
            Toast.makeText(this, "Select a printer first", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Running diagnostics on " + printer.getDisplayModel() + "...", Toast.LENGTH_SHORT).show();
        final PrinterInfo target = printer;
        executor.execute(() -> {
            StringBuilder sb = new StringBuilder();
            sb.append("=== App & Device ===\n");
            sb.append("App: MyPrint v").append(BuildConfig.VERSION_NAME)
                    .append(" (code ").append(BuildConfig.VERSION_CODE).append(")\n");
            sb.append("Android: ").append(android.os.Build.VERSION.RELEASE)
                    .append(" (SDK ").append(android.os.Build.VERSION.SDK_INT).append(")\n");
            sb.append("Device: ").append(android.os.Build.MANUFACTURER)
                    .append(" ").append(android.os.Build.MODEL).append("\n\n");

            sb.append("=== Network & Permissions ===\n");
            sb.append(PrinterWifiHelper.getNetworkSummary(this)).append("\n\n");

            sb.append("=== Printer Connection ===\n");
            sb.append("Printer: ").append(target.getDisplayModel()).append("\n");
            sb.append("Host: ").append(target.host).append("\n");
            sb.append("SSID: ").append(target.wifiSsid == null || target.wifiSsid.isEmpty() ? "(none)" : target.wifiSsid).append("\n");
            sb.append("Key: ").append(target.getUniqueKey()).append("\n");

            String pin = LanHttp.getPinnedFingerprint(this, target.getUniqueKey());
            sb.append("TLS Pin: ").append(pin == null ? "(not pinned yet)" : (pin.substring(0, Math.min(16, pin.length())) + "...")).append("\n");

            sb.append("Open TCP ports: ");
            int[] ports = new int[]{80, 443, 631, 8080};
            boolean any = false;
            for (int port : ports) {
                try (java.net.Socket s = new java.net.Socket()) {
                    s.connect(new java.net.InetSocketAddress(target.host, port), 1200);
                    sb.append(port).append(" ");
                    any = true;
                } catch (Exception ignored) {}
            }
            if (!any) sb.append("(none reachable)");

            sb.append("\n\n=== IPP Attributes & Capabilities ===\n");
            sb.append("IPP URL: ").append(target.getIppHttpUrl()).append("\n");
            PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(target);
            sb.append("OK: ").append(st.ok).append(" | State: ").append(st.stateText).append(" (").append(st.stateCode).append(")\n");
            if (st.errorMessage != null) sb.append("Error: ").append(st.errorMessage).append("\n");
            sb.append("Reasons: ").append(st.stateReasons).append("\n");
            sb.append("Formats: ").append(st.supportedFormats).append("\n");
            sb.append("Sides: ").append(st.supportedSides).append("\n");
            if (st.capabilities != null) {
                me.print.model.PrinterCapabilities c = st.capabilities;
                sb.append("Color supported: ").append(c.supportsColor)
                        .append(" | ColorModes: ").append(c.supportedColorModes).append("\n");
                sb.append("Borderless: ").append(c.supportsBorderless)
                        .append(" | PWG SheetBack: ").append(c.pwgSheetBack.isEmpty() ? "(none)" : c.pwgSheetBack).append("\n");
                sb.append("Media (").append(c.supportedMedia.size()).append("): ").append(c.supportedMedia).append("\n");
                sb.append("MediaTypes: ").append(c.supportedMediaTypes).append("\n");
                sb.append("MediaSources: ").append(c.supportedMediaSources).append("\n");
                sb.append("Qualities: ").append(c.supportedQualities).append("\n");
                StringBuilder opsHex = new StringBuilder("[");
                for (int i = 0; i < c.supportedOperations.size(); i++) {
                    if (i > 0) opsHex.append(", ");
                    opsHex.append("0x").append(String.format(java.util.Locale.US, "%04X", c.supportedOperations.get(i)));
                }
                opsHex.append("]");
                sb.append("Operations: ").append(opsHex).append("\n");
            }
            sb.append("Markers:\n");
            if (st.inkLevels.isEmpty()) {
                sb.append("  (none)\n");
            } else {
                for (PrinterInfo.InkLevel il : st.inkLevels) {
                    sb.append("  - ").append(il.name)
                            .append(" | lvl=").append(il.level)
                            .append(" | type=").append(il.markerType)
                            .append(" | waste=").append(il.isWaste)
                            .append("\n");
                }
            }
            LocalPrefs.PrintSettings curSet = LocalPrefs.loadPrintSettings(this, target.getUniqueKey());
            sb.append("Cached PrintSettings: media=").append(curSet.mediaKeyword.isEmpty() ? "(default)" : curSet.mediaKeyword)
                    .append(" duplexIdx=").append(curSet.duplexIdx)
                    .append(" grayscale=").append(curSet.grayscale)
                    .append(" qualityIdx=").append(curSet.qualityIdx)
                    .append(" borderless=").append(curSet.borderless).append("\n");

            sb.append("\n=== eSCL (Scan) ===\n");
            sb.append(me.print.net.EsclClient.getDiagnostics(target));

            sb.append("\n=== Recent Events (").append(me.print.net.AppLog.size()).append("/")
                    .append(me.print.net.AppLog.MAX_ENTRIES).append(") ===\n");
            sb.append(me.print.net.AppLog.dump());

            final String report = sb.toString();
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed() || target != printer) return;
                float d = getResources().getDisplayMetrics().density;
                TextView tv = new TextView(this);
                tv.setText(report);
                tv.setTextSize(11f);
                tv.setTypeface(Typeface.MONOSPACE);
                tv.setTextColor(Color.parseColor("#111827"));
                tv.setTextIsSelectable(true);
                tv.setPadding((int) (14 * d), (int) (8 * d), (int) (14 * d), (int) (8 * d));

                new AppDialog.Builder(this)
                        .setTitle("Connection Diagnostics")
                        .setView(tv)
                        .setNeutralButton("Clear Log", () -> {
                            me.print.net.AppLog.clear();
                            Toast.makeText(this, "Event log cleared", Toast.LENGTH_SHORT).show();
                        })
                        .setNegativeButton("Share", () -> {
                            Intent share = new Intent(Intent.ACTION_SEND);
                            share.setType("text/plain");
                            share.putExtra(Intent.EXTRA_SUBJECT, "MyPrint Diagnostics — " + target.getDisplayModel());
                            share.putExtra(Intent.EXTRA_TEXT, report);
                            startActivity(Intent.createChooser(share, "Share Diagnostics Report"));
                        })
                        .setPositiveButton("Copy", () -> {
                            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("Printer Diagnostics", report));
                                Toast.makeText(this, "Diagnostics copied!", Toast.LENGTH_SHORT).show();
                            }
                        })
                        .show();
            });
        });
    }

    private void openHardwareMaintenance() {
        if (printer == null) {
            Toast.makeText(this, "Select a printer first", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Checking printer maintenance access...", Toast.LENGTH_SHORT).show();
        final PrinterInfo target = printer;
        executor.execute(() -> {
            me.print.net.EpsonMaintenanceClient.ProbeResult probe =
                    me.print.net.EpsonMaintenanceClient.probeMaintenance(target);
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                String webUrl = (probe.url != null && !probe.url.isEmpty())
                        ? probe.url : target.getWebConfigUrl();
                String statusNote;
                if (probe.status == me.print.net.EpsonMaintenanceClient.Status.ENDPOINT_OPEN) {
                    statusNote = "Your printer exposes maintenance inside its web page. Tap below to open it.";
                } else if (probe.status == me.print.net.EpsonMaintenanceClient.Status.AUTH_REQUIRED) {
                    statusNote = "Your printer requires its administrator login in WebConfig before running maintenance.";
                } else {
                    statusNote = "Direct Nozzle Check / Head Cleaning isn't exposed over IPP on this firmware.";
                }
                String msg = statusNote + "\n\n"
                        + "On the printer panel (" + target.getDisplayModel() + "):\n"
                        + "• Nozzle Check: Settings → Maintenance → Print Head Nozzle Check\n"
                        + "• Head Cleaning: Settings → Maintenance → Print Head Cleaning\n"
                        + "• Power Cleaning: Settings → Maintenance → Power Cleaning (if streaks persist)";
                AppDialog.confirm(
                        this,
                        "Nozzle Check & Head Cleaning",
                        msg,
                        "Close",
                        "Open Printer Web Page",
                        () -> {
                            try {
                                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(webUrl));
                                startActivity(i);
                            } catch (Exception e) {
                                Toast.makeText(this, "No browser app found", Toast.LENGTH_SHORT).show();
                            }
                        });
            });
        });
    }

    private void openWebConfig() {
        if (printer == null) return;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(printer.getWebConfigUrl()));
        startActivity(i);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingAutoStatus && PrinterWifiHelper.isWifiConnected(this)) {
            pendingAutoStatus = false;
            loadStatus();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
