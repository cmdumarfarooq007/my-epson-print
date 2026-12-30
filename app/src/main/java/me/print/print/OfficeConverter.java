package me.print.print;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Lightweight 100% offline, zero-external-dependency converter for modern Office Open XML
 * documents (.docx, .xlsx, .pptx) rendered onto Android PdfDocument A4 pages.
 * Legacy binary formats (.doc, .xls, .ppt) are detected cleanly so the UI can offer
 * "Open in another app to print" without crashing or printing garbled text.
 */
public final class OfficeConverter {
    public static final String MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    public static final String MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    public static final String MIME_PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation";
    public static final String MIME_DOC = "application/msword";
    public static final String MIME_XLS = "application/vnd.ms-excel";
    public static final String MIME_PPT = "application/vnd.ms-powerpoint";

    public static class UnsupportedOfficeException extends IOException {
        public UnsupportedOfficeException(String message) {
            super(message);
        }
    }

    public static class TextBlock {
        public final String text;
        public final boolean heading;
        public final boolean pageBreakAfter;

        public TextBlock(String text, boolean heading, boolean pageBreakAfter) {
            this.text = text == null ? "" : text;
            this.heading = heading;
            this.pageBreakAfter = pageBreakAfter;
        }
    }

    private OfficeConverter() {}

    public static boolean isOfficeMimeOrName(String mime, String nameOrUri) {
        String m = mime == null ? "" : mime.toLowerCase();
        String s = nameOrUri == null ? "" : nameOrUri.toLowerCase();
        return m.equals(MIME_DOCX) || m.equals(MIME_XLSX) || m.equals(MIME_PPTX)
                || m.equals(MIME_DOC) || m.equals(MIME_XLS) || m.equals(MIME_PPT)
                || s.endsWith(".docx") || s.endsWith(".xlsx") || s.endsWith(".pptx")
                || s.endsWith(".doc") || s.endsWith(".xls") || s.endsWith(".ppt");
    }

    public static boolean isLegacyBinaryOffice(String mime, String nameOrUri) {
        String m = mime == null ? "" : mime.toLowerCase();
        String s = nameOrUri == null ? "" : nameOrUri.toLowerCase();
        return m.equals(MIME_DOC) || m.equals(MIME_XLS) || m.equals(MIME_PPT)
                || (s.endsWith(".doc") && !s.endsWith(".docx"))
                || (s.endsWith(".xls") && !s.endsWith(".xlsx"))
                || (s.endsWith(".ppt") && !s.endsWith(".pptx"));
    }

