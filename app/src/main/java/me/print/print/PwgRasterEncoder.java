package me.print.print;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal PWG Raster (image/pwg-raster, PWG 5102.4) encoder for multi-page
 * hardware 2-sided (duplex) printing on Epson EcoTank L6390 / L6460 over IPP.
 */
public class PwgRasterEncoder {
    private static final int HEADER_SIZE = 1796;
    private static final byte[] SYNC_RAS2 = new byte[]{'R', 'a', 'S', '2'};

    public static class EncodingCancelledException extends IOException {
        public EncodingCancelledException() {
            super("Encoding canceled by user");
        }
    }

    public interface PageProgress {
        void onPage(int current, int total);
    }

    /**
     * Renders the selected PDF pages into a single multi-page PWG Raster stream.
     *
     * @param dpi       Target raster resolution (150 recommended for fast, crisp duplex).
     * @param grayscale True for SGray (8-bit), false for sRGB (24-bit).
     * @param duplex    True if 2-sided printing is requested.
     * @param tumble    True for short-edge duplex, false for long-edge duplex.
     */
    public static byte[] encodePdfPages(Context ctx, byte[] pdfBytes, List<Integer> pageIndices,
                                        int dpi, boolean grayscale, boolean duplex, boolean tumble,
                                        PageProgress progress) throws IOException {
        return encodePdfPages(ctx, pdfBytes, pageIndices, dpi, grayscale, duplex, tumble, progress, null);
    }

