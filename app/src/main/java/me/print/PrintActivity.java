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
import android.text.InputType;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import me.print.ui.AppDialog;
import java.io.File;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import me.print.model.PhotoItem;
import me.print.model.PrinterAlertMapper;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LocalPrefs;
import me.print.net.PrinterWifiHelper;
import me.print.print.OfficeConverter;
import me.print.print.PdfPasswordHelper;
import me.print.print.PrintHelper;
import me.print.print.PrintProgressMath;
import me.print.ui.PrintCanvasView;

public class PrintActivity extends AppCompatActivity {
    private Uri fileUri;
    private File tempUnlockedPdf;
    private File tempOfficePdf;
    private boolean isPdf = false;
    private boolean isOfficeDoc = false;
    private String incomingMime = "";
    private PrinterInfo printer;
    private android.app.Dialog activeProgressDlg;
    private android.app.Dialog activePasswordDlg;
    private Bitmap loadedBitmap;
    // Memory-safe: store lightweight PhotoItem metadata + small thumbnails instead of full-res Bitmaps
    private final ArrayList<PhotoItem> photoItems = new ArrayList<>();
    private final List<Bitmap> thumbCache = new ArrayList<>();
    private final List<Uri> extraPhotoUris = new ArrayList<>();
    private int activePhotoIdx = 0;
    private int photosPerPage = 1; // 1 = separate page per photo (default!)
    private boolean hasRestoredCanvasPlacement = false;
    private float restoredCx = 0.5f, restoredCy = 0.5f, restoredWf = 0.9f;

    private int pdfPageCount = 1;
    private int currentPdfPage = 0;
    private int pageFrom = 1;
    private int pageTo = 1;
    private String pageRangeSpec = "";
    private boolean rangeInitialized = false;
    private int copies = 1;
    private float pdfZoomScale = 1f;
    private float pdfPanX = 0f, pdfPanY = 0f;
    private android.view.ScaleGestureDetector pdfScaleDetector;
    private boolean pendingAutoPrint = false;
    private LocalPrefs.PrintSettings settings;

    private PrintCanvasView printCanvas;
    private ImageView imgPdfPreview;
    private View layoutFilmstripBar, btnPrevPage, btnNextPage;
    private LinearLayout layoutThumbnails;
    private TextView txtScreenTitle, txtPaperBadge, txtPrintStatus, txtThumbCount;
    private TextView btnClear, btnRotatePhoto, btnPhotoLeft, btnPhotoRight, btnPhotoCopies;
    private Button btnPrint;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService cancelExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private static final String[] PAPER_LABELS = new String[]{
            "A4 210 x 297 mm", "Letter 8.5 x 11 in", "4 x 6 in Photo"
    };
    private static final String[] MEDIA_TYPE_IPP = new String[]{"stationery", "photographic-glossy", "stationery-coated"};
    private static final String[] PAPER_SOURCE_IPP = new String[]{"auto", "main", "rear"};