    public static File convertToTempPdf(Context ctx, Uri uri, String mime) throws IOException {
        String resolvedMime = mime;
        if (resolvedMime == null || resolvedMime.isEmpty()) {
            try { resolvedMime = ctx.getContentResolver().getType(uri); } catch (Exception ignored) {}
        }
        String uriStr = uri.toString();
        if (isLegacyBinaryOffice(resolvedMime, uriStr)) {
            me.print.net.AppLog.log("OFFICE", "Rejected legacy binary format mime=" + resolvedMime);
            throw new UnsupportedOfficeException(
                    "Legacy binary Office format (.doc/.xls/.ppt) isn't supported directly. Open it in another app to print.");
        }

        Map<String, String> entries = new HashMap<>();
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) throw new IOException("Could not read document");
            try (ZipInputStream zis = new ZipInputStream(is)) {
                ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    String name = ze.getName();
                    if (name.endsWith(".xml") && (name.equals("word/document.xml")
                            || name.equals("xl/sharedStrings.xml")
                            || name.startsWith("xl/worksheets/sheet")
                            || name.startsWith("ppt/slides/slide"))) {
                        entries.put(name, readUtf8(zis));
                    }
                    zis.closeEntry();
                }
            }
        } catch (UnsupportedOfficeException uoe) {
            throw uoe;
        } catch (Exception e) {
            me.print.net.AppLog.log("OFFICE", "Read failed mime=" + resolvedMime + ": " + e.getMessage());
            throw new UnsupportedOfficeException(
                    "Could not read this Office file. Try opening it in another app to print.");
        }

        List<TextBlock> blocks = extractBlocks(entries);
        if (blocks.isEmpty()) {
            me.print.net.AppLog.log("OFFICE", "No text blocks extracted mime=" + resolvedMime);
            throw new UnsupportedOfficeException(
                    "This Office document has no printable text layout we can convert locally.");
        }
        me.print.net.AppLog.log("OFFICE", "Converted mime=" + resolvedMime + " blocks=" + blocks.size());
        return renderBlocksToPdf(ctx, blocks);
    }

    /**
     * Pure XML-to-TextBlock extractor for unit testing without Android framework.
     */
    public static List<TextBlock> extractBlocks(Map<String, String> xmlEntries) {
        if (xmlEntries == null || xmlEntries.isEmpty()) return Collections.emptyList();
        if (xmlEntries.containsKey("word/document.xml")) {
            return parseDocxBlocks(xmlEntries.get("word/document.xml"));
        }
        if (xmlEntries.containsKey("xl/sharedStrings.xml") || hasPrefix(xmlEntries, "xl/worksheets/sheet")) {
            List<String> shared = parseXlsxSharedStrings(xmlEntries.get("xl/sharedStrings.xml"));
            List<TextBlock> all = new ArrayList<>();
            List<String> sheets = sortedKeysWithPrefix(xmlEntries, "xl/worksheets/sheet");
            for (int i = 0; i < sheets.size(); i++) {
                all.add(new TextBlock("Sheet " + (i + 1), true, false));
                all.addAll(parseXlsxSheetBlocks(xmlEntries.get(sheets.get(i)), shared));
                if (i < sheets.size() - 1) all.add(new TextBlock("", false, true));
            }
            return all;
        }
        if (hasPrefix(xmlEntries, "ppt/slides/slide")) {
            List<TextBlock> all = new ArrayList<>();
            List<String> slides = sortedKeysWithPrefix(xmlEntries, "ppt/slides/slide");
            for (int i = 0; i < slides.size(); i++) {
                all.add(new TextBlock("Slide " + (i + 1), true, false));
                all.addAll(parsePptxSlideBlocks(xmlEntries.get(slides.get(i))));
                if (i < slides.size() - 1) all.add(new TextBlock("", false, true));
            }
            return all;
        }
        return Collections.emptyList();
    }

    public static List<TextBlock> parseDocxBlocks(String xml) {
        List<TextBlock> out = new ArrayList<>();
        if (xml == null || xml.isEmpty()) return out;
        Pattern pPat = Pattern.compile("<w:p\\b[^>]*?(?<!/)>.*?</w:p>", Pattern.DOTALL);
        Pattern tokenPat = Pattern.compile("<w:t(?:\\s[^>]*)?>(.*?)</w:t>|<w:br\\b[^>]*/>|<w:tab\\b[^>]*/>", Pattern.DOTALL);
        Matcher pm = pPat.matcher(xml);
        while (pm.find()) {
            String pXml = pm.group();
            boolean isHeading = pXml.contains("pStyle w:val=\"Heading")
                    || pXml.contains("pStyle w:val=\"Title")
                    || pXml.contains("pStyle w:val=\"heading");
            boolean pageBreak = pXml.contains("w:type=\"page\"");
            StringBuilder line = new StringBuilder();
            Matcher tm = tokenPat.matcher(pXml);
            while (tm.find()) {
                String tok = tm.group();
                if (tok.startsWith("<w:br")) {
                    line.append('\n');
                } else if (tok.startsWith("<w:tab")) {
                    line.append("    ");
                } else {
                    line.append(unescapeXml(tm.group(1)));
                }
            }
            String txt = line.toString().trim();
            if (!txt.isEmpty() || pageBreak) {
                for (String sub : txt.split("\n")) {
                    String s = sub.trim();
                    if (!s.isEmpty()) out.add(new TextBlock(s, isHeading, false));
                }
                if (pageBreak) out.add(new TextBlock("", false, true));
            }
        }
        return out;
    }

    public static List<String> parseXlsxSharedStrings(String xml) {
        List<String> out = new ArrayList<>();
        if (xml == null || xml.isEmpty()) return out;
        Pattern siPat = Pattern.compile("<si[^>]*>(.*?)</si>", Pattern.DOTALL);
        Pattern tPat = Pattern.compile("<t[^>]*>(.*?)</t>", Pattern.DOTALL);
        Matcher sm = siPat.matcher(xml);
        while (sm.find()) {
            StringBuilder sb = new StringBuilder();
            Matcher tm = tPat.matcher(sm.group(1));
            while (tm.find()) sb.append(unescapeXml(tm.group(1)));
            out.add(sb.toString());
        }
        return out;
    }

    public static List<TextBlock> parseXlsxSheetBlocks(String xml, List<String> sharedStrings) {
        List<TextBlock> out = new ArrayList<>();
        if (xml == null || xml.isEmpty()) return out;
        Pattern rowPat = Pattern.compile("<row[^>]*>(.*?)</row>", Pattern.DOTALL);
        Pattern cellPat = Pattern.compile("<c\\b([^>]*?)(?<!/)>(.*?)</c>", Pattern.DOTALL);
        Pattern valPat = Pattern.compile("<v[^>]*>(.*?)</v>", Pattern.DOTALL);
        Pattern tPat = Pattern.compile("<t[^>]*>(.*?)</t>", Pattern.DOTALL);
        Matcher rm = rowPat.matcher(xml);
        while (rm.find()) {
            List<String> cols = new ArrayList<>();
            Matcher cm = cellPat.matcher(rm.group(1));
            while (cm.find()) {
                String attrs = cm.group(1);
                String body = cm.group(2);
                String raw = "";
                Matcher vm = valPat.matcher(body);
                if (vm.find()) {
                    raw = unescapeXml(vm.group(1)).trim();
                    if (attrs.contains("t=\"s\"") && sharedStrings != null) {
                        try {
                            int idx = Integer.parseInt(raw);
                            if (idx >= 0 && idx < sharedStrings.size()) raw = sharedStrings.get(idx);
                        } catch (Exception ignored) {}
                    } else if (attrs.contains("t=\"b\"")) {
                        raw = "1".equals(raw) ? "TRUE" : "FALSE";
                    }
                } else if (attrs.contains("t=\"inlineStr\"")) {
                    StringBuilder sb = new StringBuilder();
                    Matcher tm = tPat.matcher(body);
                    while (tm.find()) sb.append(unescapeXml(tm.group(1)));
                    raw = sb.toString().trim();
                }
                if (!raw.isEmpty()) cols.add(raw);
            }
            if (!cols.isEmpty()) {
                out.add(new TextBlock(String.join("  |  ", cols), false, false));
            }
        }
        return out;
    }

    public static List<TextBlock> parsePptxSlideBlocks(String xml) {
        List<TextBlock> out = new ArrayList<>();
        if (xml == null || xml.isEmpty()) return out;
        Pattern pPat = Pattern.compile("<a:p[^>]*>(.*?)</a:p>", Pattern.DOTALL);
        Pattern tPat = Pattern.compile("<a:t[^>]*>(.*?)</a:t>", Pattern.DOTALL);
        Matcher pm = pPat.matcher(xml);
        while (pm.find()) {
            StringBuilder line = new StringBuilder();
            Matcher tm = tPat.matcher(pm.group(1));
            while (tm.find()) line.append(unescapeXml(tm.group(1)));
            String txt = line.toString().trim();
            if (!txt.isEmpty()) out.add(new TextBlock(txt, false, false));
        }
        return out;
    }

    private static File renderBlocksToPdf(Context ctx, List<TextBlock> blocks) throws IOException {
        final int pageW = 595; // A4 @ 72dpi
        final int pageH = 842;
        final float margin = 42f;
        final float maxW = pageW - margin * 2f;

        Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bodyPaint.setColor(Color.BLACK);
        bodyPaint.setTextSize(11f);
        bodyPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));

        Paint headPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        headPaint.setColor(Color.parseColor("#002B80"));
        headPaint.setTextSize(15f);
        headPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        PdfDocument doc = new PdfDocument();
        int pageNum = 1;
        PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create());
        Canvas canvas = page.getCanvas();
        canvas.drawColor(Color.WHITE);
        float y = margin + 16f;

        for (int bi = 0; bi < blocks.size(); bi++) {
            TextBlock block = blocks.get(bi);
            Paint paint = block.heading ? headPaint : bodyPaint;
            float lineH = block.heading ? 22f : 16f;
            List<String> lines = wrapText(block.text, paint, maxW);
            for (String line : lines) {
                if (y + lineH > pageH - margin) {
                    doc.finishPage(page);
                    pageNum++;
                    page = doc.startPage(new PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create());
                    canvas = page.getCanvas();
                    canvas.drawColor(Color.WHITE);
                    y = margin + 16f;
                }
                canvas.drawText(line, margin, y, paint);
                y += lineH;
            }
            y += block.heading ? 6f : 4f;
            if (block.pageBreakAfter && bi < blocks.size() - 1) {
                doc.finishPage(page);
                pageNum++;
                page = doc.startPage(new PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create());
                canvas = page.getCanvas();
                canvas.drawColor(Color.WHITE);
                y = margin + 16f;
            }
        }
        doc.finishPage(page);

        File dir = new File(ctx.getCacheDir(), "office_pdf");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, "office_" + System.currentTimeMillis() + ".pdf");
        try (FileOutputStream fos = new FileOutputStream(out)) {
            doc.writeTo(fos);
        } finally {
            doc.close();
        }
        return out;
    }

    private static List<String> wrapText(String text, Paint paint, float maxW) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            lines.add("");
            return lines;
        }
        String[] words = text.split("\\s+");
        StringBuilder cur = new StringBuilder();
        for (String w : words) {
            String candidate = cur.length() == 0 ? w : (cur + " " + w);
            if (paint.measureText(candidate) <= maxW) {
                cur.setLength(0);
                cur.append(candidate);
            } else {
                if (cur.length() > 0) lines.add(cur.toString());
                cur.setLength(0);
                if (paint.measureText(w) <= maxW) {
                    cur.append(w);
                } else {
                    StringBuilder chunk = new StringBuilder();
                    for (int ci = 0; ci < w.length(); ci++) {
                        char ch = w.charAt(ci);
                        String cand = chunk.toString() + ch;
                        if (chunk.length() > 0 && paint.measureText(cand) > maxW) {
                            lines.add(chunk.toString());
                            chunk.setLength(0);
                        }
                        chunk.append(ch);
                    }
                    cur.append(chunk);
                }
            }
        }
        if (cur.length() > 0) lines.add(cur.toString());
        return lines;
    }

    private static boolean hasPrefix(Map<String, String> map, String prefix) {
        for (String k : map.keySet()) {
            if (k.startsWith(prefix)) return true;
        }
        return false;
    }

    private static List<String> sortedKeysWithPrefix(Map<String, String> map, String prefix) {
        List<String> out = new ArrayList<>();
        for (String k : map.keySet()) {
            if (k.startsWith(prefix) && k.endsWith(".xml")) out.add(k);
        }
        Collections.sort(out, (a, b) -> {
            int na = trailingNumber(a);
            int nb = trailingNumber(b);
            return na != nb ? Integer.compare(na, nb) : a.compareTo(b);
        });
        return out;
    }

    private static int trailingNumber(String s) {
        Matcher m = Pattern.compile("(\\d+)\\.xml$").matcher(s);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static String unescapeXml(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'");
    }

    private static String readUtf8(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
