package me.print;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LocalPrefs;
import me.print.print.PrintHelper;

public class StatusActivity extends AppCompatActivity {
    private PrinterInfo printer;
    private boolean pendingAutoStatus = false;
    private TextView txtStatusModel, txtStatusState, txtStatusReasons;
    private LinearLayout layoutInkBars;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_status);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());

        printer = (PrinterInfo) getIntent().getSerializableExtra("printer");
        if (printer == null) printer = LocalPrefs.loadPrinter(this);

        txtStatusModel = findViewById(R.id.txtStatusModel);
        txtStatusState = findViewById(R.id.txtStatusState);
        txtStatusReasons = findViewById(R.id.txtStatusReasons);
        layoutInkBars = findViewById(R.id.layoutInkBars);

        findViewById(R.id.btnRefreshStatus).setOnClickListener(v -> loadStatus());
        findViewById(R.id.btnNozzleCheck).setOnClickListener(v -> printNozzleCheck());
        findViewById(R.id.btnWebConfig).setOnClickListener(v -> openWebConfig());

        if (printer != null) {
            txtStatusModel.setText(printer.getDisplayModel());
            loadStatus();
        } else {
            txtStatusState.setText("No printer selected");
        }
    }

    private void loadStatus() {
        if (printer == null) return;
        if (!me.print.net.PrinterWifiHelper.isWifiConnected(this)) {
            pendingAutoStatus = true;
            txtStatusState.setText("Wi-Fi not connected");
            me.print.net.PrinterWifiHelper.showConnectToPrinterDialog(this, printer, () -> pendingAutoStatus = false);
            return;
        }
        txtStatusState.setText("Refreshing from " + printer.host + "...");
        executor.execute(() -> {
            PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(printer);
            if (st.ok) {
                LocalPrefs.updatePrinterMetadata(this, printer);
            }
            mainHandler.post(() -> {
                if (isFinishing()) return;
                if (!st.ok) {
                    txtStatusState.setText("Offline / Error: " + st.errorMessage);
                    txtStatusState.setTextColor(Color.parseColor("#C5221F"));
                    txtStatusReasons.setText("");
                    return;
                }
                txtStatusModel.setText(st.model);
                txtStatusState.setText(st.stateText);
                int stateColor = st.stateCode == 5 ? Color.parseColor("#C5221F")
                        : (st.stateCode == 4 ? Color.parseColor("#003399") : Color.parseColor("#1E8E3E"));
                txtStatusState.setTextColor(stateColor);

                if (!st.stateReasons.isEmpty()) {
                    txtStatusReasons.setText("Details: " + String.join(", ", st.stateReasons));
                } else {
                    txtStatusReasons.setText("Ready for printing & scanning");
                }

                layoutInkBars.removeAllViews();
                if (st.inkLevels.isEmpty()) {
                    TextView empty = new TextView(this);
                    empty.setText("Ink level attributes were not reported by this printer.");
                    empty.setTextColor(Color.parseColor("#5F6B7A"));
                    layoutInkBars.addView(empty);
                } else {
                    for (PrinterInfo.InkLevel ink : st.inkLevels) {
                        addInkBar(ink);
                    }
                }
            });
        });
    }

    private void addInkBar(PrinterInfo.InkLevel ink) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = (int) (12 * getResources().getDisplayMetrics().density);
        row.setLayoutParams(rlp);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView name = new TextView(this);
        name.setText(ink.name);
        name.setTextColor(Color.parseColor("#1A1F2B"));
        name.setTextSize(13f);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        name.setLayoutParams(nlp);
        header.addView(name);

        TextView pct = new TextView(this);
        String pctText;
        int barVal;
        if (ink.level >= 0) {
            pctText = ink.level + "%";
            barVal = Math.min(100, ink.level);
        } else if (ink.level == -3) {
            pctText = "OK (Remaining)";
            barVal = 100;
        } else {
            pctText = "Unknown";
            barVal = 0;
        }
        pct.setText(pctText);
        pct.setTextColor(Color.parseColor("#5F6B7A"));
        pct.setTextSize(13f);
        header.addView(pct);
        row.addView(header);

        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgress(barVal);
        int color;
        try {
            color = Color.parseColor(ink.colorHex);
        } catch (Exception e) {
            color = Color.parseColor("#003399");
        }
        pb.setProgressTintList(ColorStateList.valueOf(color));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (int) (14 * getResources().getDisplayMetrics().density));
        plp.topMargin = (int) (4 * getResources().getDisplayMetrics().density);
        pb.setLayoutParams(plp);
        row.addView(pb);

        layoutInkBars.addView(row);
    }

    private void printNozzleCheck() {
        if (printer == null) return;
        Toast.makeText(this, "Generating & sending CMYK nozzle check...", Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            try {
                byte[] pdf = PrintHelper.renderNozzleCheckPdf(printer.getDisplayModel());
                IppClient.PrintOptions opts = new IppClient.PrintOptions();
                opts.jobName = "CMYK Nozzle Check";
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
                        Toast.makeText(this, "Nozzle check sent!", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "Direct IPP failed (" + finalRes.message + "), opening Android print dialog...", Toast.LENGTH_LONG).show();
                        PrintHelper.printViaAndroidManager(this, "Nozzle Check", pdf, PrintHelper.PAPER_A4, 1);
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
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
        if (pendingAutoStatus && me.print.net.PrinterWifiHelper.isWifiConnected(this)) {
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
