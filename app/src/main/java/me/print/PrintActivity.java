package me.print;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LocalPrefs;
import me.print.print.PrintHelper;
import me.print.ui.PrintCanvasView;

public class PrintActivity extends AppCompatActivity {
    private Uri fileUri;
    private boolean isPdf = false;
    private PrinterInfo printer;
    private Bitmap loadedBitmap;
    private final List<Bitmap> photoList = new ArrayList<>();
    private int photosPerPage = 1; // 1 = free drag/resize, 2 = 2-up, 4 = 4-up

    // PDF pager state
    private int pdfPageCount = 1;
    private int currentPdfPage = 0;
    private String pageRangeSpec = "All";

    // Persisted Print Settings state (mirrors Epson iPrint Print Settings)
    private int copies = 1;
    private int paper = PrintHelper.PAPER_A4;
    private boolean borderless = false;
    private boolean grayscale = false;
    private int duplexIdx = 0; // 0=Off, 1=Long edge, 2=Short edge
    private int qualityIdx = 1; // 0=Draft, 1=Standard, 2=High
    private int mediaTypeIdx = 0; // 0=Plain, 1=Glossy, 2=Matte
    private int paperSourceIdx = 0; // 0=Automatic, 1=Main/Cassette, 2=Rear Feed
    private boolean printDate = false;
    private boolean autoCorrect = false;
    private boolean useSystemPrint = false;
    private boolean fillMode = false;
    private AlertDialog settingsDialog;

    private PrintCanvasView printCanvas;
    private ImageView imgPdfPreview;
    private View layoutPdfPager;
    private TextView txtPaperBadge, txtPrintStatus, txtPageCounter;
    private EditText edtPageFrom, edtPageTo;
    private MaterialButton btnAddPhoto, btnReset, btnRotatePhoto, btnFill, btnPrint;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private static final String[] PAPER_LABELS = new String[]{
            "A4 210 × 297 mm", "Letter 8.5 × 11 in", "4 × 6 in Photo"
    };
    private static final String[] QUALITY_LABELS = new String[]{"Draft", "Standard", "High"};
    private static final String[] DUPLEX_LABELS = new String[]{"Off", "Long edge", "Short edge"};
    private static final String[] MEDIA_TYPE_LABELS = new String[]{"Plain Paper", "Photo Paper Glossy", "Matte Paper"};
    private static final String[] MEDIA_TYPE_IPP = new String[]{"stationery", "photographic-glossy", "stationery-coated"};
    private static final String[] PAPER_SOURCE_LABELS = new String[]{"Automatic", "Cassette (Main)", "Rear Feed"};
    private static final String[] PAPER_SOURCE_IPP = new String[]{"auto", "main", "rear"};
    private static final String[] NUP_LABELS = new String[]{
            "1 photo (Free Drag & Resize)", "2 photos per page (2-up)", "4 photos per page (4-up)"
    };

