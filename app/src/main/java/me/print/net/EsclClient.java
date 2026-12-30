package me.print.net;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import me.print.model.PrinterInfo;

/**
 * eSCL (AirScan) client supporting Epson EcoTank L6460 / L6390 Flatbed & ADF with:
 * - Full HTTP/HTTPS port auto-probing (80 / 443 / 8080)
 * - Live scan progress callbacks (0-100%)
 * - Guaranteed HTTP DELETE cleanup of the scan job in finally{} so the printer
 *   never stays locked/busy after a scan completes or fails!
 */
public class EsclClient {

    public interface ScanProgress {
        void onProgress(int percent, String stage);
    }

    public static class ScanOptions {
        public String inputSource = "Platen";
        public String colorMode = "RGB24";
        public int resolutionDpi = 300;
        public String format = "image/jpeg";
        public boolean isA4 = true;
        public int regionWidthPx = 0;  // 300-DPI reference px (optional override for Legal/A5/4x6/Auto)
        public int regionHeightPx = 0;
        public boolean duplex = false;
    }

    public static class ScanCapabilities {
        public boolean available = false;
        public boolean hasPlaten = true;
        public boolean hasAdf = false;
        public boolean supportsAdfDuplex = false;
        public String makeAndModel = "";
        public String version = "";
        public int maxWidth = 0;
        public int maxHeight = 0;
        public int workingPort = 80;
        public boolean workingTls = false;
        public List<String> documentFormats = new ArrayList<>();
        public List<String> colorModes = new ArrayList<>();
        public List<Integer> discreteResolutions = new ArrayList<>();
        public String error = null;
    }

    /**
     * Picks requested option if advertised by scanner, otherwise falls back to preferred default or first supported.
     */
    public static String chooseBestOption(String requested, List<String> supported, String fallback) {
        if (supported == null || supported.isEmpty()) {
            return requested != null ? requested : fallback;
        }
        for (String s : supported) {
            if (s.equalsIgnoreCase(requested)) return s;
        }
        for (String s : supported) {
            if (s.equalsIgnoreCase(fallback)) return s;
        }
        return supported.get(0);
    }

    /**
     * Picks the nearest DPI advertised by the scanner's DiscreteResolutions list.
     */
    public static int chooseNearestDpi(int requestedDpi, List<Integer> supported) {
        if (supported == null || supported.isEmpty()) return requestedDpi;
        int best = supported.get(0);
        int bestDiff = Math.abs(best - requestedDpi);
        for (int dpi : supported) {
            int diff = Math.abs(dpi - requestedDpi);
            if (diff < bestDiff || (diff == bestDiff && dpi > best)) {
                best = dpi;
                bestDiff = diff;
            }
        }
        return best;
    }

    public static String buildScanXml(String version, boolean includeRegions, boolean includeIntent,
                                      int width, int height, String source, String colorMode,
                                      int dpi, String format) {
        return buildScanXml(version, includeRegions, includeIntent, width, height, source, colorMode, dpi, format, false);
    }

