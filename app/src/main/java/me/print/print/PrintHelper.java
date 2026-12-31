package me.print.print;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PrintManager;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class PrintHelper {

    public static final int PAPER_A4 = 0;
    public static final int PAPER_LETTER = 1;
    public static final int PAPER_4X6 = 2;

    public static class LayoutSpec {
        public int paper = PAPER_A4;
        public boolean borderless = false;
        public boolean cropToFill = false;
        public boolean grayscale = false;
    }

    public static int[] getPageSizePts(int paper) {
        // 1 pt = 1/72 inch
        switch (paper) {
            case PAPER_LETTER: return new int[]{612, 792};
            case PAPER_4X6: return new int[]{288, 432};
            case PAPER_A4:
            default: return new int[]{595, 842};
        }
    }

    public static int[] getPageSizePts(String mediaKeyword, int fallbackPaper) {
        PaperSizeMapper.PaperOption opt = PaperSizeMapper.resolveOption(mediaKeyword, fallbackPaper);
        return new int[]{opt.widthPts, opt.heightPts};
    }

    public static String getIppMediaKeyword(String mediaKeyword, int fallbackPaper) {
        PaperSizeMapper.PaperOption opt = PaperSizeMapper.resolveOption(mediaKeyword, fallbackPaper);
        return opt.keyword;
    }

    public static String getIppMediaKeyword(int paper) {
        switch (paper) {
            case PAPER_LETTER: return "na_letter_8.5x11in";
            case PAPER_4X6: return "na_index-4x6_4x6in";
            case PAPER_A4:
            default: return "iso_a4_210x297mm";
        }
    }

    public static PrintAttributes.MediaSize getAndroidMediaSize(int paper) {
        switch (paper) {
            case PAPER_LETTER: return PrintAttributes.MediaSize.NA_LETTER;
            case PAPER_4X6: return PrintAttributes.MediaSize.NA_INDEX_4X6;
            case PAPER_A4:
            default: return PrintAttributes.MediaSize.ISO_A4;
        }
    }

    public static Bitmap decodeBitmap(Context ctx, Uri uri, int maxDim) throws IOException {
        return ImageDecoder.decodeBitmap(
                ImageDecoder.createSource(ctx.getContentResolver(), uri),
                (decoder, info, source) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int big = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                    if (big > maxDim) {
                        decoder.setTargetSampleSize(Math.max(1, big / maxDim));
                    }
                }
        );
    }

    public static byte[] readUriBytes(Context ctx, Uri uri) throws IOException {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open selected file");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    public static String readExifDateLabel(Context ctx, Uri uri) {
        if (ctx != null && uri != null) {
            try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                if (is != null) {
                    android.media.ExifInterface exif = new android.media.ExifInterface(is);
                    String raw = exif.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL);
                    if (raw == null || raw.trim().isEmpty()) {
                        raw = exif.getAttribute(android.media.ExifInterface.TAG_DATETIME);
                    }
                    if (raw != null && raw.trim().length() >= 10) {
                        // EXIF format: "yyyy:MM:dd HH:mm:ss"
                        Date parsed = new SimpleDateFormat("yyyy:MM:dd", Locale.US)
                                .parse(raw.trim().substring(0, 10));
                        if (parsed != null) {
                            return new SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(parsed);
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        return new SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(new Date());
    }

    public static Bitmap applyPhotoEffects(Bitmap src, boolean autoCorrect, boolean sharpness, boolean printDate) {
        return applyPhotoEffects(src, autoCorrect, sharpness, printDate, null);
    }

    public static Bitmap applyPhotoEffects(Bitmap src, boolean autoCorrect, boolean sharpness,
                                           boolean printDate, String customDateLabel) {
        if (src == null || (!autoCorrect && !sharpness && !printDate)) return src;
        Bitmap out = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(out);
        if (autoCorrect) {
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            float contrast = 1.12f;
            float brightness = 6f;
            float t = (-0.5f * contrast + 0.5f) * 255f + brightness;
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix(new float[]{
                    contrast, 0, 0, 0, t,
                    0, contrast, 0, 0, t,
                    0, 0, contrast, 0, t,
                    0, 0, 0, 1, 0
            });
            p.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
            c.drawBitmap(src, 0, 0, p);
        }
        if (sharpness) {
            Bitmap sharpened = applySharpenKernel(out);
            if (sharpened != out) {
                out.recycle();
                out = sharpened;
                c = new Canvas(out);
            }
        }
        if (printDate) {
            String dateStr = (customDateLabel != null && !customDateLabel.trim().isEmpty())
                    ? customDateLabel.trim()
                    : new SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(new Date());
            float textSize = Math.max(20f, Math.min(src.getWidth(), src.getHeight()) * 0.035f);
            float pad = textSize * 0.7f;
            Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            stroke.setTextSize(textSize);
            stroke.setColor(Color.BLACK);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(Math.max(2f, textSize * 0.14f));
            stroke.setTextAlign(Paint.Align.RIGHT);
            Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            fill.setTextSize(textSize);
            fill.setColor(Color.rgb(255, 220, 120));
            fill.setTextAlign(Paint.Align.RIGHT);
            c.drawText(dateStr, out.getWidth() - pad, out.getHeight() - pad, stroke);
            c.drawText(dateStr, out.getWidth() - pad, out.getHeight() - pad, fill);
        }
        return out;
    }

    /**
     * Lightweight 3x3 spatial sharpen convolution (center=5, NSEW=-1) for crisp photo/text edges.
     * Falls back cleanly if bitmap is too large to duplicate safely.
     */
    private static Bitmap applySharpenKernel(Bitmap src) {
        if (src == null) return null;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w < 3 || h < 3 || (long) w * h > 8_000_000L) return src;
        try {
            int[] in = new int[w * h];
            int[] out = new int[w * h];
            src.getPixels(in, 0, w, 0, 0, w, h);
            System.arraycopy(in, 0, out, 0, in.length);
            for (int y = 1; y < h - 1; y++) {
                int row = y * w;
                for (int x = 1; x < w - 1; x++) {
                    int i = row + x;
                    int c = in[i];
                    int n = in[i - w];
                    int s = in[i + w];
                    int l = in[i - 1];
                    int r = in[i + 1];
                    int nr = clampByte(5 * ((c >> 16) & 0xFF) - ((n >> 16) & 0xFF) - ((s >> 16) & 0xFF) - ((l >> 16) & 0xFF) - ((r >> 16) & 0xFF));
                    int ng = clampByte(5 * ((c >> 8) & 0xFF) - ((n >> 8) & 0xFF) - ((s >> 8) & 0xFF) - ((l >> 8) & 0xFF) - ((r >> 8) & 0xFF));
                    int nb = clampByte(5 * (c & 0xFF) - (n & 0xFF) - (s & 0xFF) - (l & 0xFF) - (r & 0xFF));
                    // Blend 55% sharpened + 45% original to prevent harsh halo artifacts
                    int rr = (((c >> 16) & 0xFF) * 45 + nr * 55) / 100;
                    int gg = (((c >> 8) & 0xFF) * 45 + ng * 55) / 100;
                    int bb = ((c & 0xFF) * 45 + nb * 55) / 100;
                    out[i] = (c & 0xFF000000) | (rr << 16) | (gg << 8) | bb;
                }
            }
            Bitmap dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            dst.setPixels(out, 0, w, 0, 0, w, h);
            return dst;
        } catch (OutOfMemoryError oom) {
            return src;
        }
    }

    private static int clampByte(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    public static byte[] renderBitmapToJpegPlaced(Bitmap bmp, int pageW, int pageH, RectF destRect,
                                                  boolean borderless, boolean grayscale) throws IOException {
        return renderBitmapToJpegPlaced(bmp, pageW, pageH, destRect, borderless, grayscale, 0);
    }

    public static byte[] renderBitmapToJpegPlaced(Bitmap bmp, int pageW, int pageH, RectF destRect,
                                                  boolean borderless, boolean grayscale, int density) throws IOException {
        // Render at ~200 DPI (scale points 1/72 in -> pixels)
        float scale = 2.75f;
        int outW = Math.max(100, Math.round(pageW * scale));
        int outH = Math.max(100, Math.round(pageH * scale));

        Bitmap sheet = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(sheet);
        canvas.drawColor(Color.WHITE);

        float margin = borderless ? 0f : (24f * scale);
        RectF clip = new RectF(margin, margin, outW - margin, outH - margin);
        RectF scaledDest = new RectF(
                destRect.left * scale,
                destRect.top * scale,
                destRect.right * scale,
                destRect.bottom * scale
        );

        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        if (grayscale) {
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
            cm.setSaturation(0f);
            paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        }

        canvas.save();
        canvas.clipRect(clip);
        canvas.drawBitmap(bmp, null, scaledDest, paint);
        canvas.restore();

        if (density != 0) {
            PrintDensityHelper.applyToBitmapInPlace(sheet, density);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        sheet.compress(Bitmap.CompressFormat.JPEG, 92, out);
        sheet.recycle();
        return out.toByteArray();
    }

    public static Bitmap renderNupSheet(java.util.List<Bitmap> photos, int nUp, int pageW, int pageH,
                                        boolean borderless, boolean grayscale) {
        float scale = 2.75f;
        int outW = Math.max(100, Math.round(pageW * scale));
        int outH = Math.max(100, Math.round(pageH * scale));
        Bitmap sheet = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(sheet);
        canvas.drawColor(Color.WHITE);

        int cols = (nUp >= 4) ? 2 : 1;
        int rows = (nUp >= 4) ? 2 : (nUp == 2 ? 2 : 1);
        float margin = borderless ? 0f : (20f * scale);
        float gap = borderless ? 0f : (10f * scale);
        float cellW = (outW - margin * 2f - gap * (cols - 1)) / cols;
        float cellH = (outH - margin * 2f - gap * (rows - 1)) / rows;

        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        if (grayscale) {
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
            cm.setSaturation(0f);
            paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        }

        int count = Math.min(photos.size(), cols * rows);
        for (int i = 0; i < count; i++) {
            Bitmap b = photos.get(i);
            if (b == null) continue;
            int r = i / cols;
            int c = i % cols;
            float left = margin + c * (cellW + gap);
            float top = margin + r * (cellH + gap);
            float s = Math.min(cellW / b.getWidth(), cellH / b.getHeight());
            float w = b.getWidth() * s;
            float h = b.getHeight() * s;
            RectF dst = new RectF(
                    left + (cellW - w) / 2f,
                    top + (cellH - h) / 2f,
                    left + (cellW + w) / 2f,
                    top + (cellH + h) / 2f
            );
            canvas.drawBitmap(b, null, dst, paint);
        }
        return sheet;
    }

    public static java.util.List<Integer> parsePageRange(String spec, int totalPages) {
        java.util.LinkedHashSet<Integer> pages = new java.util.LinkedHashSet<>();
        if (spec == null || spec.trim().isEmpty() || "all".equalsIgnoreCase(spec.trim())) {
            for (int i = 0; i < totalPages; i++) pages.add(i);
            return new java.util.ArrayList<>(pages);
        }
        String[] parts = spec.split(",");
        for (String part : parts) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            try {
                if (p.contains("-")) {
                    String[] bounds = p.split("-");
                    if (bounds.length == 2) {
                        int a = Integer.parseInt(bounds[0].trim());
                        int b = Integer.parseInt(bounds[1].trim());
                        if (a > b) { int t = a; a = b; b = t; }
                        for (int k = a; k <= b; k++) {
                            if (k >= 1 && k <= totalPages) pages.add(k - 1);
                        }
                    }
                } else {
                    int k = Integer.parseInt(p);
                    if (k >= 1 && k <= totalPages) pages.add(k - 1);
                }
            } catch (Exception ignored) {}
        }
        if (pages.isEmpty()) {
            for (int i = 0; i < totalPages; i++) pages.add(i);
        }
        return new java.util.ArrayList<>(pages);
    }

    public static byte[] mergeImagesToPdf(java.util.List<byte[]> images) throws IOException {
        return mergeImagesToPdf(images, 0, 0);
    }

    public static byte[] mergeImagesToPdf(java.util.List<byte[]> images, int targetWPts, int targetHPts) throws IOException {
        PdfDocument doc = new PdfDocument();
        int pageNum = 1;
        for (byte[] data : images) {
            Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length);
            if (bmp == null) continue;
            int pw = targetWPts > 0 ? targetWPts : 595;
            int ph = targetHPts > 0 ? targetHPts : 842;
            if (targetWPts <= 0 && targetHPts <= 0 && bmp.getWidth() > bmp.getHeight()) {
                pw = 842;
                ph = 595;
            }
            PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pw, ph, pageNum++).create();
            PdfDocument.Page page = doc.startPage(info);
            Canvas c = page.getCanvas();
            c.drawColor(Color.WHITE);
            float scale = Math.min((float) pw / bmp.getWidth(), (float) ph / bmp.getHeight());
            float w = bmp.getWidth() * scale;
            float h = bmp.getHeight() * scale;
            RectF dst = new RectF((pw - w) / 2f, (ph - h) / 2f, (pw + w) / 2f, (ph + h) / 2f);
            c.drawBitmap(bmp, null, dst, new Paint(Paint.FILTER_BITMAP_FLAG));
            doc.finishPage(page);
            bmp.recycle();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.writeTo(out);
        doc.close();
        return out.toByteArray();
    }

    public static int getPdfPageCount(Context ctx, byte[] pdfBytes) throws IOException {
        java.io.File tmp = java.io.File.createTempFile("ipp_cnt_", ".pdf", ctx.getCacheDir());
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(pdfBytes);
            }
            ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
            android.graphics.pdf.PdfRenderer renderer = new android.graphics.pdf.PdfRenderer(pfd);
            int count = renderer.getPageCount();
            renderer.close();
            pfd.close();
            return count;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    public static byte[] extractPdfPages(Context ctx, byte[] pdfBytes, java.util.List<Integer> pageIndices) throws IOException {
        java.io.File tmp = java.io.File.createTempFile("ipp_slice_", ".pdf", ctx.getCacheDir());
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(pdfBytes);
            }
            ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
            android.graphics.pdf.PdfRenderer renderer = new android.graphics.pdf.PdfRenderer(pfd);
            PdfDocument outDoc = new PdfDocument();
            int total = renderer.getPageCount();
            int outNum = 1;
            for (int idx : pageIndices) {
                if (idx < 0 || idx >= total) continue;
                android.graphics.pdf.PdfRenderer.Page page = renderer.openPage(idx);
                int pwPts = page.getWidth();
                int phPts = page.getHeight();
                // Render at 2x for crisp text/diagrams
                Bitmap bmp = Bitmap.createBitmap(
                        Math.max(100, pwPts * 2),
                        Math.max(100, phPts * 2),
                        Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                page.close();

                PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pwPts, phPts, outNum++).create();
                PdfDocument.Page outPage = outDoc.startPage(info);
                Canvas c = outPage.getCanvas();
                c.drawColor(Color.WHITE);
                c.drawBitmap(bmp, null, new RectF(0, 0, pwPts, phPts), new Paint(Paint.FILTER_BITMAP_FLAG));
                outDoc.finishPage(outPage);
                bmp.recycle();
            }
            renderer.close();
            pfd.close();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            outDoc.writeTo(out);
            outDoc.close();
            return out.toByteArray();
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    public static byte[] renderPdfBytesToJpeg(Context ctx, byte[] pdfBytes, int pageIndex) throws IOException {
        return renderPdfBytesToJpeg(ctx, pdfBytes, pageIndex, 0);
    }

    public static byte[] renderPdfBytesToJpeg(Context ctx, byte[] pdfBytes, int pageIndex, int density) throws IOException {
        java.io.File tmp = java.io.File.createTempFile("ipp_pdf_", ".pdf", ctx.getCacheDir());
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(pdfBytes);
            }
            ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
            android.graphics.pdf.PdfRenderer renderer = new android.graphics.pdf.PdfRenderer(pfd);
            int idx = Math.max(0, Math.min(pageIndex, renderer.getPageCount() - 1));
            android.graphics.pdf.PdfRenderer.Page page = renderer.openPage(idx);
            int w = Math.max(100, Math.round(page.getWidth() * 2.5f));
            int h = Math.max(100, Math.round(page.getHeight() * 2.5f));
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
            page.close();
            renderer.close();
            pfd.close();

            if (density != 0) {
                PrintDensityHelper.applyToBitmapInPlace(bmp, density);
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out);
            bmp.recycle();
            return out.toByteArray();
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    public static byte[] renderBitmapToPdfPlaced(Bitmap bmp, int pageW, int pageH, RectF destRect,
                                                 boolean borderless, boolean grayscale) throws IOException {
        PdfDocument doc = new PdfDocument();
        PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pageW, pageH, 1).create();
        PdfDocument.Page page = doc.startPage(info);
        Canvas canvas = page.getCanvas();
        canvas.drawColor(Color.WHITE);

        float margin = borderless ? 0f : 24f;
        RectF clip = new RectF(margin, margin, pageW - margin, pageH - margin);

        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        if (grayscale) {
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
            cm.setSaturation(0f);
            paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        }

        canvas.save();
        canvas.clipRect(clip);
        canvas.drawBitmap(bmp, null, destRect, paint);
        canvas.restore();

        doc.finishPage(page);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.writeTo(out);
        doc.close();
        return out.toByteArray();
    }

    public static byte[] renderBitmapToPdf(Bitmap bmp, LayoutSpec spec) throws IOException {
        int[] sz = getPageSizePts(spec.paper);
        int pw = sz[0], ph = sz[1];
        // Auto-rotate page for landscape photos on photo/A4 paper
        if (bmp.getWidth() > bmp.getHeight() && pw < ph) {
            int tmp = pw;
            pw = ph;
            ph = tmp;
        }

        PdfDocument doc = new PdfDocument();
        PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pw, ph, 1).create();
        PdfDocument.Page page = doc.startPage(info);
        Canvas canvas = page.getCanvas();
        canvas.drawColor(Color.WHITE);

        float margin = spec.borderless ? 0f : 24f;
        RectF area = new RectF(margin, margin, pw - margin, ph - margin);

        float sx = area.width() / bmp.getWidth();
        float sy = area.height() / bmp.getHeight();
        float scale = spec.cropToFill ? Math.max(sx, sy) : Math.min(sx, sy);
        float w = bmp.getWidth() * scale;
        float h = bmp.getHeight() * scale;
        float x = area.centerX() - w / 2f;
        float y = area.centerY() - h / 2f;

        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        if (spec.grayscale) {
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
            cm.setSaturation(0f);
            paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        }

        canvas.save();
        canvas.clipRect(area);
        canvas.drawBitmap(bmp, null, new RectF(x, y, x + w, y + h), paint);
        canvas.restore();

        doc.finishPage(page);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.writeTo(out);
        doc.close();
        return out.toByteArray();
    }

    /**
     * Generates an Epson-style CMYK nozzle check & printhead diagnostic page as PDF bytes.
     */
    public static byte[] renderNozzleCheckPdf(String printerName) throws IOException {
        PdfDocument doc = new PdfDocument();
        PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(595, 842, 1).create();
        PdfDocument.Page page = doc.startPage(info);
        Canvas c = page.getCanvas();
        c.drawColor(Color.WHITE);

        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(Color.BLACK);
        text.setTextSize(18f);
        text.setFakeBoldText(true);
        c.drawText("My Epson Print — Nozzle Check Pattern", 40, 56, text);

        text.setFakeBoldText(false);
        text.setTextSize(11f);
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
        c.drawText("Printer: " + (printerName == null ? "Unknown" : printerName) + "   |   " + ts, 40, 78, text);
        c.drawText("If any stepped lines have gaps, run Head Cleaning from Printer Maintenance / Web Config.", 40, 96, text);

        int[] colors = new int[]{
                Color.rgb(0, 0, 0),       // Black
                Color.rgb(0, 174, 239),   // Cyan
                Color.rgb(236, 0, 140),   // Magenta
                Color.rgb(255, 210, 0)    // Yellow
        };
        String[] labels = new String[]{"BLACK (BK)", "CYAN (C)", "MAGENTA (M)", "YELLOW (Y)"};

        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        bar.setStrokeWidth(2.2f);
        float y = 140f;
        for (int i = 0; i < colors.length; i++) {
            text.setTextSize(12f);
            text.setFakeBoldText(true);
            text.setColor(Color.DKGRAY);
            c.drawText(labels[i], 40, y, text);

            bar.setColor(colors[i]);
            // Draw stepped diagonal nozzle grid
            for (int col = 0; col < 10; col++) {
                float sx = 140 + col * 40;
                for (int row = 0; row < 4; row++) {
                    float sy = y - 10 + row * 8;
                    c.drawLine(sx, sy, sx + 28, sy, bar);
                }
            }
            // Solid ink bar
            bar.setStyle(Paint.Style.FILL);
            c.drawRect(40, y + 32, 540, y + 52, bar);
            y += 110f;
        }

        // Bottom alignment crosshairs
        Paint line = new Paint();
        line.setColor(Color.BLACK);
        line.setStrokeWidth(1f);
        c.drawLine(40, 620, 555, 620, line);
        text.setColor(Color.BLACK);
        text.setFakeBoldText(false);
        text.setTextSize(11f);
        c.drawText("Fine Lines Check (should be continuous with no banding):", 40, 646, text);
        for (int i = 0; i < 6; i++) {
            float ly = 668 + i * 16;
            c.drawLine(40, ly, 555, ly, line);
        }

        doc.finishPage(page);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.writeTo(out);
        doc.close();
        return out.toByteArray();
    }

    public static void printViaAndroidManager(Context ctx, String jobName, byte[] pdfBytes, int paper, int copies) {
        PrintManager pm = (PrintManager) ctx.getSystemService(Context.PRINT_SERVICE);
        if (pm == null) return;
        PrintAttributes attrs = new PrintAttributes.Builder()
                .setMediaSize(getAndroidMediaSize(paper))
                .build();
        pm.print(jobName, new PrintDocumentAdapter() {
            @Override
            public void onLayout(PrintAttributes oldAttributes, PrintAttributes newAttributes,
                                 CancellationSignal cancellationSignal, LayoutResultCallback callback, Bundle extras) {
                PrintDocumentInfo info = new PrintDocumentInfo.Builder(jobName + ".pdf")
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                        .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                        .build();
                callback.onLayoutFinished(info, !newAttributes.equals(oldAttributes));
            }

            @Override
            public void onWrite(PageRange[] pages, ParcelFileDescriptor destination,
                                CancellationSignal cancellationSignal, WriteResultCallback callback) {
                try (OutputStream out = new FileOutputStream(destination.getFileDescriptor())) {
                    out.write(pdfBytes);
                    out.flush();
                    callback.onWriteFinished(new PageRange[]{PageRange.ALL_PAGES});
                } catch (Exception e) {
                    callback.onWriteFailed(e.getMessage());
                }
            }
        }, attrs);
    }
}