    public static byte[] encodePdfPages(Context ctx, byte[] pdfBytes, List<Integer> pageIndices,
                                        int dpi, boolean grayscale, boolean duplex, boolean tumble,
                                        PageProgress progress, AtomicBoolean cancelled) throws IOException {
        File outFile = encodePdfPagesToFile(ctx, pdfBytes, pageIndices, dpi, grayscale, duplex, tumble, progress, cancelled);
        try (FileInputStream fis = new FileInputStream(outFile);
             ByteArrayOutputStream baos = new ByteArrayOutputStream((int) Math.min(outFile.length(), 4 * 1024 * 1024))) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = fis.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } finally {
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
        }
    }

    /**
     * Streams multi-page PWG Raster directly to a temp file to avoid OutOfMemoryError
     * on large PDFs. Caller is responsible for deleting the returned file.
     */
    public static File encodePdfPagesToFile(Context ctx, byte[] pdfBytes, List<Integer> pageIndices,
                                            int dpi, boolean grayscale, boolean duplex, boolean tumble,
                                            PageProgress progress, AtomicBoolean cancelled) throws IOException {
        return encodePdfPagesToFile(ctx, pdfBytes, pageIndices, dpi, grayscale, duplex, tumble,
                0, 0, "", progress, cancelled);
    }

    /**
     * Streams multi-page PWG Raster directly to a temp file to avoid OutOfMemoryError
     * on large PDFs. Scales pages to targetWidthPts x targetHeightPts when provided,
     * honors pwg-raster-document-sheet-back on duplex back pages, and uses PackBits RLE
     * repeat runs for compact uploads. Caller is responsible for deleting the returned file.
     */
    public static File encodePdfPagesToFile(Context ctx, byte[] pdfBytes, List<Integer> pageIndices,
                                            int dpi, boolean grayscale, boolean duplex, boolean tumble,
                                            int targetWidthPts, int targetHeightPts, String sheetBack,
                                            PageProgress progress, AtomicBoolean cancelled) throws IOException {
        return encodePdfPagesToFile(ctx, pdfBytes, pageIndices, dpi, grayscale, duplex, tumble,
                targetWidthPts, targetHeightPts, sheetBack, 0, progress, cancelled);
    }

    public static File encodePdfPagesToFile(Context ctx, byte[] pdfBytes, List<Integer> pageIndices,
                                            int dpi, boolean grayscale, boolean duplex, boolean tumble,
                                            int targetWidthPts, int targetHeightPts, String sheetBack,
                                            int density,
                                            PageProgress progress, AtomicBoolean cancelled) throws IOException {
        File tmp = File.createTempFile("pwg_pdf_", ".pdf", ctx.getCacheDir());
        File outFile = File.createTempFile("pwg_out_", ".pwg", ctx.getCacheDir());

        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(pdfBytes);
            }
            try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(outFile), 64 * 1024)) {
                out.write(SYNC_RAS2);
                ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
                PdfRenderer renderer = new PdfRenderer(pfd);
                int totalPdfPages = renderer.getPageCount();
                int totalSelected = pageIndices.size();
                float scale = dpi / 72f;
                String backMode = sheetBack == null ? "" : sheetBack.trim().toLowerCase();

                for (int i = 0; i < totalSelected; i++) {
                    if (cancelled != null && cancelled.get()) {
                        throw new EncodingCancelledException();
                    }
                    int pageIdx = pageIndices.get(i);
                    if (pageIdx < 0 || pageIdx >= totalPdfPages) continue;
                    if (progress != null) progress.onPage(i + 1, totalSelected);

                    PdfRenderer.Page page = renderer.openPage(pageIdx);
                    int srcW = Math.max(1, page.getWidth());
                    int srcH = Math.max(1, page.getHeight());
                    int outW = (targetWidthPts > 0) ? Math.max(8, Math.round(targetWidthPts * scale))
                            : Math.max(8, Math.round(srcW * scale));
                    int outH = (targetHeightPts > 0) ? Math.max(8, Math.round(targetHeightPts * scale))
                            : Math.max(8, Math.round(srcH * scale));
                    Bitmap bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(Color.WHITE);
                    Matrix fit = null;
                    if (targetWidthPts > 0 && targetHeightPts > 0) {
                        float fitScale = Math.min((float) outW / srcW, (float) outH / srcH);
                        float dx = (outW - srcW * fitScale) / 2f;
                        float dy = (outH - srcH * fitScale) / 2f;
                        fit = new Matrix();
                        fit.postScale(fitScale, fitScale);
                        fit.postTranslate(dx, dy);
                    } else {
                        fit = new Matrix();
                        fit.postScale(scale, scale);
                    }
                    page.render(bmp, null, fit, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                    page.close();

                    if (density != 0) {
                        PrintDensityHelper.applyToBitmapInPlace(bmp, density);
                    }

                    boolean isBack = duplex && (i % 2 == 1);
                    boolean rotate180 = isBack && (
                            ("rotated".equals(backMode) && !tumble)
                                    || ("manual-tumble".equals(backMode) && tumble));
                    if (rotate180) {
                        Matrix rm = new Matrix();
                        rm.postRotate(180f, bmp.getWidth() / 2f, bmp.getHeight() / 2f);
                        Bitmap rot = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), rm, false);
                        if (rot != bmp) {
                            bmp.recycle();
                            bmp = rot;
                        }
                    }

                    writePage(out, bmp, dpi, grayscale, duplex, tumble, totalSelected, cancelled);
                    bmp.recycle();
                }

                renderer.close();
                pfd.close();
                out.flush();
            }
            return outFile;
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
            throw e;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static void writePage(OutputStream out, Bitmap bmp, int dpi,
                                  boolean grayscale, boolean duplex, boolean tumble,
                                  int totalPages, AtomicBoolean cancelled) throws IOException {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int bitsPerColor = 8;
        int bytesPerPixel = grayscale ? 1 : 3;
        int bitsPerPixel = bytesPerPixel * 8;
        int bytesPerLine = w * bytesPerPixel;
        int colorSpace = grayscale ? 18 : 19; // 18 = SGray, 19 = sRGB

        // PWG Raster 1796-byte big-endian page header (PWG 5102.4 Table 1 / CUPS Raster v2)
        byte[] header = new byte[HEADER_SIZE];
        writeAscii(header, 0, 64, "PwgRaster");
        writeIntBE(header, 272, duplex ? 1 : 0); // Duplex (CUPS offset 272)
        writeIntBE(header, 276, dpi);            // HWResolution X (offset 276)
        writeIntBE(header, 280, dpi);            // HWResolution Y (offset 280)
        writeIntBE(header, 340, 1);              // NumCopies = 1 (offset 340)
        int ptW = Math.round(w * 72f / dpi);
        int ptH = Math.round(h * 72f / dpi);
        writeIntBE(header, 352, ptW);            // PageSize width in points (offset 352)
        writeIntBE(header, 356, ptH);            // PageSize height in points (offset 356)
        writeIntBE(header, 368, tumble ? 1 : 0); // Tumble (offset 368)
        writeIntBE(header, 372, w);              // Width in pixels
        writeIntBE(header, 376, h);              // Height in pixels
        writeIntBE(header, 384, bitsPerColor);   // BitsPerColor
        writeIntBE(header, 388, bitsPerPixel);   // BitsPerPixel
        writeIntBE(header, 392, bytesPerLine);   // BytesPerLine
        writeIntBE(header, 396, 0);              // ColorOrder = chunky (0)
        writeIntBE(header, 400, colorSpace);     // ColorSpace = sRGB (19) / SGray (18)
        writeIntBE(header, 420, bytesPerPixel);  // NumColors (1 = gray, 3 = RGB)
        writeIntBE(header, 452, totalPages);     // TotalPageCount (PWG offset 452)
        writeIntBE(header, 456, 1);              // CrossFeedTransform = 1 (offset 456)
        writeIntBE(header, 460, 1);              // FeedTransform = 1 (offset 460)

        out.write(header);

        // Encode scanlines using PWG PackBits RLE
        int[] rowPixels = new int[w];
        byte[] lineBytes = new byte[bytesPerLine];
        for (int y = 0; y < h; y++) {
            if ((y & 63) == 0 && cancelled != null && cancelled.get()) {
                throw new EncodingCancelledException();
            }
            bmp.getPixels(rowPixels, 0, w, 0, y, w, 1);
            if (grayscale) {
                for (int x = 0; x < w; x++) {
                    int px = rowPixels[x];
                    int r = (px >> 16) & 0xFF;
                    int g = (px >> 8) & 0xFF;
                    int b = px & 0xFF;
                    lineBytes[x] = (byte) ((r * 77 + g * 150 + b * 29) >> 8);
                }
            } else {
                int p = 0;
                for (int x = 0; x < w; x++) {
                    int px = rowPixels[x];
                    lineBytes[p++] = (byte) ((px >> 16) & 0xFF);
                    lineBytes[p++] = (byte) ((px >> 8) & 0xFF);
                    lineBytes[p++] = (byte) (px & 0xFF);
                }
            }
            // Line repeat count byte: 0 = line appears 1 time
            out.write(0);
            // Encode pixels using PWG PackBits RLE (repeat runs 0..127, literal runs 128..255)
            encodePackBitsRow(out, lineBytes, w, bytesPerPixel);
        }
    }

    /**
     * Encodes one scanline using PWG 5102.4 Section 4.3.2 PackBits compression:
     *   - Repeat run (1..128 pixels):  control byte = (rep - 1)   -> 0x00..0x7F, followed by 1 pixel
     *   - Literal run (2..128 pixels): control byte = (257 - lit) -> 0x81..0xFF, followed by lit pixels
     *   - Single isolated pixel:       encoded as repeat run of 1 (0x00)
     *   - 0x80 is reserved/no-op in PWG Raster and is never emitted.
     */
    public static void encodePackBitsRow(OutputStream out, byte[] lineBytes, int w, int bpp) throws IOException {
        int x = 0;
        while (x < w) {
            // Check for a repeat run of identical pixels (at least 2 consecutive pixels)
            int rep = 1;
            while (x + rep < w && rep < 128 && pixelsEqual(lineBytes, x, x + rep, bpp)) {
                rep++;
            }
            if (rep >= 2) {
                // Control byte 0..127 means repeat pixel (ctrl + 1) times
                out.write((byte) (rep - 1));
                out.write(lineBytes, x * bpp, bpp);
                x += rep;
                continue;
            }
            // Collect literal run until next repeat of >= 2 pixels or 128 pixels max
            int lit = 1;
            while (x + lit < w && lit < 128) {
                if (x + lit + 1 < w && pixelsEqual(lineBytes, x + lit, x + lit + 1, bpp)) {
                    break;
                }
                lit++;
            }
            if (lit == 1) {
                // Single isolated pixel: repeat 1x (0x00)
                out.write(0);
                out.write(lineBytes, x * bpp, bpp);
            } else {
                // Control byte for literal run (2..128) in PWG 5102.4 is (257 - lit) -> (0x81..0xFF)
                out.write((byte) (257 - lit));
                out.write(lineBytes, x * bpp, lit * bpp);
            }
            x += lit;
        }
    }

    private static boolean pixelsEqual(byte[] buf, int p1, int p2, int bpp) {
        int o1 = p1 * bpp;
        int o2 = p2 * bpp;
        for (int k = 0; k < bpp; k++) {
            if (buf[o1 + k] != buf[o2 + k]) return false;
        }
        return true;
    }

    private static void writeAscii(byte[] dst, int offset, int maxLen, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, dst, offset, Math.min(b.length, maxLen));
    }

    private static void writeIntBE(byte[] dst, int offset, int value) {
        dst[offset] = (byte) ((value >>> 24) & 0xFF);
        dst[offset + 1] = (byte) ((value >>> 16) & 0xFF);
        dst[offset + 2] = (byte) ((value >>> 8) & 0xFF);
        dst[offset + 3] = (byte) (value & 0xFF);
    }
}