    public static String buildScanXml(String version, boolean includeRegions, boolean includeIntent,
                                      int width, int height, String source, String colorMode,
                                      int dpi, String format, boolean duplex) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
                .append("<scan:ScanSettings xmlns:pwg=\"http://www.pwg.org/schemas/2010/12/sm\" ")
                .append("xmlns:scan=\"http://schemas.hp.com/imaging/escl/2011/05/03\">")
                .append("<pwg:Version>").append(version).append("</pwg:Version>");
        if (includeIntent) {
            sb.append("<scan:Intent>").append("application/pdf".equals(format) ? "Document" : "Photo").append("</scan:Intent>");
        }
        if (includeRegions) {
            sb.append("<pwg:ScanRegions><pwg:ScanRegion>")
                    .append("<pwg:ContentRegionUnits>escl:ThreeHundredthsOfInches</pwg:ContentRegionUnits>")
                    .append("<pwg:XOffset>0</pwg:XOffset><pwg:YOffset>0</pwg:YOffset>")
                    .append("<pwg:Width>").append(width).append("</pwg:Width>")
                    .append("<pwg:Height>").append(height).append("</pwg:Height>")
                    .append("</pwg:ScanRegion></pwg:ScanRegions>");
        }
        sb.append("<scan:InputSource>").append(source).append("</scan:InputSource>");
        if (duplex && "Feeder".equalsIgnoreCase(source)) {
            sb.append("<scan:Duplex>true</scan:Duplex>");
        }
        sb.append("<scan:ColorMode>").append(colorMode).append("</scan:ColorMode>")
                .append("<scan:XResolution>").append(dpi).append("</scan:XResolution>")
                .append("<scan:YResolution>").append(dpi).append("</scan:YResolution>")
                .append("<pwg:DocumentFormat>").append(format).append("</pwg:DocumentFormat>")
                .append("</scan:ScanSettings>");
        return sb.toString();
    }

    public static ScanCapabilities getCapabilities(PrinterInfo printer) {
        ScanCapabilities caps = new ScanCapabilities();
        String savedPath = normalizePath(printer.esclPath);
        String[] paths = "/eSCL".equalsIgnoreCase(savedPath)
                ? new String[]{"/eSCL"}
                : new String[]{savedPath, "/eSCL"};
        int[] ports = new int[]{printer.esclPort, 80, 443, 443, 80, 8080, 8080};
        boolean[] tlsFlags = new boolean[]{printer.esclUseTls, false, true, false, true, false, true};

        String lastErr = null;
        for (String path : paths) {
            for (int i = 0; i < ports.length; i++) {
                String scheme = tlsFlags[i] ? "https" : "http";
                String url = scheme + "://" + printer.host + ":" + ports[i] + path + "/ScannerCapabilities";
                try {
                    HttpResult res = httpGetWithUpgrade(url, printer.getUniqueKey(), 3500, 4500);
                    if (res.body != null && !res.body.isEmpty()) {
                        caps.available = true;
                        caps.workingPort = res.finalPort > 0 ? res.finalPort : ports[i];
                        caps.workingTls = res.finalTls;
                        printer.esclPath = path;
                        parseCapabilities(res.body, caps);
                        AppLog.log("eSCL", "Caps OK at " + url + " (v" + caps.version + ", adf=" + caps.hasAdf + ", duplex=" + caps.supportsAdfDuplex + ")");
                        return caps;
                    }
                } catch (Exception e) {
                    lastErr = e.getMessage();
                    AppLog.log("eSCL", "Probe failed " + url + ": " + lastErr);
                }
            }
        }
        caps.error = lastErr != null ? lastErr : "eSCL scanner not reachable";
        return caps;
    }

    public static byte[] scanOnce(PrinterInfo printer, ScanOptions opts) throws IOException {
        List<byte[]> pages = scanAllPages(printer, opts, null);
        if (pages.isEmpty()) throw new IOException("No pages returned by scanner");
        return pages.get(0);
    }

    public static List<byte[]> scanAllPages(PrinterInfo printer, ScanOptions opts) throws IOException {
        return scanAllPages(printer, opts, null);
    }

    public static class ScanCancelledException extends IOException {
        public ScanCancelledException() {
            super("Scan canceled by user");
        }
    }

    public static void abortConnection(AtomicReference<HttpURLConnection> ref) {
        if (ref == null) return;
        HttpURLConnection conn = ref.getAndSet(null);
        if (conn != null) {
            try { conn.disconnect(); } catch (Exception ignored) {}
        }
    }

    public static List<byte[]> scanAllPages(PrinterInfo printer, ScanOptions opts, ScanProgress progress) throws IOException {
        return scanAllPages(printer, opts, progress, null, null);
    }

    public static List<byte[]> scanAllPages(PrinterInfo printer, ScanOptions opts, ScanProgress progress,
                                            AtomicBoolean cancelled,
                                            AtomicReference<HttpURLConnection> activeConn) throws IOException {
        try {
            return scanAllPagesDirect(printer, opts, true, progress, cancelled, activeConn);
        } catch (ScanCancelledException sce) {
            throw sce;
        } catch (IOException err) {
            if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
            String msg = err.getMessage() == null ? "" : err.getMessage();
            boolean shouldReprobe = (err instanceof java.net.ConnectException)
                    || (err instanceof java.net.SocketTimeoutException)
                    || msg.contains("HTTP 404");
            if (!shouldReprobe) throw err;
            if (progress != null) progress.onProgress(10, "Finding scanner endpoint...");
            ScanCapabilities caps = getCapabilities(printer);
            if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
            if (caps.available) {
                printer.esclPort = caps.workingPort;
                printer.esclUseTls = caps.workingTls;
                return scanAllPagesDirect(printer, opts, false, progress, cancelled, activeConn);
            }
            throw err;
        }
    }

    private static List<byte[]> scanAllPagesDirect(PrinterInfo printer, ScanOptions opts,
                                                   boolean allowUpgrade, ScanProgress progress,
                                                   AtomicBoolean cancelled,
                                                   AtomicReference<HttpURLConnection> activeConn) throws IOException {
        if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
        if (progress != null) progress.onProgress(15, "Starting scan job...");
        String base = printer.getEsclBaseUrl();

        // Read scanner capabilities once (skip re-probe after HTTP 426 TLS upgrade so HTTPS isn't overwritten back to HTTP)
        ScanCapabilities caps = allowUpgrade ? getCapabilities(printer) : new ScanCapabilities();
        if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
        if (allowUpgrade && caps.available) {
            printer.esclPort = caps.workingPort;
            printer.esclUseTls = caps.workingTls;
            base = printer.getEsclBaseUrl();
        }
        int width = opts.regionWidthPx > 0 ? opts.regionWidthPx : (opts.isA4 ? 2480 : 2550);
        int height = opts.regionHeightPx > 0 ? opts.regionHeightPx : (opts.isA4 ? 3507 : 3300);
        if (opts.regionWidthPx < 0 && caps.maxWidth > 0) width = caps.maxWidth;
        if (opts.regionHeightPx < 0 && caps.maxHeight > 0) height = caps.maxHeight;
        if (caps.maxWidth > 0) width = Math.min(width, caps.maxWidth);
        if (caps.maxHeight > 0) height = Math.min(height, caps.maxHeight);
        String ver = (caps.version != null && !caps.version.isEmpty()) ? caps.version : "2.63";
        String bestFormat = chooseBestOption(opts.format, caps.documentFormats, "image/jpeg");
        String bestColor = chooseBestOption(opts.colorMode, caps.colorModes, "RGB24");
        int bestDpi = chooseNearestDpi(opts.resolutionDpi, caps.discreteResolutions);

        boolean useDuplex = opts.duplex && "Feeder".equalsIgnoreCase(opts.inputSource) && caps.supportsAdfDuplex;
        // Build progressively simpler eSCL payloads so Epson L6390/L6460 firmware accepts at least one
        String[] payloads = new String[]{
                // 1. Negotiated from /ScannerCapabilities (advertised Version, Format, ColorMode, DPI)
                buildScanXml(ver, true, true, width, height, opts.inputSource, bestColor, bestDpi, bestFormat, useDuplex),
                // 2. eSCL 2.0 with ScanRegions, NO Intent
                buildScanXml("2.0", true, false, width, height, opts.inputSource, bestColor, bestDpi, bestFormat, useDuplex),
                // 3. eSCL 2.0 minimal, NO ScanRegions, negotiated format
                buildScanXml("2.0", false, false, width, height, opts.inputSource, bestColor, bestDpi, bestFormat, useDuplex),
                // 4. Baseline safe: eSCL 2.63, RGB24, nearest 300 DPI, image/jpeg
                buildScanXml("2.63", true, false, width, height, opts.inputSource, "RGB24",
                        chooseNearestDpi(300, caps.discreteResolutions), "image/jpeg", false),
                // 5. Ultra-minimal: eSCL 2.0, RGB24, nearest 150 DPI, image/jpeg (no regions)
                buildScanXml("2.0", false, false, width, height, opts.inputSource, "RGB24",
                        chooseNearestDpi(150, caps.discreteResolutions), "image/jpeg", false)
        };

        PostResult pr = null;
        int code = 0;
        String location = null;
        for (int attempt = 0; attempt < payloads.length; attempt++) {
            if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
            if (attempt == 1) {
                if (progress != null) progress.onProgress(18, "Clearing stale scan session...");
                clearStaleJobs(printer, base);
            }
            pr = postScanJob(base + "/ScanJobs", payloads[attempt], printer.getUniqueKey(), activeConn);
            if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
            code = pr.code;
            location = pr.location;
            AppLog.log("eSCL", "POST /ScanJobs attempt=" + (attempt + 1) + " src=" + opts.inputSource
                    + " " + bestColor + " " + bestDpi + "dpi " + bestFormat + " -> HTTP " + code);
            if (code == 201 || code == 200 || code == 426) break;
            // Advance to simpler payload on 409 (conflict), 400/415/422 (bad/unsupported XML), or 500
            if (code != 409 && code != 400 && code != 415 && code != 422 && code != 500) break;
        }

        if (allowUpgrade && code == 426 && !printer.esclUseTls) {
            printer.esclUseTls = true;
            try {
                return scanAllPagesDirect(printer, opts, false, progress, cancelled, activeConn);
            } catch (IOException samePortErr) {
                if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
                if (printer.esclPort != 443) {
                    printer.esclPort = 443;
                    return scanAllPagesDirect(printer, opts, false, progress, cancelled, activeConn);
                }
                throw samePortErr;
            }
        }
        if (code == 409) {
            String scannerState = readScannerState(printer, base);
            String detail = pr.body == null ? "" : pr.body.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
            if (detail.length() > 140) detail = detail.substring(0, 140);
            throw new IOException("Scanner returned HTTP 409 (State: " + scannerState
                    + ", url: " + base + "/ScanJobs)"
                    + (detail.isEmpty() ? "" : ": " + detail));
        }
        if (code != 201 && code != 200) {
            throw new IOException("Scanner returned HTTP " + code + " at " + base + "/ScanJobs");
        }
        if (location == null || location.isEmpty()) {
            throw new IOException("Scanner did not return job Location header");
        }

        String jobUrl;
        if (location.startsWith("http")) {
            jobUrl = location;
        } else {
            try {
                jobUrl = new URL(new URL(base + "/ScanJobs"), location).toString();
            } catch (Exception e) {
                String scheme = printer.esclUseTls ? "https://" : "http://";
                jobUrl = scheme + printer.host + ":" + printer.esclPort + (location.startsWith("/") ? location : "/" + location);
            }
        }
        if (!LanHttp.isSameHostRedirect(base + "/ScanJobs", jobUrl)) {
            throw new IOException("Blocked scan Location redirect to different host: " + jobUrl);
        }
        if (jobUrl.endsWith("/")) jobUrl = jobUrl.substring(0, jobUrl.length() - 1);
        String docUrl = jobUrl + "/NextDocument";

        boolean isAdf = "Feeder".equalsIgnoreCase(opts.inputSource);
        List<byte[]> pages = new ArrayList<>();
        int maxPages = isAdf ? 50 : 1;

        try {
            for (int p = 0; p < maxPages; p++) {
                if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
                if (progress != null) {
                    progress.onProgress(Math.min(90, 30 + p * 15), "Scanning page " + (p + 1) + "...");
                }
                byte[] pageBytes = fetchNextDocument(docUrl, printer.getUniqueKey(), p == 0, progress, cancelled, activeConn);
                if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
                if (pageBytes == null) break;
                pages.add(pageBytes);
            }
            if (pages.isEmpty()) {
                throw new IOException("Scanner returned no pages (check document tray/glass).");
            }
            if (progress != null) progress.onProgress(98, "Closing scan session...");
            return pages;
        } finally {
            // CRITICAL: Always DELETE the scan job so Epson releases the scanner lock immediately!
            AppLog.log("eSCL", "Scan finished pages=" + pages.size() + " — sending DELETE cleanup");
            deleteScanJob(jobUrl, printer.getUniqueKey());
        }
    }

    private static class PostResult {
        int code;
        String location;
        String body;
    }

    private static PostResult postScanJob(String urlStr, String xml, String pinKey,
                                          AtomicReference<HttpURLConnection> activeConn) throws IOException {
        PostResult pr = new PostResult();
        HttpURLConnection conn = null;
        OutputStream os = null;
        InputStream is = null;
        try {
            conn = LanHttp.openConnection(urlStr, pinKey);
            if (activeConn != null) activeConn.set(conn);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Content-Type", "text/xml; charset=utf-8");
            conn.setRequestProperty("Connection", "close");
            byte[] body = xml.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(body.length);
            os = conn.getOutputStream();
            os.write(body);
            os.flush();
            os.close();
            os = null;
            pr.code = conn.getResponseCode();
            pr.location = conn.getHeaderField("Location");
            is = (pr.code >= 200 && pr.code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (is != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] tmp = new byte[2048];
                int n;
                while ((n = is.read(tmp)) != -1) out.write(tmp, 0, n);
                pr.body = out.toString("UTF-8");
            }
            return pr;
        } finally {
            if (activeConn != null) activeConn.compareAndSet(conn, null);
            if (is != null) { try { is.close(); } catch (Exception ignored) {} }
            if (os != null) { try { os.close(); } catch (Exception ignored) {} }
            if (conn != null) { try { conn.disconnect(); } catch (Exception ignored) {} }
        }
    }

    public static String getDiagnostics(PrinterInfo printer) {
        StringBuilder sb = new StringBuilder();
        ScanCapabilities caps = getCapabilities(printer);
        if (!caps.available) {
            sb.append("eSCL: NOT REACHABLE (").append(caps.error).append(")\n");
            return sb.toString();
        }
        String scheme = caps.workingTls ? "https" : "http";
        String base = scheme + "://" + printer.host + ":" + caps.workingPort + normalizePath(printer.esclPath);
        sb.append("eSCL URL: ").append(base).append("\n");
        sb.append("Model: ").append(caps.makeAndModel).append("\n");
        sb.append("Version: ").append(caps.version).append(" | Max: ").append(caps.maxWidth).append("x").append(caps.maxHeight).append("\n");
        sb.append("Platen: ").append(caps.hasPlaten).append(" | ADF: ").append(caps.hasAdf)
                .append(" | ADF Duplex: ").append(caps.supportsAdfDuplex).append("\n");
        sb.append("Formats: ").append(caps.documentFormats).append("\n");
        sb.append("ColorModes: ").append(caps.colorModes).append("\n");
        sb.append("DPIs: ").append(caps.discreteResolutions).append("\n");
        sb.append("ScannerStatus: ").append(readScannerState(printer, base)).append("\n");
        return sb.toString();
    }

    private static String readScannerState(PrinterInfo printer, String base) {
        try {
            HttpResult st = httpGetWithUpgrade(base + "/ScannerStatus", printer.getUniqueKey(), 3000, 4000);
            if (st.body == null) return "Unknown";
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<[^>]*State>([^<]+)</[^>]*State>").matcher(st.body);
            if (m.find()) return m.group(1).trim();
        } catch (Exception ignored) {}
        return "Unknown";
    }

    private static void clearStaleJobs(PrinterInfo printer, String base) {
        try {
            HttpResult st = httpGetWithUpgrade(base + "/ScannerStatus", printer.getUniqueKey(), 3000, 4000);
            if (st.body == null || st.body.isEmpty()) return;
            XmlPullParserFactory f = XmlPullParserFactory.newInstance();
            f.setNamespaceAware(true);
            XmlPullParser p = f.newPullParser();
            p.setInput(new StringReader(st.body));
            String tag = "";
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    tag = p.getName();
                } else if (ev == XmlPullParser.TEXT && "JobUri".equalsIgnoreCase(tag)) {
                    String jobUri = p.getText();
                    if (jobUri != null && !jobUri.trim().isEmpty()) {
                        String scheme = printer.esclUseTls ? "https://" : "http://";
                        String full = jobUri.trim().startsWith("http")
                                ? jobUri.trim()
                                : (scheme + printer.host + ":" + printer.esclPort
                                + (jobUri.trim().startsWith("/") ? jobUri.trim() : "/" + jobUri.trim()));
                        if (LanHttp.isSameHostRedirect(base, full)) {
                            deleteScanJob(full, printer.getUniqueKey());
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    tag = "";
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}
    }

    private static void deleteScanJob(String jobUrl, String pinKey) {
        HttpURLConnection del = null;
        try {
            del = LanHttp.openConnection(jobUrl, pinKey);
            del.setRequestMethod("DELETE");
            del.setConnectTimeout(3000);
            del.setReadTimeout(3000);
            del.setRequestProperty("Connection", "close");
            int dCode = del.getResponseCode();
            AppLog.log("eSCL", "DELETE " + jobUrl + " -> HTTP " + dCode);
        } catch (Exception ignored) {
        } finally {
            if (del != null) { try { del.disconnect(); } catch (Exception ignored) {} }
        }
    }

    private static byte[] fetchNextDocument(String docUrl, String pinKey, boolean firstPage,
                                            ScanProgress progress, AtomicBoolean cancelled,
                                            AtomicReference<HttpURLConnection> activeConn) throws IOException {
        IOException lastEx = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
            HttpURLConnection get = null;
            InputStream is = null;
            try {
                get = LanHttp.openConnection(docUrl, pinKey);
                if (activeConn != null) activeConn.set(get);
                get.setRequestMethod("GET");
                get.setConnectTimeout(6000);
                get.setReadTimeout(120000);
                get.setRequestProperty("Connection", "close");
                int gCode = get.getResponseCode();
                if (gCode == 200) {
                    long contentLen = get.getContentLengthLong();
                    is = get.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] tmp = new byte[8192];
                    int n;
                    long total = 0;
                    while ((n = is.read(tmp)) != -1) {
                        if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
                        out.write(tmp, 0, n);
                        total += n;
                        if (progress != null && contentLen > 0) {
                            int pct = 35 + (int) Math.min(58, (total * 58) / contentLen);
                            progress.onProgress(pct, "Downloading scan...");
                        }
                    }
                    return out.toByteArray();
                } else if (gCode == 404 && !firstPage) {
                    return null;
                } else if (gCode == 404 && firstPage && attempt < 2) {
                    // Brief grace retry in case printer hasn't published NextDocument yet after 201
                    if (progress != null) progress.onProgress(28, "Waiting for scanner...");
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                    continue;
                } else if (gCode == 503) {
                    if (progress != null) progress.onProgress(25, "Scanner warming up...");
                    try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                    continue;
                } else {
                    throw new IOException("Scanner returned HTTP " + gCode + " at " + docUrl);
                }
            } catch (ScanCancelledException sce) {
                throw sce;
            } catch (IOException e) {
                if (cancelled != null && cancelled.get()) throw new ScanCancelledException();
                lastEx = e;
            } finally {
                if (activeConn != null) activeConn.compareAndSet(get, null);
                if (is != null) { try { is.close(); } catch (Exception ignored) {} }
                if (get != null) { try { get.disconnect(); } catch (Exception ignored) {} }
            }
        }
        throw lastEx != null ? lastEx : new IOException("Failed to fetch scanned document");
    }

    private static String normalizePath(String path) {
        if (path == null || path.isEmpty()) return "/eSCL";
        String p = path.startsWith("/") ? path : "/" + path;
        if (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    private static class HttpResult {
        String body;
        boolean finalTls;
        int finalPort;
    }

    private static HttpResult httpGetWithUpgrade(String urlStr, String pinKey, int connectTimeout, int readTimeout) throws IOException {
        URL u = new URL(urlStr);
        HttpURLConnection conn = null;
        InputStream is = null;
        try {
            conn = LanHttp.openConnection(urlStr, pinKey);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout(readTimeout);
            conn.setRequestProperty("Connection", "close");
            int code = conn.getResponseCode();
            if (code == 426 && urlStr.startsWith("http://")) {
                conn.disconnect();
                conn = null;
                String httpsUrl = "https://" + urlStr.substring("http://".length());
                try {
                    return httpGetWithUpgrade(httpsUrl, pinKey, connectTimeout, readTimeout);
                } catch (IOException samePortErr) {
                    URL hu = new URL(httpsUrl);
                    if (hu.getPort() != 443) {
                        return httpGetWithUpgrade("https://" + hu.getHost() + ":443" + hu.getFile(), pinKey, connectTimeout, readTimeout);
                    }
                    throw samePortErr;
                }
            }
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            is = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int n;
            while ((n = is.read(tmp)) != -1) out.write(tmp, 0, n);

            HttpResult res = new HttpResult();
            res.body = out.toString("UTF-8");
            res.finalTls = "https".equalsIgnoreCase(u.getProtocol());
            res.finalPort = u.getPort() > 0 ? u.getPort() : (res.finalTls ? 443 : 80);
            return res;
        } finally {
            if (is != null) { try { is.close(); } catch (Exception ignored) {} }
            if (conn != null) { try { conn.disconnect(); } catch (Exception ignored) {} }
        }
    }

    private static void parseCapabilities(String xml, ScanCapabilities caps) {
        parseCapabilitiesXml(xml, caps);
    }

    /**
     * Pure helper parsing eSCL /ScannerCapabilities XML (including AdfDuplexInputCaps / Duplex).
     * Works with both XmlPullParser (Android) and lightweight fallback tag matching (JVM unit tests).
     */
    public static void parseCapabilitiesXml(String xml, ScanCapabilities caps) {
        if (xml == null || xml.isEmpty() || caps == null) return;
        String lower = xml.toLowerCase();
        if (lower.contains("adfduplexinputcaps")) {
            caps.hasAdf = true;
            caps.supportsAdfDuplex = true;
        }
        if (lower.contains("<scan:duplex>true</scan:duplex>") || lower.contains("<duplex>true</duplex>")) {
            caps.supportsAdfDuplex = true;
        }
        try {
            XmlPullParserFactory f = XmlPullParserFactory.newInstance();
            f.setNamespaceAware(true);
            XmlPullParser p = f.newPullParser();
            p.setInput(new StringReader(xml));
            String currentTag = "";
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    currentTag = p.getName();
                    if ("Platen".equalsIgnoreCase(currentTag)) caps.hasPlaten = true;
                    if ("Adf".equalsIgnoreCase(currentTag)) caps.hasAdf = true;
                    if ("AdfDuplexInputCaps".equalsIgnoreCase(currentTag)) {
                        caps.hasAdf = true;
                        caps.supportsAdfDuplex = true;
                    }
                } else if (ev == XmlPullParser.TEXT) {
                    String txt = p.getText();
                    if (txt != null && !txt.trim().isEmpty()) {
                        String val = txt.trim();
                        if ("MakeAndModel".equalsIgnoreCase(currentTag)) {
                            caps.makeAndModel = val;
                        } else if ("Version".equalsIgnoreCase(currentTag) && caps.version.isEmpty()) {
                            caps.version = val;
                        } else if ("Duplex".equalsIgnoreCase(currentTag) && "true".equalsIgnoreCase(val)) {
                            caps.supportsAdfDuplex = true;
                        } else if ("MaxWidth".equalsIgnoreCase(currentTag)) {
                            try { int w = Integer.parseInt(val); if (caps.maxWidth == 0 || w > caps.maxWidth) caps.maxWidth = w; } catch (Exception ignored) {}
                        } else if ("MaxHeight".equalsIgnoreCase(currentTag)) {
                            try { int h = Integer.parseInt(val); if (caps.maxHeight == 0 || h > caps.maxHeight) caps.maxHeight = h; } catch (Exception ignored) {}
                        } else if ("DocumentFormat".equalsIgnoreCase(currentTag) && !caps.documentFormats.contains(val)) {
                            caps.documentFormats.add(val);
                        } else if ("ColorMode".equalsIgnoreCase(currentTag) && !caps.colorModes.contains(val)) {
                            caps.colorModes.add(val);
                        } else if ("XResolution".equalsIgnoreCase(currentTag)) {
                            try {
                                int dpi = Integer.parseInt(val);
                                if (dpi > 0 && !caps.discreteResolutions.contains(dpi)) {
                                    caps.discreteResolutions.add(dpi);
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    currentTag = "";
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}
    }
}
