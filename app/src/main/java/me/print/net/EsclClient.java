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
import me.print.model.PrinterInfo;

/**
 * eSCL (AirScan) client supporting Epson EcoTank L6460 / L6390 Flatbed (Platen) & ADF (Feeder).
 */
public class EsclClient {

    public static class ScanOptions {
        public String inputSource = "Platen"; // "Platen" or "Feeder"
        public String colorMode = "RGB24"; // "RGB24", "Grayscale8", "BlackAndWhite1"
        public int resolutionDpi = 300; // 150, 300, 600
        public String format = "image/jpeg"; // "image/jpeg" or "application/pdf"
        public boolean isA4 = true; // true = A4, false = Letter
    }

    public static class ScanCapabilities {
        public boolean available = false;
        public boolean hasPlaten = true;
        public boolean hasAdf = false;
        public String makeAndModel = "";
        public int workingPort = 80;
        public boolean workingTls = false;
        public String error = null;
    }

    public static ScanCapabilities getCapabilities(PrinterInfo printer) {
        ScanCapabilities caps = new ScanCapabilities();
        String path = normalizePath(printer.esclPath);
        int[] ports = new int[]{printer.esclPort, 80, 443, 443, 80, 8080, 8080};
        boolean[] tlsFlags = new boolean[]{printer.esclUseTls, false, true, false, true, false, true};

        String lastErr = null;
        for (int i = 0; i < ports.length; i++) {
            String scheme = tlsFlags[i] ? "https" : "http";
            String url = scheme + "://" + printer.host + ":" + ports[i] + path + "/ScannerCapabilities";
            try {
                HttpResult res = httpGetWithUpgrade(url, 4000, 5000);
                if (res.body != null && !res.body.isEmpty()) {
                    caps.available = true;
                    caps.workingPort = res.finalPort > 0 ? res.finalPort : ports[i];
                    caps.workingTls = res.finalTls;
                    parseCapabilities(res.body, caps);
                    return caps;
                }
            } catch (Exception e) {
                lastErr = e.getMessage();
            }
        }
        caps.error = lastErr != null ? lastErr : "eSCL scanner not reachable";
        return caps;
    }

    public static byte[] scanOnce(PrinterInfo printer, ScanOptions opts) throws IOException {
        List<byte[]> pages = scanAllPages(printer, opts);
        if (pages.isEmpty()) throw new IOException("No pages returned by scanner");
        return pages.get(0);
    }

    public static List<byte[]> scanAllPages(PrinterInfo printer, ScanOptions opts) throws IOException {
        try {
            return scanAllPagesDirect(printer, opts, true);
        } catch (java.net.ConnectException | java.net.SocketTimeoutException connErr) {
            // Saved port/scheme refused connection (e.g. :443 closed). Re-probe working eSCL endpoint once.
            ScanCapabilities caps = getCapabilities(printer);
            if (caps.available) {
                printer.esclPort = caps.workingPort;
                printer.esclUseTls = caps.workingTls;
                return scanAllPagesDirect(printer, opts, false);
            }
            throw connErr;
        }
    }

    private static List<byte[]> scanAllPagesDirect(PrinterInfo printer, ScanOptions opts, boolean allowUpgrade) throws IOException {
        String base = printer.getEsclBaseUrl();
        int width = opts.isA4 ? 2480 : 2550;   // 1/300 inch units
        int height = opts.isA4 ? 3508 : 3300;

        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<scan:ScanSettings xmlns:pwg=\"http://www.pwg.org/schemas/2010/12/sm\" "
                + "xmlns:scan=\"http://schemas.hp.com/imaging/escl/2011/05/03\">"
                + "<pwg:Version>2.63</pwg:Version>"
                + "<scan:Intent>" + (opts.format.equals("application/pdf") ? "Document" : "Photo") + "</scan:Intent>"
                + "<pwg:ScanRegions><pwg:ScanRegion>"
                + "<pwg:ContentRegionUnits>escl:ThreeHundredthsOfInches</pwg:ContentRegionUnits>"
                + "<pwg:XOffset>0</pwg:XOffset><pwg:YOffset>0</pwg:YOffset>"
                + "<pwg:Width>" + width + "</pwg:Width><pwg:Height>" + height + "</pwg:Height>"
                + "</pwg:ScanRegion></pwg:ScanRegions>"
                + "<scan:InputSource>" + opts.inputSource + "</scan:InputSource>"
                + "<scan:ColorMode>" + opts.colorMode + "</scan:ColorMode>"
                + "<scan:XResolution>" + opts.resolutionDpi + "</scan:XResolution>"
                + "<scan:YResolution>" + opts.resolutionDpi + "</scan:YResolution>"
                + "<pwg:DocumentFormat>" + opts.format + "</pwg:DocumentFormat>"
                + "</scan:ScanSettings>";

        HttpURLConnection conn = LanHttp.openConnection(base + "/ScanJobs");
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Content-Type", "text/xml; charset=utf-8");
        byte[] body = xml.getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(body.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body);
        }