    private final ActivityResultLauncher<String[]> addPhotoPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) addExtraPhoto(uri);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_print);

        // Restore persisted print settings
        LocalPrefs.PrintSettings saved = LocalPrefs.loadPrintSettings(this);
        paper = saved.paper;
        borderless = saved.borderless;
        grayscale = saved.grayscale;
        qualityIdx = saved.qualityIdx;
        duplexIdx = saved.duplexIdx;
        mediaTypeIdx = saved.mediaTypeIdx;
        paperSourceIdx = saved.paperSourceIdx;
        printDate = saved.printDate;
        autoCorrect = saved.autoCorrect;
        useSystemPrint = saved.useSystemPrint;

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());

        printCanvas = findViewById(R.id.printCanvas);
        imgPdfPreview = findViewById(R.id.imgPdfPreview);
        layoutPdfPager = findViewById(R.id.layoutPdfPager);
        txtPaperBadge = findViewById(R.id.txtPaperBadge);
        txtPrintStatus = findViewById(R.id.txtPrintStatus);
        txtPageCounter = findViewById(R.id.txtPageCounter);
        edtPageFrom = findViewById(R.id.edtPageFrom);
        edtPageTo = findViewById(R.id.edtPageTo);
        btnAddPhoto = findViewById(R.id.btnAddPhoto);
        btnReset = findViewById(R.id.btnReset);
        btnRotatePhoto = findViewById(R.id.btnRotatePhoto);
        btnFill = findViewById(R.id.btnFill);
        btnPrint = findViewById(R.id.btnPrint);

        resolveIntent(getIntent());
        toolbar.setTitle(isPdf ? "Print Documents" : "Print Photos");

        findViewById(R.id.btnPrintSettings).setOnClickListener(v -> showSettingsDialog());
        txtPaperBadge.setOnClickListener(v -> showSettingsDialog());

        btnAddPhoto.setOnClickListener(v -> {
            if (photoList.size() >= 4) {
                Toast.makeText(this, "Up to 4 photos per sheet supported", Toast.LENGTH_SHORT).show();
                return;
            }
            addPhotoPicker.launch(new String[]{"image/*"});
        });

        btnReset.setOnClickListener(v -> {
            fillMode = false;
            btnFill.setText("FILL");
            printCanvas.resetPlacement();
        });
        btnRotatePhoto.setOnClickListener(v -> {
            if (photoList.isEmpty()) return;
            if (photosPerPage == 1 && loadedBitmap != null) {
                Matrix m = new Matrix();
                m.postRotate(90);
                loadedBitmap = Bitmap.createBitmap(
                        loadedBitmap, 0, 0, loadedBitmap.getWidth(), loadedBitmap.getHeight(), m, true);
                photoList.set(0, loadedBitmap);
                printCanvas.setBitmap(loadedBitmap, true);
            } else {
                // Rotate last added photo in collage mode
                int idx = photoList.size() - 1;
                Bitmap b = photoList.get(idx);
                Matrix m = new Matrix();
                m.postRotate(90);
                photoList.set(idx, Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true));
                refreshPhotoCanvas();
            }
        });
        btnFill.setText("FILL");
        btnFill.setOnClickListener(v -> {
            fillMode = !fillMode;
            if (fillMode) {
                printCanvas.fillPage();
                btnFill.setText("FIT");
            } else {
                printCanvas.resetPlacement();
                btnFill.setText("FILL");
            }
        });

        findViewById(R.id.btnPrevPage).setOnClickListener(v -> {
            if (currentPdfPage > 0) {
                currentPdfPage--;
                renderPdfPreviewPage(currentPdfPage);
            }
        });
        findViewById(R.id.btnNextPage).setOnClickListener(v -> {
            if (currentPdfPage < pdfPageCount - 1) {
                currentPdfPage++;
                renderPdfPreviewPage(currentPdfPage);
            }
        });

        btnPrint.setOnClickListener(v -> executePrint());

        if (isPdf) {
            printCanvas.setVisibility(View.GONE);
            imgPdfPreview.setVisibility(View.VISIBLE);
            btnAddPhoto.setVisibility(View.GONE);
            btnReset.setVisibility(View.GONE);
            btnRotatePhoto.setVisibility(View.GONE);
            btnFill.setVisibility(View.GONE);
            txtPrintStatus.setText("Tap gear icon for Copies, Page Range, Paper & Duplex");
        }
        updatePaperBadge();
        loadPreview();
    }

    private void persistSettings() {
        LocalPrefs.PrintSettings s = new LocalPrefs.PrintSettings();
        s.paper = paper;
        s.borderless = borderless;
        s.grayscale = grayscale;
        s.qualityIdx = qualityIdx;
        s.duplexIdx = duplexIdx;
        s.mediaTypeIdx = mediaTypeIdx;
        s.paperSourceIdx = paperSourceIdx;
        s.printDate = printDate;
        s.autoCorrect = autoCorrect;
        s.useSystemPrint = useSystemPrint;
        LocalPrefs.savePrintSettings(this, s);
    }

    private void resolveIntent(Intent intent) {
        if (intent == null) return;
        printer = (PrinterInfo) intent.getSerializableExtra("printer");
        if (printer == null) printer = LocalPrefs.loadPrinter(this);

        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            fileUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            String type = intent.getType();
            isPdf = type != null && type.contains("pdf");
        } else {
            fileUri = intent.getData();
            isPdf = intent.getBooleanExtra("isPdf", false);
        }
    }

    private void updatePaperBadge() {
        String label = PAPER_LABELS[paper];
        String colorTag = grayscale ? " · B&W" : "";
        String nupTag = (!isPdf && photosPerPage > 1) ? (" · " + photosPerPage + "-up") : "";
        txtPaperBadge.setText(label + colorTag + nupTag);
    }

    private void addExtraPhoto(Uri uri) {
        executor.execute(() -> {
            try {
                Bitmap b = PrintHelper.decodeBitmap(this, uri, 2000);
                photoList.add(b);
                if (photoList.size() == 2 && photosPerPage < 2) photosPerPage = 2;
                else if (photoList.size() >= 3 && photosPerPage < 4) photosPerPage = 4;
                mainHandler.post(() -> {
                    updatePaperBadge();
                    refreshPhotoCanvas();
                    txtPrintStatus.setText(photoList.size() + " photos on sheet (" + photosPerPage + "-up)");
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Error adding photo: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void refreshPhotoCanvas() {
        if (photoList.isEmpty()) return;
        printCanvas.setPaper(paper);
        printCanvas.setBorderless(borderless);
        printCanvas.setGrayscale(grayscale);
        if (photosPerPage == 1 || photoList.size() == 1) {
            loadedBitmap = PrintHelper.applyPhotoEffects(photoList.get(0), autoCorrect, printDate);
            printCanvas.setBitmap(loadedBitmap, true);
        } else {
            int[] sz = printCanvas.getPageSizePts();
            Bitmap sheet = PrintHelper.renderNupSheet(photoList, photosPerPage, sz[0], sz[1], borderless, grayscale);
            sheet = PrintHelper.applyPhotoEffects(sheet, autoCorrect, printDate);
            printCanvas.setBitmap(sheet, true);
        }
    }

    private void loadPreview() {
        if (fileUri == null) {
            txtPrintStatus.setText("No file selected.");
            btnPrint.setEnabled(false);
            return;
        }
        if (isPdf) {
            renderPdfPreviewPage(0);
        } else {
            executor.execute(() -> {
                try {
                    loadedBitmap = PrintHelper.decodeBitmap(this, fileUri, 2400);
                    photoList.clear();
                    photoList.add(loadedBitmap);
                    mainHandler.post(this::refreshPhotoCanvas);
                } catch (Exception e) {
                    mainHandler.post(() -> txtPrintStatus.setText("Preview error: " + e.getMessage()));
                }
            });
        }
    }

    private void renderPdfPreviewPage(int pageIndex) {
        executor.execute(() -> {
            try {
                ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(fileUri, "r");
                if (pfd != null) {
                    PdfRenderer renderer = new PdfRenderer(pfd);
                    pdfPageCount = Math.max(1, renderer.getPageCount());
                    currentPdfPage = Math.max(0, Math.min(pageIndex, pdfPageCount - 1));
                    PdfRenderer.Page page = renderer.openPage(currentPdfPage);
                    Bitmap bmp = Bitmap.createBitmap(
                            Math.max(1, page.getWidth() * 2),
                            Math.max(1, page.getHeight() * 2),
                            Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(Color.WHITE);
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    page.close();
                    renderer.close();
                    pfd.close();
                    mainHandler.post(() -> {
                        imgPdfPreview.setImageBitmap(bmp);
                        txtPageCounter.setText((currentPdfPage + 1) + " / " + pdfPageCount);
                        if (pdfPageCount > 1 && "All".equalsIgnoreCase(pageRangeSpec)) {
                            edtPageFrom.setText("1");
                            edtPageTo.setText(String.valueOf(pdfPageCount));
                        }
                        layoutPdfPager.setVisibility(pdfPageCount > 1 ? View.VISIBLE : View.GONE);
                        txtPrintStatus.setText("PDF · Pages: " + pageRangeSpec + " (" + pdfPageCount + " total)");
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> txtPrintStatus.setText("Preview error: " + e.getMessage()));
            }
        });
    }

    private void reopenSettings() {
        if (settingsDialog != null && settingsDialog.isShowing()) {
            settingsDialog.dismiss();
        }
        showSettingsDialog();
    }

    private void showSettingsDialog() {
        if (settingsDialog != null && settingsDialog.isShowing()) {
            settingsDialog.dismiss();
        }
        float d = getResources().getDisplayMetrics().density;
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding((int) (16 * d), (int) (8 * d), (int) (16 * d), (int) (8 * d));
        sv.addView(list);

        addSettingRow(list, "Printer", printer != null ? printer.getDisplayModel() : "None (System Print)", null);

        // Copies row
        LinearLayout copiesRow = new LinearLayout(this);
        copiesRow.setOrientation(LinearLayout.HORIZONTAL);
        copiesRow.setGravity(Gravity.CENTER_VERTICAL);
        copiesRow.setPadding(0, (int) (10 * d), 0, (int) (10 * d));
        TextView cTitle = new TextView(this);
        cTitle.setText("Copies");
        cTitle.setTextSize(15f);
        cTitle.setTextColor(Color.parseColor("#1A1F2B"));
        cTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        copiesRow.addView(cTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView cVal = new TextView(this);
        cVal.setText(String.valueOf(copies));
        cVal.setTextSize(16f);
        cVal.setGravity(Gravity.CENTER);
        cVal.setPadding((int) (14 * d), 0, (int) (14 * d), 0);

        MaterialButton minus = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        minus.setText("−");
        minus.setMinWidth(0);
        minus.setMinimumWidth((int) (42 * d));
        minus.setOnClickListener(v -> {
            if (copies > 1) copies--;
            cVal.setText(String.valueOf(copies));
        });
        MaterialButton plus = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        plus.setText("+");
        plus.setMinWidth(0);
        plus.setMinimumWidth((int) (42 * d));
        plus.setOnClickListener(v -> {
            if (copies < 99) copies++;
            cVal.setText(String.valueOf(copies));
        });
        copiesRow.addView(minus);
        copiesRow.addView(cVal);
        copiesRow.addView(plus);
        list.addView(copiesRow);
        addDivider(list);

        if (isPdf) {
            addSettingRow(list, "Page Range", pageRangeSpec, v -> {
                EditText edt = new EditText(this);
                edt.setHint("All, or e.g. 1-3, 5");
                edt.setText("All".equalsIgnoreCase(pageRangeSpec) ? "" : pageRangeSpec);
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Page Range (1–" + pdfPageCount + ")")
                        .setView(edt)
                        .setPositiveButton("Apply", (d1, w) -> {
                            String raw = edt.getText().toString().trim();
                            pageRangeSpec = raw.isEmpty() ? "All" : raw;
                            if (edtPageFrom != null && edtPageTo != null && !"All".equalsIgnoreCase(pageRangeSpec)) {
                                List<Integer> sel = PrintHelper.parsePageRange(pageRangeSpec, pdfPageCount);
                                if (!sel.isEmpty()) {
                                    edtPageFrom.setText(String.valueOf(sel.get(0) + 1));
                                    edtPageTo.setText(String.valueOf(sel.get(sel.size() - 1) + 1));
                                }
                            }
                            txtPrintStatus.setText("PDF · Pages: " + pageRangeSpec + " (" + pdfPageCount + " total)");
                            reopenSettings();
                        })
                        .setNegativeButton("All Pages", (d1, w) -> {
                            pageRangeSpec = "All";
                            if (edtPageFrom != null && edtPageTo != null) {
                                edtPageFrom.setText("1");
                                edtPageTo.setText(String.valueOf(pdfPageCount));
                            }
                            txtPrintStatus.setText("PDF · Pages: All (" + pdfPageCount + " total)");
                            reopenSettings();
                        })
                        .show();
            });
        } else {
            int nupIdx = photosPerPage == 4 ? 2 : (photosPerPage == 2 ? 1 : 0);
            addSettingRow(list, "Photos / Page", NUP_LABELS[nupIdx], v ->
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("Photos per Page")
                            .setSingleChoiceItems(NUP_LABELS, nupIdx, (d1, which) -> {
                                photosPerPage = which == 2 ? 4 : (which == 1 ? 2 : 1);
                                updatePaperBadge();
                                refreshPhotoCanvas();
                                d1.dismiss();
                                reopenSettings();
                            }).show());
        }

        addSettingRow(list, "Paper Size", PAPER_LABELS[paper], v ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Paper Size")
                        .setSingleChoiceItems(PAPER_LABELS, paper, (d1, which) -> {
                            paper = which;
                            persistSettings();
                            updatePaperBadge();
                            if (!isPdf) refreshPhotoCanvas();
                            d1.dismiss();
                            reopenSettings();
                        }).show());

        if (!isPdf) {
            addSettingRow(list, "Layout", borderless ? "Borderless" : "Borders", v -> {
                String[] opts = new String[]{"Borders", "Borderless"};
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Layout")
                        .setSingleChoiceItems(opts, borderless ? 1 : 0, (d1, which) -> {
                            borderless = (which == 1);
                            persistSettings();
                            refreshPhotoCanvas();
                            d1.dismiss();
                            reopenSettings();
                        }).show();
            });
        }

        addSettingRow(list, "Print Quality", QUALITY_LABELS[qualityIdx], v ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Print Quality")
                        .setSingleChoiceItems(QUALITY_LABELS, qualityIdx, (d1, which) -> {
                            qualityIdx = which;
                            persistSettings();
                            d1.dismiss();
                            reopenSettings();
                        }).show());

        addSettingRow(list, "Color", grayscale ? "B&W" : "Color", v -> {
            String[] opts = new String[]{"Color", "B&W"};
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Color")
                    .setSingleChoiceItems(opts, grayscale ? 1 : 0, (d1, which) -> {
                        grayscale = (which == 1);
                        persistSettings();
                        updatePaperBadge();
                        if (!isPdf) refreshPhotoCanvas();
                        d1.dismiss();
                        reopenSettings();
                    }).show();
        });

        addSettingRow(list, "2-Sided Printing", DUPLEX_LABELS[duplexIdx], v ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle("2-Sided Printing")
                        .setSingleChoiceItems(DUPLEX_LABELS, duplexIdx, (d1, which) -> {
                            duplexIdx = which;
                            persistSettings();
                            d1.dismiss();
                            reopenSettings();
                        }).show());

        addSettingRow(list, "Media Type", MEDIA_TYPE_LABELS[mediaTypeIdx], v ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Media Type")
                        .setSingleChoiceItems(MEDIA_TYPE_LABELS, mediaTypeIdx, (d1, which) -> {
                            mediaTypeIdx = which;
                            persistSettings();
                            d1.dismiss();
                            reopenSettings();
                        }).show());

        addSettingRow(list, "Paper Source", PAPER_SOURCE_LABELS[paperSourceIdx], v ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Paper Source")
                        .setSingleChoiceItems(PAPER_SOURCE_LABELS, paperSourceIdx, (d1, which) -> {
                            paperSourceIdx = which;
                            persistSettings();
                            d1.dismiss();
                            reopenSettings();
                        }).show());

        if (!isPdf) {
            addSettingRow(list, "Print Date", printDate ? "On" : "Off", v -> {
                printDate = !printDate;
                persistSettings();
                refreshPhotoCanvas();
                reopenSettings();
            });

            addSettingRow(list, "Auto Correct", autoCorrect ? "On" : "Off", v -> {
                autoCorrect = !autoCorrect;
                persistSettings();
                refreshPhotoCanvas();
                reopenSettings();
            });
        }

        addSettingRow(list, "Print Method", useSystemPrint ? "Android Print Service" : "Direct Wi-Fi IPP", v -> {
            String[] opts = new String[]{"Direct Wi-Fi IPP", "Android Print Service"};
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Print Method")
                    .setSingleChoiceItems(opts, useSystemPrint ? 1 : 0, (d1, which) -> {
                        useSystemPrint = (which == 1);
                        persistSettings();
                        d1.dismiss();
                        reopenSettings();
                    }).show();
        });

        settingsDialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Print Settings")
                .setView(sv)
                .setPositiveButton("DONE", null)
                .show();
    }

    private void addSettingRow(LinearLayout parent, String title, String value, View.OnClickListener click) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, (int) (13 * d), 0, (int) (13 * d));
        if (click != null) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(click);
        }

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(15f);
        t.setTextColor(Color.parseColor("#1A1F2B"));
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setText(value + (click != null ? "  ›" : ""));
        v.setTextSize(14f);
        v.setTextColor(Color.parseColor("#5F6B7A"));
        row.addView(v);

        parent.addView(row);
        addDivider(parent);
    }

    private void addDivider(LinearLayout parent) {
        View line = new View(this);
        line.setBackgroundColor(Color.parseColor("#E2E7EF"));
        parent.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
    }

    private String resolveActivePageRange(int totalPages) {
        if (!isPdf || totalPages <= 1) return "All";
        if (edtPageFrom != null && edtPageTo != null && layoutPdfPager.getVisibility() == View.VISIBLE) {
            try {
                String fs = edtPageFrom.getText().toString().trim();
                String ts = edtPageTo.getText().toString().trim();
                if (!fs.isEmpty() && !ts.isEmpty()) {
                    int f = Math.max(1, Math.min(totalPages, Integer.parseInt(fs)));
                    int t = Math.max(1, Math.min(totalPages, Integer.parseInt(ts)));
                    if (f > t) { int tmp = f; f = t; t = tmp; }
                    if (f == 1 && t == totalPages) return "All";
                    return f + "-" + t;
                }
            } catch (Exception ignored) {}
        }
        return pageRangeSpec;
    }

    private byte[] preparePdfBytes() throws Exception {
        if (isPdf) {
            byte[] raw = PrintHelper.readUriBytes(this, fileUri);
            int total = Math.max(1, PrintHelper.getPdfPageCount(this, raw));
            String range = resolveActivePageRange(total);
            if ("All".equalsIgnoreCase(range)) return raw;
            List<Integer> selected = PrintHelper.parsePageRange(range, total);
            return PrintHelper.extractPdfPages(this, raw, selected);
        } else {
            Bitmap bmp = printCanvas.getBitmap() != null ? printCanvas.getBitmap() : PrintHelper.decodeBitmap(this, fileUri, 3000);
            int[] sz = printCanvas.getPageSizePts();
            RectF rect = printCanvas.getPhotoRectOnPdfPage(sz[0], sz[1]);
            return PrintHelper.renderBitmapToPdfPlaced(bmp, sz[0], sz[1], rect, borderless, grayscale);
        }
    }

    private void executePrint() {
        if (useSystemPrint || printer == null) {
            btnPrint.setEnabled(false);
            txtPrintStatus.setText("Preparing print dialog...");
            executor.execute(() -> {
                try {
                    byte[] pdfBytes = preparePdfBytes();
                    mainHandler.post(() -> {
                        btnPrint.setEnabled(true);
                        txtPrintStatus.setText("Ready to print");
                        PrintHelper.printViaAndroidManager(this, "My Epson Print", pdfBytes, paper, copies);
                    });
                } catch (Exception e) {
                    mainHandler.post(() -> {
                        btnPrint.setEnabled(true);
                        txtPrintStatus.setText("Error: " + e.getMessage());
                    });
                }
            });
            return;
        }

        btnPrint.setEnabled(false);
        txtPrintStatus.setText("Sending to " + printer.getDisplayModel() + "...");

        IppClient.PrintOptions opts = new IppClient.PrintOptions();
        opts.jobName = isPdf ? "PDF Document" : "Photo Print";
        opts.copies = copies;
        opts.media = PrintHelper.getIppMediaKeyword(paper);
        opts.colorMode = grayscale ? "monochrome" : "color";
        opts.sides = duplexIdx == 1 ? "two-sided-long-edge"
                : (duplexIdx == 2 ? "two-sided-short-edge" : "one-sided");
        opts.quality = qualityIdx == 0 ? 3 : (qualityIdx == 2 ? 5 : 4);
        opts.mediaType = MEDIA_TYPE_IPP[mediaTypeIdx];
        opts.mediaSource = PAPER_SOURCE_IPP[paperSourceIdx];

        executor.execute(() -> {
            try {
                IppClient.PrintResult res;
                if (!isPdf) {
                    Bitmap bmp = printCanvas.getBitmap() != null ? printCanvas.getBitmap() : PrintHelper.decodeBitmap(this, fileUri, 3000);
                    int[] sz = printCanvas.getPageSizePts();
                    RectF rect = printCanvas.getPhotoRectOnPdfPage(sz[0], sz[1]);
                    byte[] jpegBytes = PrintHelper.renderBitmapToJpegPlaced(bmp, sz[0], sz[1], rect, borderless, grayscale);
                    opts.documentFormat = "image/jpeg";
                    res = IppClient.printJob(printer, jpegBytes, opts);
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED) {
                        byte[] pdfBytes = PrintHelper.renderBitmapToPdfPlaced(bmp, sz[0], sz[1], rect, borderless, grayscale);
                        opts.documentFormat = "application/pdf";
                        res = IppClient.printJob(printer, pdfBytes, opts);
                    }
                } else {
                    byte[] pdfBytes = PrintHelper.readUriBytes(this, fileUri);
                    int total = Math.max(1, PrintHelper.getPdfPageCount(this, pdfBytes));
                    String activeRange = resolveActivePageRange(total);
                    List<Integer> selectedPages = PrintHelper.parsePageRange(activeRange, total);
                    byte[] jobPdf = "All".equalsIgnoreCase(activeRange)
                            ? pdfBytes
                            : PrintHelper.extractPdfPages(this, pdfBytes, selectedPages);

                    opts.documentFormat = "application/pdf";
                    res = IppClient.printJob(printer, jobPdf, opts);
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED) {
                        opts.documentFormat = "image/jpeg";
                        opts.sides = "one-sided";
                        int totalSel = selectedPages.size();
                        for (int i = 0; i < totalSel; i++) {
                            int pageIdx = selectedPages.get(i);
                            final int num = i + 1;
                            final int dispPage = pageIdx + 1;
                            mainHandler.post(() ->
                                    txtPrintStatus.setText("Sending page " + dispPage + " (" + num + "/" + totalSel + ")..."));
                            byte[] jpegPage = PrintHelper.renderPdfBytesToJpeg(this, pdfBytes, pageIdx);
                            opts.jobName = "PDF Page " + dispPage;
                            res = IppClient.printJob(printer, jpegPage, opts);
                            if (!res.ok) break;
                        }
                    }
                }
                if (res.ok) {
                    LocalPrefs.savePrinter(this, printer);
                }
                final IppClient.PrintResult finalRes = res;
                mainHandler.post(() -> {
                    btnPrint.setEnabled(true);
                    if (finalRes.ok) {
                        txtPrintStatus.setText("✓ " + finalRes.message);
                        Toast.makeText(this, "Print job sent!", Toast.LENGTH_SHORT).show();
                    } else {
                        txtPrintStatus.setText("✗ " + finalRes.message);
                        new MaterialAlertDialogBuilder(this)
                                .setTitle("Direct Wi-Fi Print Failed")
                                .setMessage(finalRes.message + "\n\nWould you like to print using Android's Print Service instead?")
                                .setPositiveButton("Use System Print", (d, w) -> {
                                    useSystemPrint = true;
                                    executePrint();
                                })
                                .setNegativeButton("Close", null)
                                .show();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnPrint.setEnabled(true);
                    txtPrintStatus.setText("✗ Error: " + e.getMessage());
                });
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