    private final ActivityResultLauncher<String[]> addPhotoPicker =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
                if (uris != null && !uris.isEmpty()) addExtraPhotos(uris);
            });

    private final ActivityResultLauncher<Intent> settingsLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK) return;
                String oldMedia = settings != null ? settings.mediaKeyword : "";
                int oldPaper = settings != null ? settings.paper : 0;
                boolean oldBorderless = settings != null && settings.borderless;
                printer = LocalPrefs.loadPrinter(this);
                String pKey = printer != null ? printer.getUniqueKey() : "";
                settings = LocalPrefs.loadPrintSettings(this, pKey);
                me.print.model.PrinterCapabilities caps = LocalPrefs.loadCapabilities(this, pKey);
                caps.clamp(settings);
                if (result.getData() != null) {
                    copies = result.getData().getIntExtra(PrintSettingsActivity.EXTRA_COPIES, copies);
                    photosPerPage = result.getData().getIntExtra(PrintSettingsActivity.EXTRA_NUP, photosPerPage);
                    pageFrom = result.getData().getIntExtra(PrintSettingsActivity.EXTRA_PAGE_FROM, pageFrom);
                    pageTo = result.getData().getIntExtra(PrintSettingsActivity.EXTRA_PAGE_TO, pageTo);
                    String rSpec = result.getData().getStringExtra(PrintSettingsActivity.EXTRA_PAGE_RANGE);
                    pageRangeSpec = rSpec == null ? "" : rSpec.trim();
                }
                updatePaperBadge();
                if (!isPdf) {
                    boolean layoutChanged = !java.util.Objects.equals(oldMedia, settings.mediaKeyword)
                            || oldPaper != settings.paper
                            || oldBorderless != settings.borderless;
                    if (!layoutChanged && printCanvas != null) {
                        hasRestoredCanvasPlacement = true;
                        restoredCx = printCanvas.getCenterXNorm();
                        restoredCy = printCanvas.getCenterYNorm();
                        restoredWf = printCanvas.getWidthFrac();
                    }
                    refreshPhotoCanvas();
                } else {
                    applyPdfGrayscaleFilter();
                    int minIdx = Math.max(0, pageFrom - 1);
                    int maxIdx = Math.max(minIdx, Math.min(pdfPageCount - 1, pageTo - 1));
                    if (currentPdfPage < minIdx || currentPdfPage > maxIdx) {
                        currentPdfPage = minIdx;
                        renderPdfPreviewPage(currentPdfPage);
                    }
                    String rng = (!pageRangeSpec.isEmpty() && !"All".equalsIgnoreCase(pageRangeSpec))
                            ? ("Pages " + pageRangeSpec)
                            : ((pageFrom == 1 && pageTo == pdfPageCount) ? "" : ("Pages " + pageFrom + "–" + pageTo));
                    setStatusText(rng);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_print);

        settings = LocalPrefs.loadPrintSettings(this);

        txtScreenTitle = findViewById(R.id.txtScreenTitle);
        printCanvas = findViewById(R.id.printCanvas);
        imgPdfPreview = findViewById(R.id.imgPdfPreview);
        layoutFilmstripBar = findViewById(R.id.layoutFilmstripBar);
        btnPrevPage = findViewById(R.id.btnPrevPage);
        btnNextPage = findViewById(R.id.btnNextPage);
        layoutThumbnails = findViewById(R.id.layoutThumbnails);
        txtPaperBadge = findViewById(R.id.txtPaperBadge);
        txtPrintStatus = findViewById(R.id.txtPrintStatus);
        txtThumbCount = findViewById(R.id.txtThumbCount);
        btnClear = findViewById(R.id.btnClear);
        btnRotatePhoto = findViewById(R.id.btnRotatePhoto);
        btnPhotoLeft = findViewById(R.id.btnPhotoLeft);
        btnPhotoRight = findViewById(R.id.btnPhotoRight);
        btnPhotoCopies = findViewById(R.id.btnPhotoCopies);
        btnPrint = findViewById(R.id.btnPrint);

        resolveIntent(getIntent());
        copies = Math.max(1, getIntent().getIntExtra("copies", copies));
        // Reload per-printer settings and clamp against cached capabilities now that printer is resolved
        String resolvedKey = printer != null ? printer.getUniqueKey() : "";
        settings = LocalPrefs.loadPrintSettings(this, resolvedKey);
        LocalPrefs.loadCapabilities(this, resolvedKey).clamp(settings);
        txtScreenTitle.setText(isPdf ? "Print Documents" : "Print Photos");

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnPrintSettings).setOnClickListener(v -> openSettingsScreen());
        txtPaperBadge.setOnClickListener(v -> openSettingsScreen());

        findViewById(R.id.btnAddPhoto).setOnClickListener(v ->
                addPhotoPicker.launch(new String[]{"image/*"}));

        btnClear.setOnClickListener(v -> {
            if (isPdf) {
                finish();
                return;
            }
            if (photoItems.size() > 1) {
                photoItems.remove(activePhotoIdx);
                if (activePhotoIdx < thumbCache.size()) {
                    Bitmap t = thumbCache.remove(activePhotoIdx);
                    if (t != null && !t.isRecycled()) t.recycle();
                }
                if (activePhotoIdx >= photoItems.size()) activePhotoIdx = photoItems.size() - 1;
                updatePaperBadge();
                refreshPhotoCanvas();
                renderFilmstrip();
            } else {
                finish();
            }
        });

        btnRotatePhoto.setOnClickListener(v -> {
            if (photoItems.isEmpty() || printCanvas == null) return;
            int idx = Math.max(0, Math.min(activePhotoIdx, photoItems.size() - 1));
            boolean nextLandscape = !printCanvas.isLandscapePage();
            photoItems.get(idx).landscapePage = nextLandscape;
            printCanvas.setLandscapePage(nextLandscape);
            if (settings.borderless) {
                printCanvas.fillPage();
            } else {
                printCanvas.resetPlacement();
            }
            saveCurrentCanvasTransform();
            renderFilmstrip();
        });

        btnPhotoLeft.setOnClickListener(v -> moveActivePhoto(-1));
        btnPhotoRight.setOnClickListener(v -> moveActivePhoto(1));
        btnPhotoCopies.setOnClickListener(v -> showPhotoCopiesDialog());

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

        me.print.ui.UiTooltips.set(findViewById(R.id.btnBack), "Back");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnPrintSettings), "Print settings & printer selection");
        me.print.ui.UiTooltips.set(btnPrevPage, "Previous page");
        me.print.ui.UiTooltips.set(btnNextPage, "Next page");
        me.print.ui.UiTooltips.set(btnPhotoLeft, "Move photo left");
        me.print.ui.UiTooltips.set(btnPhotoRight, "Move photo right");
        me.print.ui.UiTooltips.set(btnPhotoCopies, "Copies for this photo");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnAddPhoto), "Add more photos");
        me.print.ui.UiTooltips.set(btnClear, "Clear current selection");
        me.print.ui.UiTooltips.set(btnRotatePhoto, "Rotate paper (Portrait / Landscape)");
        me.print.ui.UiTooltips.set(btnPrint, "Send job to selected printer");

        if (isPdf) {
            printCanvas.setVisibility(View.GONE);
            imgPdfPreview.setVisibility(View.VISIBLE);
            setupPdfZoomGestures();
            layoutFilmstripBar.setVisibility(View.GONE);
            btnClear.setVisibility(View.GONE);
            btnRotatePhoto.setVisibility(View.GONE);
            txtPrintStatus.setVisibility(View.GONE);
            txtThumbCount.setVisibility(View.VISIBLE);
        }
        if (savedInstanceState != null) {
            currentPdfPage = savedInstanceState.getInt("state_pdf_page", currentPdfPage);
            pageFrom = savedInstanceState.getInt("state_page_from", pageFrom);
            pageTo = savedInstanceState.getInt("state_page_to", pageTo);
            rangeInitialized = savedInstanceState.getBoolean("state_range_init", rangeInitialized);
            copies = savedInstanceState.getInt("state_copies", copies);
            activePhotoIdx = savedInstanceState.getInt("state_active_photo", 0);
            photosPerPage = savedInstanceState.getInt("state_nup", photosPerPage);
            ArrayList<String> savedUris = savedInstanceState.getStringArrayList("state_photo_uris");
            ArrayList<Integer> savedRots = savedInstanceState.getIntegerArrayList("state_photo_rots");
            ArrayList<Integer> savedCopies = savedInstanceState.getIntegerArrayList("state_photo_copies");
            boolean[] savedLandscapes = savedInstanceState.getBooleanArray("state_photo_landscapes");
            if (savedUris != null && !savedUris.isEmpty()) {
                extraPhotoUris.clear();
                photoItems.clear();
                for (int i = 0; i < savedUris.size(); i++) {
                    extraPhotoUris.add(Uri.parse(savedUris.get(i)));
                    int rot = (savedRots != null && i < savedRots.size()) ? savedRots.get(i) : 0;
                    int cp = (savedCopies != null && i < savedCopies.size()) ? savedCopies.get(i) : 1;
                    PhotoItem pi = new PhotoItem(savedUris.get(i), rot, cp);
                    if (savedLandscapes != null && i < savedLandscapes.length) {
                        pi.landscapePage = savedLandscapes[i];
                    }
                    photoItems.add(pi);
                }
            }
            if (savedInstanceState.containsKey("state_cx")) {
                hasRestoredCanvasPlacement = true;
                restoredCx = savedInstanceState.getFloat("state_cx", 0.5f);
                restoredCy = savedInstanceState.getFloat("state_cy", 0.5f);
                restoredWf = savedInstanceState.getFloat("state_wf", 0.9f);
            }
            String unlockedPath = savedInstanceState.getString("state_unlocked_pdf_path", null);
            if (unlockedPath != null) {
                File restored = new File(unlockedPath);
                if (restored.exists()) {
                    tempUnlockedPdf = restored;
                    fileUri = Uri.fromFile(restored);
                }
            }
            String officePath = savedInstanceState.getString("state_office_pdf_path", null);
            if (officePath != null) {
                File restored = new File(officePath);
                if (restored.exists()) {
                    tempOfficePdf = restored;
                    fileUri = Uri.fromFile(restored);
                }
            }
        }
        updatePaperBadge();
        loadPreview();
    }

    private void openSettingsScreen() {
        Intent i = new Intent(this, PrintSettingsActivity.class);
        i.putExtra(PrintSettingsActivity.EXTRA_COPIES, copies);
        i.putExtra(PrintSettingsActivity.EXTRA_NUP, photosPerPage);
        i.putExtra(PrintSettingsActivity.EXTRA_IS_PDF, isPdf);
        i.putExtra(PrintSettingsActivity.EXTRA_PAGE_COUNT, pdfPageCount);
        i.putExtra(PrintSettingsActivity.EXTRA_PAGE_FROM, pageFrom);
        i.putExtra(PrintSettingsActivity.EXTRA_PAGE_TO, pageTo);
        i.putExtra(PrintSettingsActivity.EXTRA_PAGE_RANGE, pageRangeSpec);
        settingsLauncher.launch(i);
    }

    private void resolveIntent(Intent intent) {
        if (intent == null) return;
        printer = (PrinterInfo) intent.getSerializableExtra("printer");
        if (printer == null) printer = LocalPrefs.loadPrinter(this);

        String action = intent.getAction();
        extraPhotoUris.clear();

        if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null && !uris.isEmpty()) {
                fileUri = uris.get(0);
                extraPhotoUris.addAll(uris);
                isPdf = false;
            }
        } else if (Intent.ACTION_SEND.equals(action)) {
            fileUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            incomingMime = intent.getType() == null ? "" : intent.getType();
            isOfficeDoc = isOfficeMimeOrUri(incomingMime, fileUri);
            isPdf = isOfficeDoc || isPdfMimeOrUri(incomingMime, fileUri);
        } else {
            // ACTION_VIEW ("Open with") or internal launch
            fileUri = intent.getData();
            incomingMime = intent.getType() == null ? "" : intent.getType();
            isOfficeDoc = isOfficeMimeOrUri(incomingMime, fileUri);
            isPdf = isOfficeDoc || intent.getBooleanExtra("isPdf", false) || isPdfMimeOrUri(incomingMime, fileUri);
        }
    }

    private boolean isOfficeMimeOrUri(String mime, Uri uri) {
        String s = uri == null ? "" : uri.toString();
        String resolved = mime;
        if ((resolved == null || resolved.isEmpty()) && uri != null) {
            try { resolved = getContentResolver().getType(uri); } catch (Exception ignored) {}
        }
        return OfficeConverter.isOfficeMimeOrName(resolved, s);
    }

    private boolean isPdfMimeOrUri(String mime, Uri uri) {
        if (mime != null && mime.toLowerCase().contains("pdf")) return true;
        if (uri != null) {
            try {
                String resolved = getContentResolver().getType(uri);
                if (resolved != null && resolved.toLowerCase().contains("pdf")) return true;
            } catch (Exception ignored) {}
            String s = uri.toString().toLowerCase();
            if (s.endsWith(".pdf")) return true;
        }
        return false;
    }

    private void updatePaperBadge() {
        me.print.print.PaperSizeMapper.PaperOption opt =
                me.print.print.PaperSizeMapper.resolveOption(settings.mediaKeyword, settings.paper);
        txtPaperBadge.setText(opt.label);
    }

    private Bitmap makeThumb(Bitmap src) {
        if (src == null) return null;
        int target = 160;
        float sc = Math.min((float) target / src.getWidth(), (float) target / src.getHeight());
        int w = Math.max(1, Math.round(src.getWidth() * sc));
        int h = Math.max(1, Math.round(src.getHeight() * sc));
        return Bitmap.createScaledBitmap(src, w, h, true);
    }

    private Bitmap decodePhotoAt(int idx, int maxDim) throws Exception {
        PhotoItem item = photoItems.get(idx);
        Uri u = Uri.parse(item.uriString);
        Bitmap b = PrintHelper.decodeBitmap(this, u, maxDim);
        int deg = item.rotationDeg;
        if (deg != 0 && b != null) {
            Matrix m = new Matrix();
            m.postRotate(deg);
            Bitmap rot = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            if (rot != b) b.recycle();
            return rot;
        }
        return b;
    }

    private void saveCurrentCanvasTransform() {
        if (isPdf || printCanvas == null || photoItems.isEmpty()) return;
        int idx = Math.max(0, Math.min(activePhotoIdx, photoItems.size() - 1));
        PhotoItem cur = photoItems.get(idx);
        cur.centerXNorm = printCanvas.getCenterXNorm();
        cur.centerYNorm = printCanvas.getCenterYNorm();
        cur.widthFrac = printCanvas.getWidthFrac();
    }

    private void moveActivePhoto(int delta) {
        if (photoItems.size() <= 1) return;
        saveCurrentCanvasTransform();
        int next = PhotoItem.move(photoItems, activePhotoIdx, delta);
        if (next == activePhotoIdx) return;
        if (activePhotoIdx < thumbCache.size() && next < thumbCache.size()) {
            java.util.Collections.swap(thumbCache, activePhotoIdx, next);
        }
        activePhotoIdx = next;
        renderFilmstrip();
    }

    private void showPhotoCopiesDialog() {
        if (photoItems.isEmpty()) return;
        int idx = Math.max(0, Math.min(activePhotoIdx, photoItems.size() - 1));
        final PhotoItem item = photoItems.get(idx);
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(item.copies));
        input.selectAll();
        AppDialog.customView(
                this,
                "Copies for Photo " + (idx + 1),
                "Enter copies (1–99) for this photo.",
                input,
                true,
                "Cancel",
                null,
                "Set",
                () -> {
                    try {
                        int val = Integer.parseInt(input.getText().toString().trim());
                        item.setCopies(val);
                    } catch (Exception ignored) {}
                    renderFilmstrip();
                });
    }

    private static int[] pageSizeForItem(int[] baseSz, PhotoItem item) {
        int a = baseSz[0];
        int b = baseSz[1];
        int shortSide = Math.min(a, b);
        int longSide = Math.max(a, b);
        if (item != null && item.landscapePage) {
            return new int[]{longSide, shortSide};
        }
        return new int[]{shortSide, longSide};
    }

    private RectF computeItemRectOnPage(PhotoItem item, int bmpW, int bmpH,
                                        int pageW, int pageH, boolean borderless) {
        if (bmpW <= 0 || bmpH <= 0) return new RectF(0, 0, pageW, pageH);
        // If item was never custom-placed, fit cleanly inside margins (or bleed edge if borderless)
        if (item == null || (Math.abs(item.centerXNorm - 0.5f) < 0.001f
                && Math.abs(item.centerYNorm - 0.5f) < 0.001f
                && Math.abs(item.widthFrac - 0.9f) < 0.001f)) {
            float margin = borderless ? 0f : 24f;
            float availW = pageW - margin * 2f;
            float availH = pageH - margin * 2f;
            float sc = borderless
                    ? Math.max(availW / bmpW, availH / bmpH)
                    : Math.min(availW / bmpW, availH / bmpH);
            float dw = bmpW * sc;
            float dh = bmpH * sc;
            return new RectF((pageW - dw) / 2f, (pageH - dh) / 2f,
                    (pageW + dw) / 2f, (pageH + dh) / 2f);
        }
        float drawW = item.widthFrac * pageW;
        float drawH = drawW * ((float) bmpH / bmpW);
        float cx = item.centerXNorm * pageW;
        float cy = item.centerYNorm * pageH;
        return new RectF(cx - drawW / 2f, cy - drawH / 2f, cx + drawW / 2f, cy + drawH / 2f);
    }

    private void addExtraPhotos(List<Uri> uris) {
        saveCurrentCanvasTransform();
        final List<Uri> safeUris = new ArrayList<>();
        for (Uri u : uris) {
            if (u != null) safeUris.add(u);
        }
        if (safeUris.isEmpty()) return;
        executor.execute(() -> {
            List<PhotoItem> newItems = new ArrayList<>();
            List<Bitmap> newThumbs = new ArrayList<>();
            String lastErr = null;
            for (Uri uri : safeUris) {
                try {
                    try {
                        getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {}
                    Bitmap thumb = PrintHelper.decodeBitmap(this, uri, 200);
                    newItems.add(new PhotoItem(uri.toString(), 0, 1));
                    newThumbs.add(thumb);
                } catch (Exception e) {
                    lastErr = e.getMessage();
                }
            }
            final String err = lastErr;
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    for (Bitmap b : newThumbs) if (b != null && !b.isRecycled()) b.recycle();
                    return;
                }
                if (!newItems.isEmpty()) {
                    photoItems.addAll(newItems);
                    thumbCache.addAll(newThumbs);
                    activePhotoIdx = photoItems.size() - 1;
                    PhotoItem target = photoItems.get(activePhotoIdx);
                    hasRestoredCanvasPlacement = true;
                    restoredCx = target.centerXNorm;
                    restoredCy = target.centerYNorm;
                    restoredWf = target.widthFrac;
                    updatePaperBadge();
                    refreshPhotoCanvas();
                    renderFilmstrip();
                } else if (err != null) {
                    Toast.makeText(this, "Could not load photo: " + err, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void renderFilmstrip() {
        layoutThumbnails.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        int w = (int) (96 * d);
        int side = (int) (3 * d);
        int gap = (int) (8 * d);
        for (int i = 0; i < photoItems.size(); i++) {
            final int idx = i;
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Bitmap thumb = (i < thumbCache.size()) ? thumbCache.get(i) : null;
            if (thumb != null) iv.setImageBitmap(thumb);
            // Flush top/bottom inside the dark filmstrip with subtle blue side border on active photo (matching iPrint)
            boolean isActive = (i == activePhotoIdx);
            iv.setPadding(isActive ? side : 0, 0, isActive ? side : 0, 0);
            iv.setBackgroundColor(isActive ? Color.parseColor("#5A76D6") : Color.TRANSPARENT);
            iv.setOnClickListener(v -> {
                if (activePhotoIdx == idx) return;
                saveCurrentCanvasTransform();
                activePhotoIdx = idx;
                PhotoItem target = photoItems.get(idx);
                hasRestoredCanvasPlacement = true;
                restoredCx = target.centerXNorm;
                restoredCy = target.centerYNorm;
                restoredWf = target.widthFrac;
                refreshPhotoCanvas();
                renderFilmstrip();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    w, LinearLayout.LayoutParams.MATCH_PARENT);
            lp.setMargins(0, 0, gap, 0);
            iv.setLayoutParams(lp);
            layoutThumbnails.addView(iv);
        }
        boolean multi = photoItems.size() > 1;
        btnPhotoLeft.setVisibility(multi ? View.VISIBLE : View.GONE);
        btnPhotoRight.setVisibility(multi ? View.VISIBLE : View.GONE);
        int curCopies = photoItems.isEmpty() ? 1
                : photoItems.get(Math.max(0, Math.min(activePhotoIdx, photoItems.size() - 1))).copies;
        btnPhotoCopies.setVisibility((multi || curCopies > 1) ? View.VISIBLE : View.GONE);
        btnPhotoCopies.setText(curCopies + "x");
        txtThumbCount.setText((activePhotoIdx + 1) + "/" + Math.max(1, photoItems.size()));
    }

    private void refreshPhotoCanvas() {
        if (photoItems.isEmpty()) return;
        activePhotoIdx = Math.max(0, Math.min(activePhotoIdx, photoItems.size() - 1));
        final int targetIdx = activePhotoIdx;
        final int curNup = photosPerPage;
        final boolean restorePlacement = hasRestoredCanvasPlacement;
        final float rCx = restoredCx, rCy = restoredCy, rWf = restoredWf;
        hasRestoredCanvasPlacement = false;

        me.print.print.PaperSizeMapper.PaperOption pOpt =
                me.print.print.PaperSizeMapper.resolveOption(settings.mediaKeyword, settings.paper);
        printCanvas.setPaper(settings.paper);
        printCanvas.setCustomPageSizePts(pOpt.widthPts, pOpt.heightPts);
        printCanvas.setLandscapePage(photoItems.get(targetIdx).landscapePage);
        printCanvas.setBorderless(settings.borderless);
        printCanvas.setGrayscale(settings.grayscale);

        executor.execute(() -> {
            try {
                final Bitmap rendered;
                if (curNup == 1 || photoItems.size() == 1) {
                    Bitmap full = decodePhotoAt(targetIdx, 1800);
                    String exifDate = settings.printDate
                            ? PrintHelper.readExifDateLabel(this, Uri.parse(photoItems.get(targetIdx).uriString))
                            : null;
                    rendered = PrintHelper.applyPhotoEffects(
                            full, settings.autoCorrect, settings.sharpness, settings.printDate, exifDate);
                } else {
                    int end = Math.min(curNup, photoItems.size());
                    List<Bitmap> chunk = new ArrayList<>();
                    for (int i = 0; i < end; i++) {
                        chunk.add(decodePhotoAt(i, 900));
                    }
                    int[] sz = printCanvas.getPageSizePts();
                    Bitmap sheet = PrintHelper.renderNupSheet(
                            chunk, curNup, sz[0], sz[1], settings.borderless, settings.grayscale);
                    for (Bitmap cb : chunk) {
                        if (cb != null && !cb.isRecycled()) cb.recycle();
                    }
                    rendered = PrintHelper.applyPhotoEffects(
                            sheet, settings.autoCorrect, settings.sharpness, settings.printDate);
                }
                mainHandler.post(() -> {
                    if (isFinishing()) return;
                    loadedBitmap = rendered;
                    if (restorePlacement) {
                        printCanvas.setBitmap(loadedBitmap, false);
                        printCanvas.setPlacement(rCx, rCy, rWf);
                    } else {
                        printCanvas.setBitmap(loadedBitmap, true);
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> txtPrintStatus.setText("Preview error: " + e.getMessage()));
            }
        });
    }

    private void loadPreview() {
        if (fileUri == null) {
            txtPrintStatus.setText("No file selected.");
            btnPrint.setEnabled(false);
            return;
        }
        if (isOfficeDoc && tempOfficePdf == null) {
            txtPrintStatus.setVisibility(View.VISIBLE);
            txtPrintStatus.setText("Converting Office document locally...");
            final Uri sourceUri = fileUri;
            final String mime = incomingMime;
            executor.execute(() -> {
                try {
                    File pdfFile = OfficeConverter.convertToTempPdf(this, sourceUri, mime);
                    tempOfficePdf = pdfFile;
                    fileUri = Uri.fromFile(pdfFile);
                    mainHandler.post(() -> {
                        if (isFinishing()) return;
                        txtPrintStatus.setText("Converted locally to PDF");
                        renderPdfPreviewPage(0);
                    });
                } catch (Exception e) {
                    mainHandler.post(() -> {
                        if (isFinishing()) return;
                        btnPrint.setEnabled(false);
                        new AppDialog.Builder(this)
                                .setTitle("Cannot Convert Document")
                                .setMessage(e.getMessage() != null
                                        ? e.getMessage()
                                        : "This Office document format cannot be converted locally.")
                                .setPositiveButton("Open in Another App", () -> {
                                    try {
                                        Intent view = new Intent(Intent.ACTION_VIEW);
                                        view.setDataAndType(sourceUri, mime.isEmpty() ? "*/*" : mime);
                                        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                        startActivity(Intent.createChooser(view, "Open document"));
                                    } catch (Exception ex) {
                                        Toast.makeText(this, "No app available to open this file", Toast.LENGTH_SHORT).show();
                                    }
                                    finish();
                                })
                                .setNegativeButton("Close", this::finish)
                                .show();
                    });
                }
            });
            return;
        }
        if (isPdf) {
            renderPdfPreviewPage(currentPdfPage);
        } else {
            executor.execute(() -> {
                try {
                    boolean keepItems = !photoItems.isEmpty()
                            && photoItems.size() == (!extraPhotoUris.isEmpty() ? extraPhotoUris.size() : 1);
                    for (Bitmap t : thumbCache) {
                        if (t != null && !t.isRecycled()) t.recycle();
                    }
                    thumbCache.clear();
                    if (!keepItems) photoItems.clear();

                    List<Uri> sourceUris = !extraPhotoUris.isEmpty()
                            ? extraPhotoUris : java.util.Collections.singletonList(fileUri);
                    for (int i = 0; i < sourceUris.size(); i++) {
                        Uri u = sourceUris.get(i);
                        if (!keepItems) photoItems.add(new PhotoItem(u.toString(), 0, 1));
                        Bitmap thumb = PrintHelper.decodeBitmap(this, u, 200);
                        int deg = photoItems.get(i).rotationDeg;
                        if (deg != 0 && thumb != null) {
                            Matrix m = new Matrix();
                            m.postRotate(deg);
                            Bitmap rot = Bitmap.createBitmap(thumb, 0, 0, thumb.getWidth(), thumb.getHeight(), m, true);
                            if (rot != thumb) thumb.recycle();
                            thumb = rot;
                        }
                        thumbCache.add(thumb);
                    }
                    activePhotoIdx = Math.max(0, Math.min(activePhotoIdx, photoItems.size() - 1));
                    mainHandler.post(() -> {
                        refreshPhotoCanvas();
                        renderFilmstrip();
                    });
                } catch (Exception e) {
                    mainHandler.post(() -> txtPrintStatus.setText("Preview error: " + e.getMessage()));
                }
            });
        }
    }

    private void applyPdfGrayscaleFilter() {
        if (imgPdfPreview == null) return;
        if (settings != null && settings.grayscale) {
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
            cm.setSaturation(0f);
            imgPdfPreview.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        } else {
            imgPdfPreview.setColorFilter(null);
        }
    }

    private void setupPdfZoomGestures() {
        pdfScaleDetector = new android.view.ScaleGestureDetector(this,
                new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(android.view.ScaleGestureDetector detector) {
                        pdfZoomScale = Math.max(1f, Math.min(4f, pdfZoomScale * detector.getScaleFactor()));
                        imgPdfPreview.setScaleX(pdfZoomScale);
                        imgPdfPreview.setScaleY(pdfZoomScale);
                        if (pdfZoomScale <= 1.01f) {
                            pdfPanX = 0f;
                            pdfPanY = 0f;
                            imgPdfPreview.setTranslationX(0f);
                            imgPdfPreview.setTranslationY(0f);
                        }
                        return true;
                    }
                });
        final float[] lastXY = new float[2];
        final boolean[] dragging = new boolean[1];
        imgPdfPreview.setOnTouchListener((v, event) -> {
            if (pdfScaleDetector != null) pdfScaleDetector.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    lastXY[0] = event.getRawX();
                    lastXY[1] = event.getRawY();
                    dragging[0] = true;
                    break;
                case android.view.MotionEvent.ACTION_POINTER_DOWN:
                    dragging[0] = false;
                    break;
                case android.view.MotionEvent.ACTION_POINTER_UP:
                    if (event.getPointerCount() == 2) {
                        int rem = event.getActionIndex() == 0 ? 1 : 0;
                        lastXY[0] = event.getRawX();
                        lastXY[1] = event.getRawY();
                        dragging[0] = true;
                    }
                    break;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (dragging[0] && pdfZoomScale > 1.02f && !pdfScaleDetector.isInProgress()) {
                        float dx = event.getRawX() - lastXY[0];
                        float dy = event.getRawY() - lastXY[1];
                        lastXY[0] = event.getRawX();
                        lastXY[1] = event.getRawY();
                        float maxPanX = v.getWidth() * (pdfZoomScale - 1f) * 0.5f;
                        float maxPanY = v.getHeight() * (pdfZoomScale - 1f) * 0.5f;
                        pdfPanX = Math.max(-maxPanX, Math.min(maxPanX, pdfPanX + dx));
                        pdfPanY = Math.max(-maxPanY, Math.min(maxPanY, pdfPanY + dy));
                        imgPdfPreview.setTranslationX(pdfPanX);
                        imgPdfPreview.setTranslationY(pdfPanY);
                    }
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    dragging[0] = false;
                    break;
            }
            return true;
        });
    }

    private void resetPdfZoom() {
        pdfZoomScale = 1f;
        pdfPanX = 0f;
        pdfPanY = 0f;
        if (imgPdfPreview != null) {
            imgPdfPreview.setScaleX(1f);
            imgPdfPreview.setScaleY(1f);
            imgPdfPreview.setTranslationX(0f);
            imgPdfPreview.setTranslationY(0f);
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
                    int rawW = Math.max(1, page.getWidth());
                    int rawH = Math.max(1, page.getHeight());
                    float sc = Math.min(2f, 2200f / Math.max(rawW, rawH));
                    Bitmap bmp = Bitmap.createBitmap(
                            Math.max(1, Math.round(rawW * sc)),
                            Math.max(1, Math.round(rawH * sc)),
                            Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(Color.WHITE);
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    page.close();
                    renderer.close();
                    pfd.close();
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) {
                            bmp.recycle();
                            return;
                        }
                        applyPdfGrayscaleFilter();
                        resetPdfZoom();
                        imgPdfPreview.setImageBitmap(bmp);
                        if (!rangeInitialized && pdfPageCount >= 1) {
                            pageFrom = 1;
                            pageTo = pdfPageCount;
                            rangeInitialized = true;
                        }
                        txtThumbCount.setText((currentPdfPage + 1) + "/" + pdfPageCount);
                        boolean multi = pdfPageCount > 1;
                        btnPrevPage.setVisibility(multi && currentPdfPage > 0 ? View.VISIBLE : View.GONE);
                        btnNextPage.setVisibility(multi && currentPdfPage < pdfPageCount - 1 ? View.VISIBLE : View.GONE);
                    });
                }
            } catch (Exception e) {
                if (PdfPasswordHelper.isPasswordException(e)) {
                    mainHandler.post(() -> showPdfPasswordDialog(null));
                } else {
                    mainHandler.post(() -> setStatusText("Preview error: " + e.getMessage()));
                }
            }
        });
    }

    private void showPdfPasswordDialog(String errorMessage) {
        if (isFinishing() || isDestroyed()) return;

        int padH = (int) (20 * getResources().getDisplayMetrics().density);
        int padV = (int) (8 * getResources().getDisplayMetrics().density);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(padH, padV, padH, 0);

        final EditText input = new EditText(this);
        input.setHint("Enter password");
        input.setSingleLine(true);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        final android.graphics.Typeface savedTf = input.getTypeface();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTypeface(savedTf);
        container.addView(input);

        final CheckBox showPwd = new CheckBox(this);
        showPwd.setText("Show password");
        showPwd.setOnCheckedChangeListener((buttonView, isChecked) -> {
            int pos = input.getSelectionEnd();
            if (isChecked) {
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            } else {
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            }
            input.setTypeface(savedTf);
            if (pos >= 0) input.setSelection(Math.min(pos, input.getText().length()));
        });
        container.addView(showPwd);

        String message = errorMessage != null
                ? errorMessage
                : "This PDF is locked (e.g., Aadhaar card). Enter the password to open and print it.";

        final AppDialog.Builder pwdBuilder = new AppDialog.Builder(this)
                .setTitle("Password Required")
                .setMessage(message)
                .setView(container)
                .setCancelable(false)
                .setNegativeButton("Cancel", this::finish);
        final android.app.Dialog[] dialogRef = new android.app.Dialog[1];
        final Runnable submitPwd = () -> {
            String pwd = input.getText() == null ? "" : input.getText().toString();
            if (pwd.isEmpty()) {
                input.setError("Please enter the password");
                return;
            }
            TextView openBtn = pwdBuilder.getPositiveButtonView();
            if (openBtn != null) openBtn.setEnabled(false);
            setStatusText("Unlocking PDF...");
            executor.execute(() -> {
                try {
                    File unlocked = PdfPasswordHelper.unlockToTempFile(this, fileUri, pwd);
                    File oldTemp = tempUnlockedPdf;
                    tempUnlockedPdf = unlocked;
                    PdfPasswordHelper.deleteQuietly(oldTemp);
                    fileUri = Uri.fromFile(unlocked);
                    rangeInitialized = false;
                    mainHandler.post(() -> {
                        if (dialogRef[0] != null && dialogRef[0].isShowing()) {
                            try { dialogRef[0].dismiss(); } catch (Exception ignored) {}
                        }
                        activePasswordDlg = null;
                        setStatusText("");
                        renderPdfPreviewPage(0);
                    });
                } catch (PdfPasswordHelper.WrongPasswordException wp) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (openBtn != null) openBtn.setEnabled(true);
                        setStatusText("");
                        input.setError("Incorrect password. Please try again.");
                        input.selectAll();
                    });
                } catch (Exception ex) {
                    mainHandler.post(() -> {
                        if (dialogRef[0] != null && dialogRef[0].isShowing()) {
                            try { dialogRef[0].dismiss(); } catch (Exception ignored) {}
                        }
                        activePasswordDlg = null;
                        setStatusText("Could not unlock PDF");
                        new AppDialog.Builder(this)
                                .setTitle("Could Not Open PDF")
                                .setMessage("Unable to unlock this PDF file. Please check the file and try again.")
                                .setPositiveButton("Retry", () -> showPdfPasswordDialog(null))
                                .setNegativeButton("Close", this::finish)
                                .show();
                    });
                }
            });
        };
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                submitPwd.run();
                return true;
            }
            return false;
        });
        pwdBuilder.setPositiveButtonKeepOpen("Open", submitPwd);
        dialogRef[0] = pwdBuilder.show();
        activePasswordDlg = dialogRef[0];
    }

    private String resolveActivePageRange(int totalPages) {
        if (!isPdf || totalPages <= 1) return "All";
        if (pageRangeSpec != null && !pageRangeSpec.trim().isEmpty()) {
            return pageRangeSpec.trim();
        }
        int f = Math.max(1, Math.min(totalPages, pageFrom));
        int t = Math.max(f, Math.min(totalPages, pageTo));
        if (f == 1 && t == totalPages) return "All";
        return f + "-" + t;
    }

    private byte[] preparePdfBytes() throws Exception {
        if (isPdf) {
            byte[] raw = PrintHelper.readUriBytes(this, fileUri);
            int total = Math.max(1, PrintHelper.getPdfPageCount(this, raw));
            String range = resolveActivePageRange(total);
            if ("All".equalsIgnoreCase(range)) return raw;
            List<Integer> selected = PrintHelper.parsePageRange(range, total);
            return PrintHelper.extractPdfPages(this, raw, selected);
        } else if (photosPerPage > 1 && photoItems.size() > 1) {
            // Print ALL N-up sheets (decode only 2 or 4 photos per chunk, recycle immediately)
            List<byte[]> sheetJpgs = new ArrayList<>();
            int[] sz = printCanvas.getPageSizePts();
            for (int start = 0; start < photoItems.size(); start += photosPerPage) {
                int end = Math.min(start + photosPerPage, photoItems.size());
                List<Bitmap> chunk = new ArrayList<>();
                for (int i = start; i < end; i++) chunk.add(decodePhotoAt(i, 1600));
                Bitmap sheet = PrintHelper.renderNupSheet(chunk, photosPerPage, sz[0], sz[1], settings.borderless, settings.grayscale);
                for (Bitmap cb : chunk) if (cb != null && !cb.isRecycled()) cb.recycle();
                sheet = PrintHelper.applyPhotoEffects(sheet, settings.autoCorrect, settings.sharpness, settings.printDate);
                RectF full = new RectF(0, 0, sz[0], sz[1]);
                sheetJpgs.add(PrintHelper.renderBitmapToJpegPlaced(sheet, sz[0], sz[1], full, true, settings.grayscale));
                sheet.recycle();
            }
            return PrintHelper.mergeImagesToPdf(sheetJpgs);
        } else if (photosPerPage == 1 && photoItems.size() > 1) {
            List<byte[]> jpgs = new ArrayList<>();
            int[] baseSz = printCanvas.getPageSizePts();
            for (int i = 0; i < photoItems.size(); i++) {
                PhotoItem item = photoItems.get(i);
                int[] itemSz = pageSizeForItem(baseSz, item);
                Bitmap orig = decodePhotoAt(i, 2200);
                Bitmap eff = PrintHelper.applyPhotoEffects(orig, settings.autoCorrect, settings.sharpness, settings.printDate);
                RectF dst = computeItemRectOnPage(item, eff.getWidth(), eff.getHeight(), itemSz[0], itemSz[1], settings.borderless);
                byte[] jpg = PrintHelper.renderBitmapToJpegPlaced(eff, itemSz[0], itemSz[1], dst, settings.borderless, settings.grayscale);
                int count = Math.max(1, item.copies) * Math.max(1, copies);
                for (int c = 0; c < count; c++) jpgs.add(jpg);
                if (eff != orig) orig.recycle();
                eff.recycle();
            }
            return PrintHelper.mergeImagesToPdf(jpgs);
        } else {
            Bitmap bmp = printCanvas.getBitmap() != null ? printCanvas.getBitmap() : PrintHelper.decodeBitmap(this, fileUri, 3000);
            int[] sz = printCanvas.getPageSizePts();
            RectF rect = printCanvas.getPhotoRectOnPdfPage(sz[0], sz[1]);
            return PrintHelper.renderBitmapToPdfPlaced(bmp, sz[0], sz[1], rect, settings.borderless, settings.grayscale);
        }
    }

    private void setStatusText(String msg) {
        if (txtPrintStatus == null) return;
        if (msg == null || msg.trim().isEmpty()) {
            txtPrintStatus.setText("");
            txtPrintStatus.setVisibility(View.GONE);
        } else {
            txtPrintStatus.setText(msg);
            txtPrintStatus.setVisibility(View.VISIBLE);
        }
    }

    private void showPrinterErrorDialog(IppClient.PrintResult res) {
        me.print.ui.FriendlyError.show(this, res.message, "Retry", this::executePrint);
    }

    private void executePrint() {
        if (settings.useSystemPrint) {
            runSystemPrint();
            return;
        }
        if (!PrinterWifiHelper.isWifiConnected(this)) {
            pendingAutoPrint = true;
            PrinterWifiHelper.showConnectToPrinterDialog(this, printer, () -> pendingAutoPrint = false);
            return;
        }
        if (printer == null) {
            printer = LocalPrefs.loadPrinter(this);
        }
        if (printer == null) {
            AppDialog.confirm(
                    this,
                    "Printer Is Not Selected",
                    "Tap the Settings gear above to pick a live printer, or add one on the Home screen.",
                    "Close",
                    "Open Settings",
                    this::openSettingsScreen);
            return;
        }
        // Print directly to the currently selected printer (no second chooser popup)
        // after clamping settings against that printer's cached capabilities.
        me.print.model.PrinterCapabilities caps = LocalPrefs.loadCapabilities(this, printer.getUniqueKey());
        caps.clamp(settings);
        dispatchToPrinter(printer);
    }

    private void showPrinterStatusPicker(List<PrinterInfo> printers) {
        if (printers.size() == 1) {
            dispatchToPrinter(printers.get(0));
            return;
        }
        txtPrintStatus.setText("Checking which printers are on...");
        btnPrint.setEnabled(false);

        ExecutorService probePool = Executors.newFixedThreadPool(Math.min(4, printers.size()));
        final java.util.Set<String> visibleSsids = PrinterWifiHelper.getVisibleSsids(this);
        final PrinterInfo.PrinterStatus[] statuses = new PrinterInfo.PrinterStatus[printers.size()];
        final boolean[] isAvailable = new boolean[printers.size()];
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(printers.size());

        for (int i = 0; i < printers.size(); i++) {
            final int idx = i;
            final PrinterInfo p = printers.get(i);
            probePool.execute(() -> {
                try {
                    PrinterInfo.PrinterStatus st = IppClient.getPrinterStatus(p);
                    statuses[idx] = st;
                    if (st.ok) {
                        LocalPrefs.updatePrinterMetadata(this, p);
                        isAvailable[idx] = true;
                    } else if (p.wifiSsid != null && !p.wifiSsid.trim().isEmpty()) {
                        // Wi-Fi Direct printer is considered ON if its SSID is broadcasting in range
                        isAvailable[idx] = visibleSsids.contains(p.wifiSsid.trim().toLowerCase());
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        executor.execute(() -> {
            try { latch.await(4500, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
            probePool.shutdownNow();

            List<PrinterInfo> rawAvailable = new ArrayList<>();
            for (int i = 0; i < printers.size(); i++) {
                if (isAvailable[i]) {
                    rawAvailable.add(printers.get(i));
                }
            }
            // If the same printer model is saved under both Router IP and Wi-Fi Direct,
            // prefer the reachable Router IP automatically.
            final List<PrinterInfo> availableList = PrinterInfo.deduplicatePreferRouter(rawAvailable);
            List<String> availableLabels = new ArrayList<>();
            for (PrinterInfo p : availableList) {
                int origIdx = printers.indexOf(p);
                PrinterInfo.PrinterStatus st = origIdx >= 0 ? statuses[origIdx] : null;
                String modelShort = p.getDisplayModel().replace("EPSON ", "").replace(" Series", "").trim();
                String label;
                if (st != null && st.ok) {
                    if (st.stateCode == 3) label = modelShort + " — Ready";
                    else if (st.stateCode == 4) label = modelShort + " — Busy";
                    else if (st.stateCode == 5) label = modelShort + " — Check Printer";
                    else label = modelShort + " — Ready";
                } else {
                    label = modelShort + " — Ready / Tap to switch";
                }
                availableLabels.add(label);
            }

            mainHandler.post(() -> {
                btnPrint.setEnabled(true);
                if (isFinishing()) return;

                if (availableList.size() == 1) {
                    // Only 1 printer is ON/connected -> print straight to it automatically!
                    dispatchToPrinter(availableList.get(0));
                    return;
                }

                // If both (or multiple) printers are ON, OR none detected via SSID scan, show picker
                final List<PrinterInfo> showPrinters = availableList.isEmpty() ? printers : availableList;
                final List<String> showLabels = new ArrayList<>();
                if (availableList.isEmpty()) {
                    for (PrinterInfo p : printers) {
                        showLabels.add(p.getDisplayModel() + " (" + p.host + ")\n● Not detected (Tap to connect)");
                    }
                } else {
                    showLabels.addAll(availableLabels);
                }
                me.print.ui.BoxPickerDialog.show(
                        this,
                        availableList.size() > 1 ? "Choose Printer" : "Select Printer",
                        showLabels.toArray(new String[0]),
                        -1,
                        which -> dispatchToPrinter(showPrinters.get(which)));
            });
        });
    }

    private void dispatchToPrinter(PrinterInfo chosen) {
        printer = chosen;
        LocalPrefs.savePrinter(this, chosen);
        if (chosen.wifiSsid != null && !chosen.wifiSsid.trim().isEmpty()) {
            txtPrintStatus.setText("Connecting Wi-Fi " + chosen.wifiSsid + "...");
            PrinterWifiHelper.connect(this, chosen.wifiSsid, chosen.wifiPassword, new PrinterWifiHelper.Callback() {
                @Override public void onConnected() {
                    if (!isFinishing() && !isDestroyed()) startDirectIppPrintWithProgress(chosen);
                }
                @Override public void onUnavailable(String reason) {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(PrintActivity.this, reason, Toast.LENGTH_LONG).show();
                    startDirectIppPrintWithProgress(chosen);
                }
            });
        } else {
            PrinterWifiHelper.releaseIfNotSameNetwork(this, chosen);
            startDirectIppPrintWithProgress(chosen);
        }
    }

    private void runSystemPrint() {
        btnPrint.setEnabled(false);
        txtPrintStatus.setText("Preparing print job...");
        executor.execute(() -> {
            try {
                byte[] pdfBytes = preparePdfBytes();
                mainHandler.post(() -> {
                    btnPrint.setEnabled(true);
                    txtPrintStatus.setText("Drag to place · Pinch or drag corner to resize");
                    PrintHelper.printViaAndroidManager(this, "My Epson Print", pdfBytes, settings.paper, copies);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnPrint.setEnabled(true);
                    txtPrintStatus.setText("Error: " + e.getMessage());
                });
            }
        });
    }

    private void startDirectIppPrintWithProgress(PrinterInfo targetPrinter) {
        btnPrint.setEnabled(false);
        float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable cardBg = new android.graphics.drawable.GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(12f * d);
        box.setBackground(cardBg);
        box.setPadding((int) (20 * d), (int) (18 * d), (int) (20 * d), (int) (16 * d));

        // Row 1: "Printing..." (left) + "XX%" (right) matching Epson iPrint tablet screenshots
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(android.view.Gravity.CENTER_VERTICAL);

        TextView txtStage = new TextView(this);
        txtStage.setText("Printing...");
        txtStage.setTextColor(Color.parseColor("#4B5563"));
        txtStage.setTextSize(15f);
        topRow.addView(txtStage, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView txtTotalLabel = new TextView(this);
        txtTotalLabel.setText("0%");
        txtTotalLabel.setTextColor(Color.parseColor("#4B5563"));
        txtTotalLabel.setTextSize(15f);
        LinearLayout.LayoutParams tllp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tllp.leftMargin = (int) (22 * d);
        topRow.addView(txtTotalLabel, tllp);
        box.addView(topRow);

        ProgressBar pbTotal = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pbTotal.setMax(100);
        pbTotal.setProgress(0);
        pbTotal.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#00796B")));
        pbTotal.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#E0E0E0")));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (4 * d));
        tlp.topMargin = (int) (8 * d);
        box.addView(pbTotal, tlp);

        // Row 2: "Page: X/Y" + thin teal progress bar (shown ONLY on multi-page jobs, matching Screenshot 2)
        LinearLayout pageSection = new LinearLayout(this);
        pageSection.setOrientation(LinearLayout.VERTICAL);
        pageSection.setVisibility(View.GONE);
        LinearLayout.LayoutParams pslp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pslp.topMargin = (int) (18 * d);

        TextView txtPct = new TextView(this);
        txtPct.setText("Page: 1/1");
        txtPct.setTextColor(Color.parseColor("#4B5563"));
        txtPct.setTextSize(14.5f);
        pageSection.addView(txtPct);

        ProgressBar pbPage = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pbPage.setMax(100);
        pbPage.setProgress(0);
        pbPage.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#00796B")));
        pbPage.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#E0E0E0")));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (4 * d));
        plp.topMargin = (int) (8 * d);
        pageSection.addView(pbPage, plp);
        box.addView(pageSection, pslp);

        // Subtle centered spinner matching Epson iPrint live status modal
        ProgressBar spinner = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminate(true);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#00796B")));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams((int) (28 * d), (int) (28 * d));
        spLp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        spLp.topMargin = (int) (34 * d);
        spLp.bottomMargin = (int) (26 * d);
        box.addView(spinner, spLp);

        // Live mid-job printer alert banner (hidden unless blocking/warning reason reported)
        TextView txtAlertBanner = new TextView(this);
        txtAlertBanner.setVisibility(View.GONE);
        txtAlertBanner.setTextSize(12.5f);
        txtAlertBanner.setPadding((int) (10 * d), (int) (8 * d), (int) (10 * d), (int) (8 * d));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.bottomMargin = (int) (12 * d);
        box.addView(txtAlertBanner, alp);

        // Centered soft-gray CANCEL button matching Epson iPrint screenshots
        TextView cancelBtnView = new TextView(this);
        cancelBtnView.setText("CANCEL");
        cancelBtnView.setTextColor(Color.parseColor("#111827"));
        cancelBtnView.setTextSize(14f);
        cancelBtnView.setTypeface(null, android.graphics.Typeface.BOLD);
        cancelBtnView.setGravity(android.view.Gravity.CENTER);
        android.graphics.drawable.GradientDrawable cancelBg = new android.graphics.drawable.GradientDrawable();
        cancelBg.setColor(Color.parseColor("#E0E0E0"));
        cancelBg.setCornerRadius(3f * d);
        cancelBtnView.setBackground(cancelBg);
        cancelBtnView.setClickable(true);
        cancelBtnView.setFocusable(true);
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams((int) (104 * d), (int) (42 * d));
        cblp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        box.addView(cancelBtnView, cblp);

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicBoolean cancelAttempted = new AtomicBoolean(false);
        final AtomicBoolean cancelConfirmed = new AtomicBoolean(false);
        final java.util.concurrent.CountDownLatch cancelDoneLatch = new java.util.concurrent.CountDownLatch(1);
        final AtomicReference<HttpURLConnection> activeConn = new AtomicReference<>(null);
        final int[] activeJobId = new int[]{-1};
        final String[] activeJobUri = new String[]{""};

        // Immediately record job-id & job-uri as soon as parseResponse returns in IppClient
        final IppClient.JobAcceptedListener onJobAccepted = (jid, juri) -> {
            if (jid > 0) activeJobId[0] = jid;
            if (juri != null && !juri.trim().isEmpty()) activeJobUri[0] = juri.trim();
        };

        // Sends Cancel-Job + polls Get-Job-Attributes every 500 ms for up to 5 s (blocking helper)
        final java.util.function.BiFunction<Integer, String, Boolean> cancelAndConfirm = (jid, juri) -> {
            try {
                boolean hasUri = juri != null && !juri.trim().isEmpty();
                if (jid <= 0 && !hasUri) return false;
                cancelAttempted.set(true);
                IppClient.CancelResult cr = IppClient.cancelJobWithResult(targetPrinter, jid, hasUri ? juri.trim() : null);
                boolean accepted = cr.accepted;
                if (jid > 0) {
                    for (int i = 0; i < 10; i++) {
                        int st = IppClient.getJobState(targetPrinter, jid);
                        if (st == IppClient.JOB_STATE_CANCELED || st == IppClient.JOB_STATE_ABORTED) {
                            cancelConfirmed.set(true);
                            return true;
                        }
                        if (st == IppClient.JOB_STATE_COMPLETED) {
                            cancelConfirmed.set(false);
                            return false;
                        }
                        if (st == -1) {
                            break;
                        }
                        try { Thread.sleep(500); } catch (InterruptedException ignored) { break; }
                    }
                }
                if (accepted) {
                    cancelConfirmed.set(true);
                }
                return accepted;
            } finally {
                cancelDoneLatch.countDown();
            }
        };

        final java.util.function.Consumer<IppClient.PrintResult> recordAndCancelIfNeeded = r -> {
            if (r == null) return;
            boolean hasUri = r.jobUri != null && !r.jobUri.trim().isEmpty();
            if (r.jobId > 0) activeJobId[0] = r.jobId;
            if (hasUri) activeJobUri[0] = r.jobUri.trim();
            if (cancelled.get() && (r.jobId > 0 || hasUri) && cancelAttempted.compareAndSet(false, true)) {
                final int jid = r.jobId;
                final String juri = hasUri ? r.jobUri.trim() : null;
                try {
                    cancelExecutor.execute(() -> cancelAndConfirm.apply(jid, juri));
                } catch (Exception ignored) {}
            }
        };

        cancelBtnView.setOnClickListener(v -> {
            if (!cancelled.compareAndSet(false, true)) return;
            cancelBtnView.setEnabled(false);
            cancelBtnView.setAlpha(0.5f);
            txtStage.setText("Cancelling...");
            txtPrintStatus.setText("Cancelling...");
            try {
                cancelExecutor.execute(() -> {
                    IppClient.abortConnection(activeConn);
                    int jid = activeJobId[0];
                    String juri = activeJobUri[0];
                    boolean hasUri = juri != null && !juri.trim().isEmpty();
                    if ((jid > 0 || hasUri) && cancelAttempted.compareAndSet(false, true)) {
                        cancelAndConfirm.apply(jid, hasUri ? juri : null);
                    }
                });
            } catch (Exception ignored) {}
        });

        final android.app.Dialog progressDlg = new android.app.Dialog(this);
        progressDlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        progressDlg.setContentView(box);
        progressDlg.setCancelable(false);
        progressDlg.setCanceledOnTouchOutside(false);
        android.view.Window progWin = progressDlg.getWindow();
        if (progWin != null) {
            progWin.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int dlgW = Math.min((int) (dm.widthPixels * 0.80f), (int) (300 * d));
            progWin.setLayout(dlgW, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            progWin.setElevation(12f * d);
        }
        if (isFinishing() || isDestroyed()) {
            btnPrint.setEnabled(true);
            return;
        }
        progressDlg.show();
        activeProgressDlg = progressDlg;

        final int[] monotonicTotal = new int[]{0};
        final String[] currentTotalHeader = new String[]{""};

        // Clean dual-bar UI updater:
        // - Top row: "Printing...   XX%" + thin teal bar (monotonic 0 -> 100%)
        // - Second row: "Page: X/Y" + thin teal bar (shown only when multi-page header is active)
        final android.util.Pair<ProgressBar, ProgressBar> bars = new android.util.Pair<>(pbTotal, pbPage);
        final java.util.function.BiConsumer<int[], String> updateProgressUi = (pcts, msg) -> {
            int rawTotal = PrintProgressMath.clamp(pcts[0]);
            if (rawTotal > monotonicTotal[0]) monotonicTotal[0] = rawTotal;
            final int dispTotal = monotonicTotal[0];
            final int dispPage = PrintProgressMath.clamp(pcts[1]);
            final String header = currentTotalHeader[0];
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                bars.first.setProgress(dispTotal);
                txtTotalLabel.setText(dispTotal + "%");
                if (cancelled.get()) {
                    txtStage.setText("Cancelling...");
                } else if (msg != null && msg.toLowerCase(java.util.Locale.US).startsWith("preparing")) {
                    txtStage.setText("Preparing...");
                } else {
                    txtStage.setText("Printing...");
                }
                if (header != null && !header.isEmpty()) {
                    String pageText = header.replace("Total · Page ", "Page: ").replace(" of ", "/");
                    if (pageText.startsWith("Page: ")) {
                        pageSection.setVisibility(View.VISIBLE);
                        txtPct.setText(pageText);
                        bars.second.setProgress(dispPage);
                    } else {
                        pageSection.setVisibility(View.GONE);
                    }
                } else {
                    pageSection.setVisibility(View.GONE);
                }
                txtPrintStatus.setText(dispTotal + "% · " + (msg == null ? "Printing..." : msg));
            });
        };

        IppClient.PrintOptions opts = new IppClient.PrintOptions();
        opts.jobName = isPdf ? "PDF Document" : "Photo Print";
        opts.copies = copies;
        opts.media = PrintHelper.getIppMediaKeyword(settings.mediaKeyword, settings.paper);
        opts.colorMode = settings.grayscale ? "monochrome" : "color";
        opts.sides = settings.duplexIdx == 1 ? "two-sided-long-edge"
                : (settings.duplexIdx == 2 ? "two-sided-short-edge" : "one-sided");
        opts.quality = settings.qualityIdx == 0 ? 3 : (settings.qualityIdx == 2 ? 5 : 4);
        opts.mediaType = MEDIA_TYPE_IPP[settings.mediaTypeIdx];
        opts.mediaSource = PAPER_SOURCE_IPP[settings.paperSourceIdx];
        opts.borderless = settings.borderless;
        me.print.net.AppLog.log("PRINT", "Start " + (isPdf ? "PDF" : "Photo(" + photoItems.size() + ")")
                + " media=" + opts.media + " sides=" + opts.sides
                + " color=" + opts.colorMode + " bl=" + opts.borderless + " copies=" + opts.copies);

        executor.execute(() -> {
            try {
                IppClient.PrintResult res;
                boolean confirmedCompleted = false;
                boolean jobStateUnknown = false;
                int jobPageCount = 1;
                int pollBasePct = 85;

                me.print.model.PrinterCapabilities cachedCaps =
                        LocalPrefs.loadCapabilities(this, targetPrinter.getUniqueKey());
                if (opts.borderless && cachedCaps != null) {
                    opts.media = cachedCaps.findBorderlessMediaKeyword(opts.media);
                }
                boolean useCreateJob = cachedCaps != null && cachedCaps.supportsCreateJobAndSendDocument();

                if (!isPdf && photosPerPage > 1 && photoItems.size() > 1) {
                    // Print ALL sheets for 2-up and 4-up layouts (decode only current chunk)
                    res = new IppClient.PrintResult();
                    int[] sz = printCanvas.getPageSizePts();
                    int totalSheets = (photoItems.size() + photosPerPage - 1) / photosPerPage;
                    jobPageCount = totalSheets;
                    pollBasePct = 90;
                    int containerJobId = -1;
                    if (useCreateJob && settings.duplexIdx == 0) {
                        IppClient.PrintOptions cjOpts = new IppClient.PrintOptions();
                        cjOpts.jobName = "Photo Sheets (" + totalSheets + ")";
                        cjOpts.copies = opts.copies;
                        cjOpts.media = opts.media;
                        cjOpts.sides = "one-sided";
                        cjOpts.colorMode = opts.colorMode;
                        cjOpts.quality = opts.quality;
                        cjOpts.mediaType = opts.mediaType;
                        cjOpts.mediaSource = opts.mediaSource;
                        cjOpts.borderless = opts.borderless;
                        IppClient.PrintResult cj = IppClient.createJob(targetPrinter, cjOpts);
                        if (cj.ok && cj.jobId > 0) {
                            containerJobId = cj.jobId;
                            onJobAccepted.onJobAccepted(cj.jobId, cj.jobUri);
                        }
                    }
                    for (int sIdx = 0; sIdx < totalSheets; sIdx++) {
                        if (cancelled.get()) break;
                        final int curSheet = sIdx + 1;
                        final int sheetIdx = sIdx;
                        currentTotalHeader[0] = "Total · Page " + curSheet + " of " + totalSheets;
                        int renderTotal = PrintProgressMath.multiJobRenderTotal(sheetIdx, totalSheets);
                        updateProgressUi.accept(new int[]{renderTotal, 5},
                                "Preparing sheet " + curSheet + " of " + totalSheets + "...");
                        int start = sIdx * photosPerPage;
                        int end = Math.min(start + photosPerPage, photoItems.size());
                        List<Bitmap> chunk = new ArrayList<>();
                        for (int ci = start; ci < end; ci++) chunk.add(decodePhotoAt(ci, 1600));
                        Bitmap sheet = PrintHelper.renderNupSheet(
                                chunk, photosPerPage, sz[0], sz[1], settings.borderless, settings.grayscale);
                        for (Bitmap cb : chunk) if (cb != null && !cb.isRecycled()) cb.recycle();
                        sheet = PrintHelper.applyPhotoEffects(
                                sheet, settings.autoCorrect, settings.sharpness, settings.printDate);
                        RectF full = new RectF(0, 0, sz[0], sz[1]);
                        byte[] jpegBytes = PrintHelper.renderBitmapToJpegPlaced(
                                sheet, sz[0], sz[1], full, true, settings.grayscale, settings.density);
                        sheet.recycle();
                        opts.documentFormat = "image/jpeg";
                        opts.jobName = "Sheet " + curSheet + "/" + totalSheets;
                        IppClient.UploadProgress sheetUp = p -> updateProgressUi.accept(
                                new int[]{PrintProgressMath.multiJobUploadTotal(sheetIdx, totalSheets, p), p},
                                "Page " + curSheet + " of " + totalSheets + " — Uploading...");
                        if (containerJobId > 0) {
                            res = IppClient.sendDocument(targetPrinter, containerJobId, jpegBytes,
                                    "image/jpeg", sIdx == totalSheets - 1, sheetUp, cancelled, activeConn);
                        } else {
                            res = IppClient.printJob(targetPrinter, jpegBytes, opts, sheetUp, cancelled, activeConn, onJobAccepted);
                        }
                        if (containerJobId > 0 && !res.ok && !cancelled.get()) {
                            final int staleId = containerJobId;
                            try { cancelExecutor.execute(() -> IppClient.cancelJob(targetPrinter, staleId)); } catch (Exception ignored) {}
                        }
                        recordAndCancelIfNeeded.accept(res);
                        if (!res.ok || cancelled.get()) break;
                    }
                } else if (!isPdf && photosPerPage == 1 && (photoItems.size() > 1 || (!photoItems.isEmpty() && photoItems.get(0).copies > 1))) {
                    // Print EACH selected image on its OWN separate page with its own copy count
                    saveCurrentCanvasTransform();
                    res = new IppClient.PrintResult();
                    int globalCopies = Math.max(1, copies);
                    int totalPagesToSend = PhotoItem.totalCopies(photoItems) * globalCopies;
                    jobPageCount = totalPagesToSend;
                    pollBasePct = 90;
                    int[] sz = printCanvas.getPageSizePts();
                    int containerJobId = -1;
                    if (useCreateJob && settings.duplexIdx == 0) {
                        IppClient.PrintOptions cjOpts = new IppClient.PrintOptions();
                        cjOpts.jobName = "Photos (" + totalPagesToSend + ")";
                        cjOpts.copies = 1;
                        cjOpts.media = opts.media;
                        cjOpts.sides = "one-sided";
                        cjOpts.colorMode = opts.colorMode;
                        cjOpts.quality = opts.quality;
                        cjOpts.mediaType = opts.mediaType;
                        cjOpts.mediaSource = opts.mediaSource;
                        cjOpts.borderless = opts.borderless;
                        IppClient.PrintResult cj = IppClient.createJob(targetPrinter, cjOpts);
                        if (cj.ok && cj.jobId > 0) {
                            containerJobId = cj.jobId;
                            onJobAccepted.onJobAccepted(cj.jobId, cj.jobUri);
                        }
                    }
                    int sentIdx = 0;
                    for (int i = 0; i < photoItems.size() && !cancelled.get(); i++) {
                        PhotoItem item = photoItems.get(i);
                        int[] itemSz = pageSizeForItem(sz, item);
                        Bitmap orig = decodePhotoAt(i, 2200);
                        Bitmap eff = PrintHelper.applyPhotoEffects(
                                orig, settings.autoCorrect, settings.sharpness, settings.printDate);
                        RectF dst = computeItemRectOnPage(item, eff.getWidth(), eff.getHeight(), itemSz[0], itemSz[1], settings.borderless);
                        byte[] jpegBytes = PrintHelper.renderBitmapToJpegPlaced(
                                eff, itemSz[0], itemSz[1], dst, settings.borderless, settings.grayscale, settings.density);
                        if (eff != orig) orig.recycle();
                        eff.recycle();

                        int itemCopyTotal = Math.max(1, item.copies) * globalCopies;
                        for (int c = 0; c < itemCopyTotal && !cancelled.get(); c++) {
                            final int cur = sentIdx + 1;
                            final int itemIdx = sentIdx;
                            currentTotalHeader[0] = "Total · Page " + cur + " of " + totalPagesToSend;
                            int renderTotal = PrintProgressMath.multiJobRenderTotal(itemIdx, totalPagesToSend);
                            updateProgressUi.accept(new int[]{renderTotal, 5},
                                    "Preparing photo " + cur + " of " + totalPagesToSend + "...");
                            opts.documentFormat = "image/jpeg";
                            opts.copies = 1;
                            opts.jobName = "Photo " + cur + "/" + totalPagesToSend;
                            IppClient.UploadProgress photoUp = p -> updateProgressUi.accept(
                                    new int[]{PrintProgressMath.multiJobUploadTotal(itemIdx, totalPagesToSend, p), p},
                                    "Page " + cur + " of " + totalPagesToSend + " — Uploading...");
                            if (containerJobId > 0) {
                                res = IppClient.sendDocument(targetPrinter, containerJobId, jpegBytes,
                                        "image/jpeg", sentIdx == totalPagesToSend - 1, photoUp, cancelled, activeConn);
                            } else {
                                res = IppClient.printJob(targetPrinter, jpegBytes, opts, photoUp, cancelled, activeConn, onJobAccepted);
                            }
                            if (containerJobId > 0 && !res.ok && !cancelled.get()) {
                                final int staleId = containerJobId;
                                try { cancelExecutor.execute(() -> IppClient.cancelJob(targetPrinter, staleId)); } catch (Exception ignored) {}
                            }
                            recordAndCancelIfNeeded.accept(res);
                            if (!res.ok || cancelled.get()) break;
                            sentIdx++;
                        }
                        if (!res.ok || cancelled.get()) break;
                    }
                } else if (!isPdf) {
                    currentTotalHeader[0] = "Total · Overall";
                    updateProgressUi.accept(new int[]{5, 10}, "Preparing photo...");
                    Bitmap bmp = printCanvas.getBitmap() != null ? printCanvas.getBitmap() : PrintHelper.decodeBitmap(this, fileUri, 3000);
                    PhotoItem activeItem = photoItems.isEmpty() ? null
                            : photoItems.get(Math.max(0, Math.min(activePhotoIdx, photoItems.size() - 1)));
                    int[] sz = pageSizeForItem(printCanvas.getPageSizePts(), activeItem);
                    RectF rect = printCanvas.getPhotoRectOnPdfPage(sz[0], sz[1]);
                    byte[] jpegBytes = PrintHelper.renderBitmapToJpegPlaced(bmp, sz[0], sz[1], rect, settings.borderless, settings.grayscale, settings.density);
                    IppClient.UploadProgress singleUp = p -> updateProgressUi.accept(
                            new int[]{PrintProgressMath.singleUploadTotal(p), p},
                            "Uploading to " + targetPrinter.getDisplayModel() + "...");
                    opts.documentFormat = "image/jpeg";
                    res = IppClient.printJob(targetPrinter, jpegBytes, opts, singleUp, cancelled, activeConn, onJobAccepted);
                    recordAndCancelIfNeeded.accept(res);
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED && !cancelled.get()) {
                        updateProgressUi.accept(new int[]{10, 5}, "Retrying as PDF...");
                        byte[] pdfBytes = PrintHelper.renderBitmapToPdfPlaced(bmp, sz[0], sz[1], rect, settings.borderless, settings.grayscale);
                        opts.documentFormat = "application/pdf";
                        res = IppClient.printJob(targetPrinter, pdfBytes, opts, singleUp, cancelled, activeConn, onJobAccepted);
                        recordAndCancelIfNeeded.accept(res);
                    }
                } else {
                    currentTotalHeader[0] = "Total · Overall";
                    updateProgressUi.accept(new int[]{5, 10}, "Preparing PDF pages...");
                    byte[] pdfBytes = PrintHelper.readUriBytes(this, fileUri);
                    int total = Math.max(1, PrintHelper.getPdfPageCount(this, pdfBytes));
                    String activeRange = resolveActivePageRange(total);
                    List<Integer> selectedPages = PrintHelper.parsePageRange(activeRange, total);
                    jobPageCount = Math.max(1, selectedPages.size()) * Math.max(1, copies);
                    if (jobPageCount > 1) {
                        // Reserve 30..98% for REAL physical printing progress reported by the printer
                        pollBasePct = 30;
                    }
                    byte[] jobPdf = "All".equalsIgnoreCase(activeRange)
                            ? pdfBytes
                            : PrintHelper.extractPdfPages(this, pdfBytes, selectedPages);

                    // Check advertised document formats once so printers that don't support application/pdf
                    // (like Epson EcoTank L6460 & L6390) go straight to streaming image/pwg-raster with zero wasted upload!
                    boolean skipRawPdf = false;
                    if (!cancelled.get()) {
                        PrinterInfo.PrinterStatus caps = IppClient.getPrinterStatus(targetPrinter);
                        if (caps.ok && !caps.supportedFormats.isEmpty()) {
                            boolean hasPdf = false, hasPwg = false;
                            for (String fmt : caps.supportedFormats) {
                                if ("application/pdf".equalsIgnoreCase(fmt)) hasPdf = true;
                                if ("image/pwg-raster".equalsIgnoreCase(fmt)) hasPwg = true;
                            }
                            skipRawPdf = (!hasPdf && hasPwg) || (settings.density != 0 && hasPwg);
                        }
                    }

                    if (!skipRawPdf) {
                        final int uploadCapBase = jobPageCount;
                        IppClient.UploadProgress singleUp = p -> {
                            int upTotal = uploadCapBase > 1 ? ((p * 30) / 100) : PrintProgressMath.singleUploadTotal(p);
                            updateProgressUi.accept(new int[]{upTotal, p},
                                    "Uploading PDF to " + targetPrinter.getDisplayModel() + "...");
                        };
                        opts.documentFormat = "application/pdf";
                        res = IppClient.printJob(targetPrinter, jobPdf, opts, singleUp, cancelled, activeConn, onJobAccepted);
                        recordAndCancelIfNeeded.accept(res);
                    } else {
                        res = new IppClient.PrintResult();
                        res.ok = false;
                        res.ippStatus = IppClient.IPP_FORMAT_NOT_SUPPORTED;
                    }
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED && !cancelled.get()) {
                        // Try TRUE multi-page hardware DUPLEX via image/pwg-raster (PWG 5102.4)!
                        boolean duplex = settings.duplexIdx != 0;
                        boolean tumble = settings.duplexIdx == 2;
                        me.print.print.PaperSizeMapper.PaperOption pwgPaper =
                                me.print.print.PaperSizeMapper.resolveOption(opts.media, settings.paper);
                        String sheetBack = cachedCaps != null ? cachedCaps.pwgSheetBack : "";
                        final int pwgEncodeWeight = jobPageCount > 1 ? 15 : 35;
                        final int pwgUploadSpan = jobPageCount > 1 ? 15 : 50;
                        File pwgFile = me.print.print.PwgRasterEncoder.encodePdfPagesToFile(
                                this, pdfBytes, selectedPages, 150, settings.grayscale, duplex, tumble,
                                pwgPaper.widthPts, pwgPaper.heightPts, sheetBack, settings.density,
                                (cur, tot) -> {
                                    currentTotalHeader[0] = tot > 1
                                            ? ("Total · Page " + cur + " of " + tot)
                                            : "Total · Overall";
                                    int encTotal = (Math.max(0, cur) * pwgEncodeWeight) / Math.max(1, tot);
                                    updateProgressUi.accept(
                                            new int[]{encTotal, PrintProgressMath.pwgEncodePage(cur, tot)},
                                            "Preparing page " + cur + " of " + tot + "...");
                                },
                                cancelled);
                        try {
                            opts.documentFormat = "image/pwg-raster";
                            opts.sides = settings.duplexIdx == 1 ? "two-sided-long-edge"
                                    : (settings.duplexIdx == 2 ? "two-sided-short-edge" : "one-sided");
                            final int multiTotal = jobPageCount;
                            IppClient.UploadProgress pwgUp = p -> {
                                int upTotal = pwgEncodeWeight + (PrintProgressMath.clamp(p) * pwgUploadSpan) / 100;
                                if (multiTotal > 1) {
                                    currentTotalHeader[0] = "Total · Page 1 of " + multiTotal;
                                } else {
                                    currentTotalHeader[0] = "Total · Overall";
                                }
                                updateProgressUi.accept(
                                        new int[]{upTotal, multiTotal > 1 ? 0 : p},
                                        "Uploading to " + targetPrinter.getDisplayModel() + "...");
                            };
                            res = IppClient.printJobFile(targetPrinter, pwgFile, opts, pwgUp, cancelled, activeConn, onJobAccepted);
                            recordAndCancelIfNeeded.accept(res);
                        } finally {
                            PdfPasswordHelper.deleteQuietly(pwgFile);
                        }
                    }
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED && !cancelled.get()) {
                        // Last-resort fallback: JPEG pages (warn before dropping duplex)
                        if (settings.duplexIdx != 0) {
                            final AtomicBoolean allowOneSided = new AtomicBoolean(false);
                            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                            mainHandler.post(() -> {
                                if (isFinishing() || isDestroyed()) {
                                    cancelled.set(true);
                                    latch.countDown();
                                    return;
                                }
                                android.app.Dialog duplexDlg = new AppDialog.Builder(this)
                                        .setTitle("2-Sided Printing Unavailable")
                                        .setMessage("This printer rejected raw PDF format (0x040A). Printing pages as images will be ONE-SIDED only.\n\nContinue one-sided?")
                                        .setPositiveButton("Continue One-Sided", () -> {
                                            allowOneSided.set(true);
                                            latch.countDown();
                                        })
                                        .setNegativeButton("Cancel", () -> {
                                            cancelled.set(true);
                                            latch.countDown();
                                        })
                                        .setOnCancel(() -> {
                                            cancelled.set(true);
                                            latch.countDown();
                                        })
                                        .show();
                                if (duplexDlg == null) {
                                    cancelled.set(true);
                                    latch.countDown();
                                }
                            });
                            try { latch.await(); } catch (InterruptedException ignored) {}
                            if (!allowOneSided.get() || cancelled.get()) {
                                cancelled.set(true);
                            }
                        }
                        if (!cancelled.get()) {
                            opts.documentFormat = "image/jpeg";
                            opts.sides = "one-sided";
                            int origCopies = Math.max(1, opts.copies);
                            opts.copies = 1; // Collated: 1,2,3, 1,2,3
                            int totalSel = selectedPages.size();
                            int totalDocs = totalSel * origCopies;
                            jobPageCount = totalDocs;
                            pollBasePct = 90;
                            int docCounter = 0;
                            for (int copy = 0; copy < origCopies && !cancelled.get(); copy++) {
                                for (int i = 0; i < totalSel; i++) {
                                    if (cancelled.get()) break;
                                    int pageIdx = selectedPages.get(i);
                                    final int num = docCounter + 1;
                                    final int pIdx = docCounter;
                                    final int dispPage = pageIdx + 1;
                                    currentTotalHeader[0] = "Total · Page " + num + " of " + totalDocs;
                                    int renderTotal = PrintProgressMath.multiJobRenderTotal(pIdx, totalDocs);
                                    updateProgressUi.accept(new int[]{renderTotal, 5},
                                            "Preparing page " + num + " of " + totalDocs + "...");
                                    byte[] jpegPage = PrintHelper.renderPdfBytesToJpeg(this, pdfBytes, pageIdx, settings.density);
                                    opts.jobName = "PDF Page " + dispPage + (origCopies > 1 ? (" (c" + (copy + 1) + ")") : "");
                                    IppClient.UploadProgress pageUp = p -> updateProgressUi.accept(
                                            new int[]{PrintProgressMath.multiJobUploadTotal(pIdx, totalDocs, p), p},
                                            "Page " + num + " of " + totalDocs + " — Uploading...");
                                    res = IppClient.printJob(targetPrinter, jpegPage, opts, pageUp, cancelled, activeConn, onJobAccepted);
                                    recordAndCancelIfNeeded.accept(res);
                                    if (!res.ok || cancelled.get()) break;
                                    docCounter++;
                                }
                            }
                        }
                    }
                }

                if (res.ok && !cancelled.get()) {
                    LocalPrefs.updatePrinterMetadata(this, targetPrinter);
                    if (fileUri != null && tempUnlockedPdf == null && tempOfficePdf == null) {
                        LocalPrefs.PrintHistoryItem hist = new LocalPrefs.PrintHistoryItem();
                        hist.title = isPdf ? "PDF Document" : ("Photo (" + Math.max(1, photoItems.size()) + ")");
                        String seg = fileUri.getLastPathSegment();
                        if (seg != null && !seg.trim().isEmpty()) hist.title = seg;
                        hist.uri = fileUri.toString();
                        hist.isPdf = isPdf;
                        hist.printerName = targetPrinter.getDisplayModel();
                        hist.copies = copies;
                        hist.timestampMs = System.currentTimeMillis();
                        LocalPrefs.addPrintHistory(this, hist);
                    }
                    if (res.jobId > 0 || !activeJobUri[0].trim().isEmpty()) {
                        if (res.jobId > 0) activeJobId[0] = res.jobId;
                        final String pollJobUri = activeJobUri[0].trim();
                        final boolean isDuplexJob = isPdf && settings.duplexIdx != 0;
                        int maxAttempts = PrintProgressMath.maxPollAttempts(jobPageCount) * 2; // 1.0s cadence
                        int consecutiveErrors = 0;
                        int stoppedTicks = 0;
                        int lastLoggedState = -999;
                        int lastLoggedDone = -1;
                        updateProgressUi.accept(new int[]{pollBasePct, jobPageCount > 1 ? 0 : 100},
                                "Printing on " + targetPrinter.getDisplayModel() + "...");
                        for (int attempt = 0; attempt < maxAttempts && !cancelled.get(); ) {
                            IppClient.JobAttributes attrs = IppClient.getJobAttributes(
                                    targetPrinter, activeJobId[0], pollJobUri);
                            int st = attrs.jobState;

                            // Combine job-state-reasons with lightweight IPP printer-state-reasons (no SNMP UDP block!)
                            List<String> combinedReasons = new ArrayList<>(attrs.jobStateReasons);
                            PrinterInfo.PrinterStatus ps = null;
                            if (attempt % 2 == 0 || st == -1 || st == IppClient.JOB_STATE_STOPPED) {
                                ps = IppClient.getPrinterStateOnly(targetPrinter);
                                if (ps.ok && ps.stateReasons != null) combinedReasons.addAll(ps.stateReasons);
                            }
                            final PrinterAlertMapper.Alert alert = PrinterAlertMapper.mostSevere(combinedReasons);
                            mainHandler.post(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                if (alert == null) {
                                    txtAlertBanner.setVisibility(View.GONE);
                                } else {
                                    txtAlertBanner.setVisibility(View.VISIBLE);
                                    txtAlertBanner.setText(alert.title + "\n" + alert.guidance);
                                    txtAlertBanner.setBackgroundColor(Color.parseColor(alert.blocking ? "#FEE4E2" : "#FEF3C7"));
                                    txtAlertBanner.setTextColor(Color.parseColor(alert.blocking ? "#B42318" : "#92400E"));
                                }
                            });

                            if (st == IppClient.JOB_STATE_COMPLETED) {
                                me.print.net.AppLog.log("IPP", "Job completed jobId=" + activeJobId[0]
                                        + " imp=" + attrs.impressionsCompleted + "/" + attrs.impressionsTotal
                                        + " sheets=" + attrs.mediaSheetsCompleted + "/" + attrs.mediaSheetsTotal);
                                confirmedCompleted = true;
                                if (jobPageCount > 1) {
                                    currentTotalHeader[0] = "Total · Page " + jobPageCount + " of " + jobPageCount;
                                }
                                updateProgressUi.accept(new int[]{100, 100}, "Print complete!");
                                try { Thread.sleep(650); } catch (InterruptedException ignored) {}
                                break;
                            } else if (st == IppClient.JOB_STATE_CANCELED || st == IppClient.JOB_STATE_ABORTED) {
                                cancelled.set(true);
                                me.print.net.AppLog.log("IPP", "Job stopped/canceled state=" + st + " jobId=" + activeJobId[0]);
                                updateProgressUi.accept(new int[]{100, 100}, "Print job stopped.");
                                break;
                            } else if (attrs.ippStatus == 0x0406) {
                                // Firmware already purged the finished job from queue; confirm via printer-state == Idle (3)
                                if (ps != null && ps.ok && ps.stateCode == 3) {
                                    confirmedCompleted = true;
                                    updateProgressUi.accept(new int[]{100, 100}, "Print complete!");
                                    try { Thread.sleep(650); } catch (InterruptedException ignored) {}
                                    break;
                                }
                                consecutiveErrors++;
                                if (consecutiveErrors >= 5) {
                                    jobStateUnknown = true;
                                    break;
                                }
                                try { Thread.sleep(1000); } catch (InterruptedException ignored) { break; }
                                continue;
                            } else if (st == -1) {
                                // Tolerate up to 5 transient Wi-Fi/busy blips instead of dropping live tracking!
                                consecutiveErrors++;
                                if (consecutiveErrors >= 5) {
                                    me.print.net.AppLog.log("IPP", "Lost job status after 5 retries jobId=" + activeJobId[0]);
                                    jobStateUnknown = true;
                                    break;
                                }
                                try { Thread.sleep(1000); } catch (InterruptedException ignored) { break; }
                                continue;
                            }
                            consecutiveErrors = 0;

                            PrintProgressMath.LiveSnapshot snap = PrintProgressMath.resolveLiveProgress(
                                    pollBasePct,
                                    attrs.impressionsCompleted, attrs.impressionsTotal,
                                    attrs.mediaSheetsCompleted, attrs.mediaSheetsTotal,
                                    attrs.kOctetsProcessed, attrs.kOctets,
                                    jobPageCount, isDuplexJob, attempt, maxAttempts);

                            if (st != lastLoggedState || snap.pageCompleted != lastLoggedDone) {
                                lastLoggedState = st;
                                lastLoggedDone = snap.pageCompleted;
                                me.print.net.AppLog.log("IPP", "Poll jobId=" + activeJobId[0]
                                        + " state=" + st
                                        + " imp=" + attrs.impressionsCompleted + "/" + attrs.impressionsTotal
                                        + " sheets=" + attrs.mediaSheetsCompleted + "/" + attrs.mediaSheetsTotal
                                        + " koct=" + attrs.kOctetsProcessed + "/" + attrs.kOctets
                                        + " -> " + snap.totalPct + "%");
                            }

                            String stageMsg;
                            if (jobPageCount > 1 && snap.hasRealCount && snap.pageCompleted > 0) {
                                currentTotalHeader[0] = "Total · Page " + snap.pageCompleted + " of " + snap.pageTotal;
                                stageMsg = "Printing page " + snap.pageCompleted + " of " + snap.pageTotal + "...";
                            } else if (st == IppClient.JOB_STATE_STOPPED) {
                                stageMsg = "Paused — check printer";
                            } else if (st == IppClient.JOB_STATE_PENDING || st == IppClient.JOB_STATE_HELD) {
                                stageMsg = "Waiting in queue on " + targetPrinter.getDisplayModel() + "...";
                            } else {
                                stageMsg = "Printing on " + targetPrinter.getDisplayModel() + "...";
                            }
                            updateProgressUi.accept(new int[]{snap.totalPct, snap.pageBarPct}, stageMsg);

                            // Keep dialog alive while printer is paused (Paper Out / Jam / Cover Open), up to 10 min cap
                            if (st == IppClient.JOB_STATE_STOPPED && stoppedTicks < 600) {
                                stoppedTicks++;
                            } else {
                                attempt++;
                            }
                            try { Thread.sleep(1000); } catch (InterruptedException ignored) { break; }
                        }
                    } else {
                        jobStateUnknown = true;
                    }
                }

                // If user cancelled while job was in flight, ensure Cancel-Job + state confirmation completes
                // before dismissing "Cancelling..." so we report the exact honest outcome.
                if (cancelled.get()) {
                    int jid = activeJobId[0];
                    String juri = activeJobUri[0];
                    boolean hasUri = juri != null && !juri.trim().isEmpty();
                    if ((jid > 0 || hasUri) && !cancelConfirmed.get()) {
                        mainHandler.post(() -> txtStage.setText("Cancelling..."));
                        if (cancelAttempted.compareAndSet(false, true)) {
                            cancelAndConfirm.apply(jid, hasUri ? juri : null);
                        } else {
                            try { cancelDoneLatch.await(7, java.util.concurrent.TimeUnit.SECONDS); }
                            catch (InterruptedException ignored) {}
                        }
                    }
                }

                final IppClient.PrintResult finalRes = res;
                final boolean finalCompleted = confirmedCompleted;
                final boolean finalUnknown = jobStateUnknown;
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    btnPrint.setEnabled(true);
                    if (progressDlg.isShowing()) {
                        try { progressDlg.dismiss(); } catch (Exception ignored) {}
                    }
                    activeProgressDlg = null;
                    if (cancelled.get()) {
                        boolean noJobCreated = activeJobId[0] <= 0 && activeJobUri[0].trim().isEmpty();
                        String msg = (cancelConfirmed.get() || noJobCreated)
                                ? "Print job canceled"
                                : "Could not cancel — printer may finish the current page. Press Stop on printer.";
                        me.print.net.AppLog.log("PRINT", "Cancel outcome: " + msg);
                        setStatusText(msg);
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    } else if (finalRes.ok && finalCompleted) {
                        me.print.net.AppLog.log("PRINT", "Completed jobId=" + activeJobId[0]);
                        setStatusText("100% · ✓ Print complete!");
                        Toast.makeText(this, "Print complete!", Toast.LENGTH_SHORT).show();
                    } else if (finalRes.ok && finalUnknown) {
                        me.print.net.AppLog.log("PRINT", "Submitted (state unknown) jobId=" + activeJobId[0]);
                        setStatusText("Job sent (completion not confirmed by printer)");
                        Toast.makeText(this, "Job sent — check printer display", Toast.LENGTH_LONG).show();
                    } else if (finalRes.ok) {
                        me.print.net.AppLog.log("PRINT", "Submitted (still printing) jobId=" + activeJobId[0]);
                        setStatusText("Job submitted — still printing on device");
                        Toast.makeText(this, "Job still processing on printer", Toast.LENGTH_LONG).show();
                    } else {
                        me.print.net.AppLog.log("PRINT", "Failed: " + finalRes.message);
                        setStatusText("✗ " + finalRes.message);
                        showPrinterErrorDialog(finalRes);
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    btnPrint.setEnabled(true);
                    if (progressDlg.isShowing()) {
                        try { progressDlg.dismiss(); } catch (Exception ignored) {}
                    }
                    activeProgressDlg = null;
                    if (cancelled.get() || e instanceof me.print.print.PwgRasterEncoder.EncodingCancelledException) {
                        String msg = "Print job canceled";
                        setStatusText(msg);
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    } else {
                        setStatusText("✗ Error: " + e.getMessage());
                    }
                });
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("state_pdf_page", currentPdfPage);
        outState.putInt("state_page_from", pageFrom);
        outState.putInt("state_page_to", pageTo);
        outState.putBoolean("state_range_init", rangeInitialized);
        outState.putInt("state_copies", copies);
        outState.putInt("state_active_photo", activePhotoIdx);
        outState.putInt("state_nup", photosPerPage);
        if (!photoItems.isEmpty()) {
            ArrayList<String> uriStrs = new ArrayList<>();
            ArrayList<Integer> rots = new ArrayList<>();
            ArrayList<Integer> cps = new ArrayList<>();
            boolean[] landscapes = new boolean[photoItems.size()];
            for (int i = 0; i < photoItems.size(); i++) {
                PhotoItem it = photoItems.get(i);
                uriStrs.add(it.uriString);
                rots.add(it.rotationDeg);
                cps.add(it.copies);
                landscapes[i] = it.landscapePage;
            }
            outState.putStringArrayList("state_photo_uris", uriStrs);
            outState.putIntegerArrayList("state_photo_rots", rots);
            outState.putIntegerArrayList("state_photo_copies", cps);
            outState.putBooleanArray("state_photo_landscapes", landscapes);
        }
        if (!isPdf && printCanvas != null) {
            outState.putFloat("state_cx", printCanvas.getCenterXNorm());
            outState.putFloat("state_cy", printCanvas.getCenterYNorm());
            outState.putFloat("state_wf", printCanvas.getWidthFrac());
        }
        if (tempUnlockedPdf != null && tempUnlockedPdf.exists()) {
            outState.putString("state_unlocked_pdf_path", tempUnlockedPdf.getAbsolutePath());
        }
        if (tempOfficePdf != null && tempOfficePdf.exists()) {
            outState.putString("state_office_pdf_path", tempOfficePdf.getAbsolutePath());
        }
    }

    @Override
    protected void onRestoreInstanceState(Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        currentPdfPage = savedInstanceState.getInt("state_pdf_page", currentPdfPage);
        pageFrom = savedInstanceState.getInt("state_page_from", pageFrom);
        pageTo = savedInstanceState.getInt("state_page_to", pageTo);
        rangeInitialized = savedInstanceState.getBoolean("state_range_init", rangeInitialized);
        copies = savedInstanceState.getInt("state_copies", copies);
        String unlockedPath = savedInstanceState.getString("state_unlocked_pdf_path", null);
        if (unlockedPath != null) {
            File restored = new File(unlockedPath);
            if (restored.exists()) {
                tempUnlockedPdf = restored;
                fileUri = Uri.fromFile(restored);
            }
        }
        String officePath = savedInstanceState.getString("state_office_pdf_path", null);
        if (officePath != null) {
            File restored = new File(officePath);
            if (restored.exists()) {
                tempOfficePdf = restored;
                fileUri = Uri.fromFile(restored);
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && (intent.getData() != null || intent.getStringExtra("uri") != null)) {
            recreate();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingAutoPrint && PrinterWifiHelper.isWifiConnected(this)) {
            pendingAutoPrint = false;
            executePrint();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        if (activeProgressDlg != null && activeProgressDlg.isShowing()) {
            try { activeProgressDlg.dismiss(); } catch (Exception ignored) {}
        }
        activeProgressDlg = null;
        if (activePasswordDlg != null && activePasswordDlg.isShowing()) {
            try { activePasswordDlg.dismiss(); } catch (Exception ignored) {}
        }
        activePasswordDlg = null;
        executor.shutdownNow();
        cancelExecutor.shutdownNow();
        // Keep unlocked/office temp PDF across rotation; wipe when leaving PrintActivity for real
        if (!isChangingConfigurations()) {
            PdfPasswordHelper.deleteQuietly(tempUnlockedPdf);
            tempUnlockedPdf = null;
            PdfPasswordHelper.deleteQuietly(tempOfficePdf);
            tempOfficePdf = null;
        }
        for (Bitmap t : thumbCache) {
            if (t != null && !t.isRecycled()) t.recycle();
        }
        thumbCache.clear();
    }
}