        int code = conn.getResponseCode();
        String location = conn.getHeaderField("Location");
        conn.disconnect();
        if (allowUpgrade && code == 426 && !printer.esclUseTls) {
            // Upgrade on the SAME port first (Epson often serves HTTPS on the same port as HTTP 426)
            printer.esclUseTls = true;
            try {
                return scanAllPagesDirect(printer, opts, false);
            } catch (IOException samePortErr) {
                if (printer.esclPort != 443) {
                    printer.esclPort = 443;
                    return scanAllPagesDirect(printer, opts, false);
                }
                throw samePortErr;
            }
        }
        if (code == 409) {
            throw new IOException("Scanner is busy or ADF document feeder is empty (HTTP 409).");
        }
        if (code != 201 && code != 200) {
            throw new IOException("Scanner returned HTTP " + code + " starting scan job");
        }
        if (location == null || location.isEmpty()) {
            throw new IOException("Scanner did not return job Location header");
        }

        String scheme = printer.esclUseTls ? "https://" : "http://";
        String docUrl = location.startsWith("http")
                ? location
                : (scheme + printer.host + ":" + printer.esclPort + (location.startsWith("/") ? location : "/" + location));
        if (!docUrl.endsWith("/")) docUrl += "/";
        docUrl += "NextDocument";

        boolean isAdf = "Feeder".equalsIgnoreCase(opts.inputSource);
        List<byte[]> pages = new ArrayList<>();
        int maxPages = isAdf ? 50 : 1;

        for (int p = 0; p < maxPages; p++) {
            byte[] pageBytes = fetchNextDocument(docUrl, p == 0);
            if (pageBytes == null) break; // HTTP 404 = no more pages in ADF
            pages.add(pageBytes);
        }
        if (pages.isEmpty()) {
            throw new IOException("Scanner returned no pages (check document tray/glass).");
        }
        return pages;
    }

    private static byte[] fetchNextDocument(String docUrl, boolean firstPage) throws IOException {
        IOException lastEx = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                HttpURLConnection get = LanHttp.openConnection(docUrl);
                get.setRequestMethod("GET");
                get.setConnectTimeout(6000);
                get.setReadTimeout(120000);
                int gCode = get.getResponseCode();
                if (gCode == 200) {
                    InputStream is = get.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] tmp = new byte[8192];
                    int n;
                    while ((n = is.read(tmp)) != -1) out.write(tmp, 0, n);
                    is.close();
                    get.disconnect();
                    return out.toByteArray();
                } else if (gCode == 404 && !firstPage) {
                    get.disconnect();
                    return null; // End of ADF stack
                } else if (gCode == 503) {
                    get.disconnect();
                    try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                    continue;
                } else {
                    get.disconnect();
                    throw new IOException("Scanner returned HTTP " + gCode + " downloading document");
                }
            } catch (IOException e) {
                lastEx = e;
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

    private static HttpResult httpGetWithUpgrade(String urlStr, int connectTimeout, int readTimeout) throws IOException {
        URL u = new URL(urlStr);
        HttpURLConnection conn = LanHttp.openConnection(urlStr);
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(connectTimeout);
        conn.setReadTimeout(readTimeout);
        int code = conn.getResponseCode();
        if (code == 426 && urlStr.startsWith("http://")) {
            conn.disconnect();
            return httpGetWithUpgrade("https://" + urlStr.substring("http://".length()), connectTimeout, readTimeout);
        }
        if (code != 200) {
            conn.disconnect();
            throw new IOException("HTTP " + code);
        }
        InputStream is = conn.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] tmp = new byte[4096];
        int n;
        while ((n = is.read(tmp)) != -1) out.write(tmp, 0, n);
        is.close();
        conn.disconnect();

        HttpResult res = new HttpResult();
        res.body = out.toString("UTF-8");
        res.finalTls = "https".equalsIgnoreCase(u.getProtocol());
        res.finalPort = u.getPort() > 0 ? u.getPort() : (res.finalTls ? 443 : 80);
        return res;
    }

    private static void parseCapabilities(String xml, ScanCapabilities caps) {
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
                } else if (ev == XmlPullParser.TEXT && "MakeAndModel".equalsIgnoreCase(currentTag)) {
                    String txt = p.getText();
                    if (txt != null && !txt.trim().isEmpty()) caps.makeAndModel = txt.trim();
                } else if (ev == XmlPullParser.END_TAG) {
                    currentTag = "";
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}
    }
}
