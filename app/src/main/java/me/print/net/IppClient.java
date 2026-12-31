package me.print.net;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import me.print.model.PrinterInfo;

/**
 * RFC 8010/8011 IPP client for Epson EcoTank L6460 / L6390 with:
 * - Automatic HTTP 426 -> IPPS/HTTPS upgrade & persistence
 * - Connection: close + strict finally cleanup so printer doesn't stay busy
 * - Upload progress callback (0-100%)
 * - Get-Job-Attributes polling & Cancel-Job support
 */
public class IppClient {
    private static final short IPP_OP_PRINT_JOB = 0x0002;
    private static final short IPP_OP_CREATE_JOB = 0x0005;
    private static final short IPP_OP_SEND_DOCUMENT = 0x0006;
    private static final short IPP_OP_CANCEL_JOB = 0x0008;
    private static final short IPP_OP_GET_JOB_ATTRIBUTES = 0x0009;
    private static final short IPP_OP_GET_PRINTER_ATTRIBUTES = 0x000B;

    public static class JobAttributes {
        public boolean ok = false;
        public int ippStatus = -1;
        public int jobState = -1;
        public int impressionsTotal = -1;
        public int impressionsCompleted = -1;
        public int mediaSheetsTotal = -1;
        public int mediaSheetsCompleted = -1;
        public int kOctets = -1;
        public int kOctetsProcessed = -1;
        public List<String> jobStateReasons = new ArrayList<>();
        public List<String> printerStateReasons = new ArrayList<>();
    }

    private static final byte TAG_OPERATION = 0x01;
    private static final byte TAG_JOB = 0x02;
    private static final byte TAG_END = 0x03;

    private static final byte VAL_INTEGER = 0x21;
    private static final byte VAL_BOOLEAN = 0x22;
    private static final byte VAL_ENUM = 0x23;
    private static final byte VAL_TEXT_NO_LANG = 0x41;
    private static final byte VAL_NAME_NO_LANG = 0x42;
    private static final byte VAL_KEYWORD = 0x44;
    private static final byte VAL_URI = 0x45;
    private static final byte VAL_CHARSET = 0x47;
    private static final byte VAL_NATURAL_LANG = 0x48;
    private static final byte VAL_MIME = 0x49;
    private static final byte VAL_BEGIN_COLLECTION = 0x34;
    private static final byte VAL_END_COLLECTION = 0x37;
    private static final byte VAL_MEMBER_ATTR_NAME = 0x4A;

    public static final int IPP_FORMAT_NOT_SUPPORTED = 0x040A;
    public static final int IPP_SERVER_BUSY = 0x0507;

    // Job states (RFC 8011)
    public static final int JOB_STATE_PENDING = 3;
    public static final int JOB_STATE_HELD = 4;
    public static final int JOB_STATE_PROCESSING = 5;
    public static final int JOB_STATE_STOPPED = 6;
    public static final int JOB_STATE_CANCELED = 7;
    public static final int JOB_STATE_ABORTED = 8;
    public static final int JOB_STATE_COMPLETED = 9;

    public interface UploadProgress {
        void onUploadPercent(int percent);
    }

    public interface JobAcceptedListener {
        void onJobAccepted(int jobId, String jobUri);
    }

    public static class CancelResult {
        public boolean accepted;
        public int ippStatus = -1;
        public String message = "";
    }

    /**
     * Immediately disconnects an in-flight HTTP/IPPS upload connection from another thread.
     */
    public static void abortConnection(AtomicReference<HttpURLConnection> ref) {
        if (ref == null) return;
        HttpURLConnection conn = ref.getAndSet(null);
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (Exception ignored) {}
        }
    }

    public static class PrintOptions {
        public String jobName = "My Epson Print";
        public String documentFormat = "application/pdf";
        public int copies = 1;
        public String media = "iso_a4_210x297mm";
        public String sides = "one-sided";
        public String colorMode = "color";
        public int quality = 4; // 3=draft, 4=normal, 5=high
        public String mediaType = "";
        public String mediaSource = "";
        public boolean borderless = false;
    }

    public static class PrintResult {
        public boolean ok;
        public int ippStatus;
        public int jobId = -1;
        public String jobUri = "";
        public String message;
    }

    public static PrinterInfo.PrinterStatus getPrinterStatus(PrinterInfo printer) {
        PrinterInfo.PrinterStatus status = new PrinterInfo.PrinterStatus();
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buf);
            out.writeByte(2);
            out.writeByte(0);
            out.writeShort(IPP_OP_GET_PRINTER_ATTRIBUTES);
            out.writeInt(1);

            out.writeByte(TAG_OPERATION);
            writeStringAttr(out, VAL_CHARSET, "attributes-charset", "utf-8");
            writeStringAttr(out, VAL_NATURAL_LANG, "attributes-natural-language", "en");
            writeStringAttr(out, VAL_URI, "printer-uri", printer.getIppUri());
            writeStringAttr(out, VAL_KEYWORD, "requested-attributes", "printer-make-and-model");
            writeAdditionalString(out, VAL_KEYWORD, "printer-state");
            writeAdditionalString(out, VAL_KEYWORD, "printer-state-reasons");
            writeAdditionalString(out, VAL_KEYWORD, "marker-names");
            writeAdditionalString(out, VAL_KEYWORD, "marker-levels");
            writeAdditionalString(out, VAL_KEYWORD, "marker-colors");
            writeAdditionalString(out, VAL_KEYWORD, "marker-types");
            writeAdditionalString(out, VAL_KEYWORD, "document-format-supported");
            writeAdditionalString(out, VAL_KEYWORD, "sides-supported");
            writeAdditionalString(out, VAL_KEYWORD, "color-supported");
            writeAdditionalString(out, VAL_KEYWORD, "print-color-mode-supported");
            writeAdditionalString(out, VAL_KEYWORD, "media-supported");
            writeAdditionalString(out, VAL_KEYWORD, "media-type-supported");
            writeAdditionalString(out, VAL_KEYWORD, "media-source-supported");
            writeAdditionalString(out, VAL_KEYWORD, "print-quality-supported");
            writeAdditionalString(out, VAL_KEYWORD, "operations-supported");
            writeAdditionalString(out, VAL_KEYWORD, "pwg-raster-document-sheet-back");
            out.writeByte(TAG_END);

            byte[] response = postIpp(printer, buf.toByteArray(), 3500, 5000, null, null);
            if (response.length < 8) {
                status.errorMessage = "Empty IPP response";
                return status;
            }
            IppResponse parsed = parseResponse(response);
            status.ok = parsed.statusCode < 0x0400;
            status.model = parsed.firstString("printer-make-and-model", printer.getDisplayModel());
            status.stateCode = parsed.firstInt("printer-state", 0);
            switch (status.stateCode) {
                case 3: status.stateText = "Free (Ready)"; break;
                case 4: status.stateText = "Busy (Printing)"; break;
                case 5: status.stateText = "Attention / Stopped"; break;
                default: status.stateText = "Online"; break;
            }
            status.stateReasons = parsed.getStrings("printer-state-reasons");
            status.supportedFormats = parsed.getStrings("document-format-supported");
            status.supportedSides = parsed.getStrings("sides-supported");

            // Populate structured PrinterCapabilities from IPP attributes
            me.print.model.PrinterCapabilities caps = new me.print.model.PrinterCapabilities();
            caps.fromPrinter = status.ok;
            caps.supportedFormats = new ArrayList<>(status.supportedFormats);
            caps.supportedMedia = parsed.getStrings("media-supported");
            caps.supportedMediaTypes = parsed.getStrings("media-type-supported");
            caps.supportedMediaSources = parsed.getStrings("media-source-supported");
            caps.supportedQualities = parsed.getInts("print-quality-supported");
            caps.supportedOperations = parsed.getInts("operations-supported");
            caps.pwgSheetBack = parsed.firstString("pwg-raster-document-sheet-back", "");
            caps.supportedColorModes = parsed.getStrings("print-color-mode-supported");

            if (!status.supportedSides.isEmpty()) {
                caps.supportsDuplexLongEdge = me.print.model.PrinterCapabilities.containsIgnoreCase(
                        status.supportedSides, "two-sided-long-edge");
                caps.supportsDuplexShortEdge = me.print.model.PrinterCapabilities.containsIgnoreCase(
                        status.supportedSides, "two-sided-short-edge");
            }
            List<String> colorModes = parsed.getStrings("print-color-mode-supported");
            Boolean colorFlag = parsed.firstBoolean("color-supported");
            if (colorFlag != null) {
                caps.supportsColor = colorFlag;
            } else if (!colorModes.isEmpty()) {
                caps.supportsColor = me.print.model.PrinterCapabilities.containsIgnoreCase(colorModes, "color")
                        || me.print.model.PrinterCapabilities.containsIgnoreCase(colorModes, "auto");
            }
            // Borderless support: check if any advertised media keyword mentions borderless
            boolean hasBorderlessMedia = false;
            for (String m : caps.supportedMedia) {
                if (m != null && m.toLowerCase().contains("borderless")) {
                    hasBorderlessMedia = true;
                    break;
                }
            }
            // Printers that don't advertise media-supported keep borderless enabled;
            // if they DO advertise media-supported, check explicitly (or keep for Epson EcoTank L6460/L6390 photo).
            String mdlLower = status.model == null ? "" : status.model.toLowerCase();
            if (!caps.supportedMedia.isEmpty()) {
                caps.supportsBorderless = hasBorderlessMedia
                        || mdlLower.contains("l6460") || mdlLower.contains("l6390");
            }
            status.capabilities = caps;

            List<String> names = parsed.getStrings("marker-names");
            List<Integer> levels = parsed.getInts("marker-levels");
            List<String> colors = parsed.getStrings("marker-colors");
            List<String> types = parsed.getStrings("marker-types");
            int count = Math.max(names.size(), levels.size());
            for (int i = 0; i < count; i++) {
                String n = i < names.size() ? names.get(i) : ("Tank " + (i + 1));
                int lvl = i < levels.size() ? levels.get(i) : -1;
                String hex = i < colors.size() ? colors.get(i) : guessColor(n);
                if (hex == null || !hex.startsWith("#")) hex = guessColor(n);
                String mType = i < types.size() ? types.get(i) : "";
                status.inkLevels.add(new PrinterInfo.InkLevel(n, lvl, hex, mType));
            }
            if (status.ok) {
                boolean hasWaste = false;
                for (PrinterInfo.InkLevel il : status.inkLevels) {
                    if (il.isWaste) {
                        hasWaste = true;
                        break;
                    }
                }
                if (status.inkLevels.isEmpty() || !hasWaste) {
                    // Fallback to SNMPv2c Printer-MIB (UDP 161) when IPP omits ink OR Maintenance Box
                    List<PrinterInfo.InkLevel> snmpLevels = SnmpClient.fetchInkLevels(printer.host);
                    if (status.inkLevels.isEmpty()) {
                        status.inkLevels.addAll(snmpLevels);
                    } else {
                        for (PrinterInfo.InkLevel sil : snmpLevels) {
                            if (sil.isWaste) {
                                status.inkLevels.add(sil);
                            }
                        }
                    }
                }
            }
            if (!status.ok) {
                status.errorMessage = friendlyIppError(parsed.statusCode, "");
            }
        } catch (Exception e) {
            status.ok = false;
            status.errorMessage = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        }
        return status;
    }

    public static PrintResult printJob(PrinterInfo printer, byte[] documentBytes, PrintOptions opts) {
        return printJobWithRetry(printer, documentBytes, opts, 0, null, null, null, null);
    }

    public static PrintResult printJob(PrinterInfo printer, byte[] documentBytes, PrintOptions opts, UploadProgress progress) {
        return printJobWithRetry(printer, documentBytes, opts, 0, progress, null, null, null);
    }

    public static PrintResult printJob(PrinterInfo printer, byte[] documentBytes, PrintOptions opts,
                                       UploadProgress progress, AtomicBoolean cancelled) {
        return printJobWithRetry(printer, documentBytes, opts, 0, progress, cancelled, null, null);
    }

    public static PrintResult printJob(PrinterInfo printer, byte[] documentBytes, PrintOptions opts,
                                       UploadProgress progress, AtomicBoolean cancelled,
                                       AtomicReference<HttpURLConnection> activeConn,
                                       JobAcceptedListener onJobAccepted) {
        return printJobWithRetry(printer, documentBytes, opts, 0, progress, cancelled, activeConn, onJobAccepted);
    }

    public static PrintResult printJobFile(PrinterInfo printer, File documentFile, PrintOptions opts,
                                           UploadProgress progress, AtomicBoolean cancelled) {
        return printJobFileWithRetry(printer, documentFile, opts, 0, progress, cancelled, null, null);
    }

    public static PrintResult printJobFile(PrinterInfo printer, File documentFile, PrintOptions opts,
                                           UploadProgress progress, AtomicBoolean cancelled,
                                           AtomicReference<HttpURLConnection> activeConn,
                                           JobAcceptedListener onJobAccepted) {
        return printJobFileWithRetry(printer, documentFile, opts, 0, progress, cancelled, activeConn, onJobAccepted);
    }

    private static byte[] buildPrintJobHeader(PrinterInfo printer, PrintOptions opts) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
        DataOutputStream out = new DataOutputStream(buf);
        out.writeByte(2);
        out.writeByte(0);
        out.writeShort(IPP_OP_PRINT_JOB);
        out.writeInt(2);

        out.writeByte(TAG_OPERATION);
        writeStringAttr(out, VAL_CHARSET, "attributes-charset", "utf-8");
        writeStringAttr(out, VAL_NATURAL_LANG, "attributes-natural-language", "en");
        writeStringAttr(out, VAL_URI, "printer-uri", printer.getIppUri());
        writeStringAttr(out, VAL_NAME_NO_LANG, "requesting-user-name", "MyEpsonPrint");
        writeStringAttr(out, VAL_NAME_NO_LANG, "job-name", opts.jobName);
        writeStringAttr(out, VAL_MIME, "document-format", opts.documentFormat);

        out.writeByte(TAG_JOB);
        writeIntAttr(out, VAL_INTEGER, "copies", Math.max(1, opts.copies));
        if (opts.media != null && !opts.media.isEmpty()) {
            writeStringAttr(out, VAL_KEYWORD, "media", opts.media);
        }
        if (opts.sides != null && !opts.sides.isEmpty()) {
            writeStringAttr(out, VAL_KEYWORD, "sides", opts.sides);
        }
        if (opts.colorMode != null && !opts.colorMode.isEmpty()) {
            writeStringAttr(out, VAL_KEYWORD, "print-color-mode", opts.colorMode);
        }
        if (opts.mediaSource != null && !opts.mediaSource.isEmpty() && !"auto".equals(opts.mediaSource)) {
            writeStringAttr(out, VAL_KEYWORD, "media-source", opts.mediaSource);
        }
        if (opts.mediaType != null && !opts.mediaType.isEmpty()) {
            writeStringAttr(out, VAL_KEYWORD, "media-type", opts.mediaType);
        }
        if (opts.borderless) {
            writeBorderlessMediaCol(out);
        }
        writeIntAttr(out, VAL_ENUM, "print-quality", opts.quality);

        out.writeByte(TAG_END);
        return buf.toByteArray();
    }

    private static PrintResult printJobFileWithRetry(PrinterInfo printer, File documentFile,
                                                     PrintOptions opts, int busyAttempt,
                                                     UploadProgress progress, AtomicBoolean cancelled,
                                                     AtomicReference<HttpURLConnection> activeConn,
                                                     JobAcceptedListener onJobAccepted) {
        PrintResult result = new PrintResult();
        if (cancelled != null && cancelled.get()) {
            result.ok = false;
            result.message = "Canceled";
            return result;
        }
        try {
            byte[] header = buildPrintJobHeader(printer, opts);
            byte[] response = postIppFileWithUpgrade(printer, printer.getIppHttpUrl(), header, documentFile,
                    8000, 45000, true, progress, cancelled, activeConn);
            IppResponse parsed = parseResponse(response);
            result.ippStatus = parsed.statusCode;
            result.ok = parsed.statusCode < 0x0400;
            result.jobId = parsed.firstInt("job-id", -1);
            result.jobUri = parsed.firstString("job-uri", "");
            String msg = parsed.firstString("status-message", "");
            AppLog.log("IPP", "Print-Job(file) " + opts.documentFormat + " " + printer.getIppHttpUrl()
                    + " -> 0x" + Integer.toHexString(parsed.statusCode)
                    + " jobId=" + result.jobId + (msg.isEmpty() ? "" : " msg=" + msg));

            if (onJobAccepted != null && (result.jobId > 0 || (result.jobUri != null && !result.jobUri.isEmpty()))) {
                onJobAccepted.onJobAccepted(result.jobId, result.jobUri);
            }

            if (cancelled != null && cancelled.get()) {
                result.ok = false;
                result.message = "Canceled";
                return result;
            }
            if (!result.ok && parsed.statusCode == IPP_SERVER_BUSY && busyAttempt < 4) {
                long waitMs = 2000L + (busyAttempt * 1000L);
                long end = System.currentTimeMillis() + waitMs;
                while (System.currentTimeMillis() < end) {
                    if (cancelled != null && cancelled.get()) {
                        result.ok = false;
                        result.message = "Canceled";
                        return result;
                    }
                    try { Thread.sleep(150); } catch (InterruptedException ignored) { break; }
                }
                return printJobFileWithRetry(printer, documentFile, opts, busyAttempt + 1, progress, cancelled, activeConn, onJobAccepted);
            }
            if (!result.ok && parsed.statusCode == 0x040B &&
                    ((opts.sides != null && !opts.sides.isEmpty())
                            || (opts.mediaSource != null && !opts.mediaSource.isEmpty())
                            || (opts.mediaType != null && !opts.mediaType.isEmpty())
                            || opts.borderless)) {
                PrintOptions minimal = new PrintOptions();
                minimal.jobName = opts.jobName;
                minimal.documentFormat = opts.documentFormat;
                minimal.copies = opts.copies;
                minimal.media = opts.media;
                boolean keepSides = "image/pwg-raster".equalsIgnoreCase(opts.documentFormat)
                        && (opts.borderless || !opts.mediaSource.isEmpty() || !opts.mediaType.isEmpty());
                minimal.sides = keepSides ? opts.sides : "";
                minimal.mediaSource = "";
                minimal.mediaType = "";
                minimal.borderless = false;
                minimal.colorMode = opts.colorMode;
                minimal.quality = opts.quality;
                return printJobFileWithRetry(printer, documentFile, minimal, busyAttempt, progress, cancelled, activeConn, onJobAccepted);
            }
            if (!result.ok && (parsed.statusCode == 0x0400 || parsed.statusCode == 0x0406)
                    && printer.ippUseTls && busyAttempt == 0) {
                return printJobFileWithRetry(printer, documentFile, opts, busyAttempt + 1, progress, cancelled, activeConn, onJobAccepted);
            }
            result.message = result.ok
                    ? (msg.isEmpty() ? "Sent to " + printer.getDisplayModel() : msg)
                    : friendlyIppError(parsed.statusCode, msg);
        } catch (Exception e) {
            result.ok = false;
            result.message = (cancelled != null && cancelled.get())
                    ? "Canceled"
                    : (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
        return result;
    }

    private static byte[] postIppFileWithUpgrade(PrinterInfo printer, String urlStr, byte[] header,
                                                 File documentFile, int connectTimeout, int readTimeout,
                                                 boolean allowUpgrade, UploadProgress progress,
                                                 AtomicBoolean cancelled,
                                                 AtomicReference<HttpURLConnection> activeConn) throws IOException {
        HttpURLConnection conn = null;
        InputStream is = null;
        OutputStream os = null;
        try {
            long totalLen = header.length + documentFile.length();
            conn = LanHttp.openConnection(urlStr, printer.getUniqueKey());
            if (activeConn != null) activeConn.set(conn);
            if (cancelled != null && cancelled.get()) {
                throw new IOException("Upload canceled by user");
            }
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout(readTimeout);
            conn.setRequestProperty("Content-Type", "application/ipp");
            conn.setRequestProperty("Connection", "close");
            conn.setFixedLengthStreamingMode(totalLen);

            os = conn.getOutputStream();
            os.write(header);
            long sent = header.length;
            byte[] chunk = new byte[16 * 1024];
            try (FileInputStream fis = new FileInputStream(documentFile)) {
                int n;
                while ((n = fis.read(chunk)) != -1) {
                    if (cancelled != null && cancelled.get()) {
                        throw new IOException("Upload canceled by user");
                    }
                    os.write(chunk, 0, n);
                    sent += n;
                    if (progress != null && totalLen > 0) {
                        progress.onUploadPercent((int) Math.min(100, (sent * 100L) / totalLen));
                    }
                }
            }
            os.flush();
            os.close();
            os = null;

            int code = conn.getResponseCode();
            if (allowUpgrade && code == 426 && urlStr.startsWith("http://")) {
                AppLog.log("IPP", "HTTP 426 upgrade -> HTTPS for " + urlStr);
                if (activeConn != null) activeConn.compareAndSet(conn, null);
                conn.disconnect();
                conn = null;
                String httpsUrl = "https://" + urlStr.substring("http://".length());
                try {
                    byte[] res = postIppFileWithUpgrade(printer, httpsUrl, header, documentFile,
                            connectTimeout, readTimeout, false, progress, cancelled, activeConn);
                    printer.ippUseTls = true;
                    return res;
                } catch (IOException tlsOnSamePort) {
                    URL u = new URL(httpsUrl);
                    if (u.getPort() != 443) {
                        String altUrl = "https://" + u.getHost() + ":443" + u.getFile();
                        byte[] res = postIppFileWithUpgrade(printer, altUrl, header, documentFile,
                                connectTimeout, readTimeout, false, progress, cancelled, activeConn);
                        printer.ippUseTls = true;
                        printer.ippPort = 443;
                        return res;
                    }
                    throw tlsOnSamePort;
                }
            }
            if (allowUpgrade && (code == 301 || code == 302 || code == 307 || code == 308)) {
                String loc = conn.getHeaderField("Location");
                if (activeConn != null) activeConn.compareAndSet(conn, null);
                conn.disconnect();
                conn = null;
                if (loc != null && !loc.isEmpty()) {
                    if (!LanHttp.isSameHostRedirect(urlStr, loc)) {
                        throw new IOException("Blocked redirect to different host: " + loc);
                    }
                    URL resolved = new URL(new URL(urlStr), loc);
                    byte[] res = postIppFileWithUpgrade(printer, resolved.toString(), header, documentFile,
                            connectTimeout, readTimeout, false, progress, cancelled, activeConn);
                    boolean isHttps = "https".equalsIgnoreCase(resolved.getProtocol());
                    printer.ippUseTls = isHttps;
                    int rp = resolved.getPort();
                    printer.ippPort = rp > 0 ? rp : (isHttps ? 443 : 80);
                    String rPath = resolved.getPath();
                    if (rPath != null && !rPath.isEmpty()) printer.ippPath = rPath;
                    return res;
                }
            }
            if (code >= 400) {
                throw new IOException("HTTP " + code + " from printer");
            }
            is = conn.getInputStream();
            ByteArrayOutputStream resp = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) resp.write(buf, 0, n);
            return resp.toByteArray();
        } finally {
            if (activeConn != null && conn != null) activeConn.compareAndSet(conn, null);
            if (os != null) try { os.close(); } catch (Exception ignored) {}
            if (is != null) try { is.close(); } catch (Exception ignored) {}
            if (conn != null) conn.disconnect();
        }
    }

    private static PrintResult printJobWithRetry(PrinterInfo printer, byte[] documentBytes,
                                                 PrintOptions opts, int busyAttempt,
                                                 UploadProgress progress, AtomicBoolean cancelled,
                                                 AtomicReference<HttpURLConnection> activeConn,
                                                 JobAcceptedListener onJobAccepted) {
        PrintResult result = new PrintResult();
        if (cancelled != null && cancelled.get()) {
            result.ok = false;
            result.message = "Canceled";
            return result;
        }
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(documentBytes.length + 512);
            DataOutputStream out = new DataOutputStream(buf);
            out.writeByte(2);
            out.writeByte(0);
            out.writeShort(IPP_OP_PRINT_JOB);
            out.writeInt(2);

            out.writeByte(TAG_OPERATION);
            writeStringAttr(out, VAL_CHARSET, "attributes-charset", "utf-8");
            writeStringAttr(out, VAL_NATURAL_LANG, "attributes-natural-language", "en");
            writeStringAttr(out, VAL_URI, "printer-uri", printer.getIppUri());
            writeStringAttr(out, VAL_NAME_NO_LANG, "requesting-user-name", "MyEpsonPrint");
            writeStringAttr(out, VAL_NAME_NO_LANG, "job-name", opts.jobName);
            writeStringAttr(out, VAL_MIME, "document-format", opts.documentFormat);

            out.writeByte(TAG_JOB);
            writeIntAttr(out, VAL_INTEGER, "copies", Math.max(1, opts.copies));
            if (opts.media != null && !opts.media.isEmpty()) {
                writeStringAttr(out, VAL_KEYWORD, "media", opts.media);
            }
            if (opts.sides != null && !opts.sides.isEmpty()) {
                writeStringAttr(out, VAL_KEYWORD, "sides", opts.sides);
            }
            if (opts.colorMode != null && !opts.colorMode.isEmpty()) {
                writeStringAttr(out, VAL_KEYWORD, "print-color-mode", opts.colorMode);
            }
            if (opts.mediaSource != null && !opts.mediaSource.isEmpty() && !"auto".equals(opts.mediaSource)) {
                writeStringAttr(out, VAL_KEYWORD, "media-source", opts.mediaSource);
            }
            if (opts.mediaType != null && !opts.mediaType.isEmpty()) {
                writeStringAttr(out, VAL_KEYWORD, "media-type", opts.mediaType);
            }
            if (opts.borderless) {
                writeBorderlessMediaCol(out);
            }
            writeIntAttr(out, VAL_ENUM, "print-quality", opts.quality);

            out.writeByte(TAG_END);
            out.write(documentBytes);

            byte[] response = postIppWithUpgrade(printer, printer.getIppHttpUrl(), buf.toByteArray(),
                    8000, 30000, true, progress, cancelled, activeConn);
            IppResponse parsed = parseResponse(response);
            result.ippStatus = parsed.statusCode;
            result.ok = parsed.statusCode < 0x0400;
            result.jobId = parsed.firstInt("job-id", -1);
            result.jobUri = parsed.firstString("job-uri", "");
            String msg = parsed.firstString("status-message", "");
            AppLog.log("IPP", "Print-Job " + opts.documentFormat + " " + printer.getIppHttpUrl()
                    + " -> 0x" + Integer.toHexString(parsed.statusCode)
                    + " jobId=" + result.jobId + (msg.isEmpty() ? "" : " msg=" + msg));

            if (onJobAccepted != null && (result.jobId > 0 || (result.jobUri != null && !result.jobUri.isEmpty()))) {
                onJobAccepted.onJobAccepted(result.jobId, result.jobUri);
            }

            if (cancelled != null && cancelled.get()) {
                result.ok = false;
                result.message = "Canceled";
                return result;
            }

            if (!result.ok && parsed.statusCode == IPP_SERVER_BUSY && busyAttempt < 4) {
                long waitMs = 2000L + (busyAttempt * 1000L);
                long end = System.currentTimeMillis() + waitMs;
                while (System.currentTimeMillis() < end) {
                    if (cancelled != null && cancelled.get()) {
                        result.ok = false;
                        result.message = "Canceled";
                        return result;
                    }
                    try { Thread.sleep(150); } catch (InterruptedException ignored) { break; }
                }
                return printJobWithRetry(printer, documentBytes, opts, busyAttempt + 1, progress, cancelled, activeConn, onJobAccepted);
            }

            if (!result.ok && parsed.statusCode == 0x040B &&
                    ((opts.sides != null && !opts.sides.isEmpty())
                            || (opts.mediaSource != null && !opts.mediaSource.isEmpty())
                            || (opts.mediaType != null && !opts.mediaType.isEmpty())
                            || opts.borderless)) {
                PrintOptions minimal = new PrintOptions();
                minimal.jobName = opts.jobName;
                minimal.documentFormat = opts.documentFormat;
                minimal.copies = opts.copies;
                minimal.media = opts.media;
                minimal.sides = "";
                minimal.mediaSource = "";
                minimal.mediaType = "";
                minimal.borderless = false;
                minimal.colorMode = opts.colorMode;
                minimal.quality = opts.quality;
                return printJobWithRetry(printer, documentBytes, minimal, busyAttempt, progress, cancelled, activeConn, onJobAccepted);
            }

            // If transport upgraded HTTP->HTTPS on 426 and strict firmware rejected the old ipp:// printer-uri
            if (!result.ok && (parsed.statusCode == 0x0400 || parsed.statusCode == 0x0406)
                    && printer.ippUseTls && busyAttempt == 0) {
                return printJobWithRetry(printer, documentBytes, opts, busyAttempt + 1, progress, cancelled, activeConn, onJobAccepted);
            }

            if (result.ok) {
                result.message = msg.isEmpty() ? "Sent to " + printer.getDisplayModel() : msg;
            } else {
                result.message = friendlyIppError(parsed.statusCode, msg);
            }
        } catch (Exception e) {
            result.ok = false;
            result.message = (cancelled != null && cancelled.get())
                    ? "Canceled"
                    : (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
        return result;
    }

    /**
     * Sends Create-Job (0x0005) to open a multi-document IPP job container.
     */
    public static PrintResult createJob(PrinterInfo printer, PrintOptions opts) {
        PrintResult result = new PrintResult();
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
            DataOutputStream out = new DataOutputStream(buf);
            out.writeByte(2);
            out.writeByte(0);
            out.writeShort(IPP_OP_CREATE_JOB);
            out.writeInt(5);

            out.writeByte(TAG_OPERATION);
            writeStringAttr(out, VAL_CHARSET, "attributes-charset", "utf-8");
            writeStringAttr(out, VAL_NATURAL_LANG, "attributes-natural-language", "en");
            writeStringAttr(out, VAL_URI, "printer-uri", printer.getIppUri());
            writeStringAttr(out, VAL_NAME_NO_LANG, "requesting-user-name", "MyEpsonPrint");
            writeStringAttr(out, VAL_NAME_NO_LANG, "job-name", opts.jobName);

            out.writeByte(TAG_JOB);
            writeIntAttr(out, VAL_INTEGER, "copies", Math.max(1, opts.copies));
            if (opts.media != null && !opts.media.isEmpty()) {
                writeStringAttr(out, VAL_KEYWORD, "media", opts.media);
            }
            if (opts.sides != null && !opts.sides.isEmpty()) {
                writeStringAttr(out, VAL_KEYWORD, "sides", opts.sides);
            }
            if (opts.colorMode != null && !opts.colorMode.isEmpty()) {
                writeStringAttr(out, VAL_KEYWORD, "print-color-mode", opts.colorMode);
            }
            if (opts.mediaSource != null && !opts.mediaSource.isEmpty() && !"auto".equals(opts.mediaSource)) {
                writeStringAttr(out, VAL_KEYWORD, "media-source", opts.mediaSource);
            }
            if (opts.mediaType != null && !opts.mediaType.isEmpty()) {
                writeStringAttr(out, VAL_KEYWORD, "media-type", opts.mediaType);
            }
            if (opts.borderless) {
                writeBorderlessMediaCol(out);
            }
            writeIntAttr(out, VAL_ENUM, "print-quality", opts.quality);
            out.writeByte(TAG_END);

            byte[] response = postIppWithUpgrade(printer, printer.getIppHttpUrl(), buf.toByteArray(),
                    8000, 15000, true, null, null, null);
            IppResponse parsed = parseResponse(response);
            result.ippStatus = parsed.statusCode;
            result.ok = parsed.statusCode < 0x0400;
            result.jobId = parsed.firstInt("job-id", -1);
            result.jobUri = parsed.firstString("job-uri", "");
            String msg = parsed.firstString("status-message", "");
            AppLog.log("IPP", "Create-Job " + printer.getIppHttpUrl()
                    + " -> 0x" + Integer.toHexString(parsed.statusCode)
                    + " jobId=" + result.jobId);
            result.message = result.ok
                    ? (msg.isEmpty() ? "Job created" : msg)
                    : friendlyIppError(parsed.statusCode, msg);
        } catch (Exception e) {
            result.ok = false;
            result.message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        }
        return result;
    }

    /**
     * Sends Send-Document (0x0006) for a document belonging to an existing Create-Job jobId.
     */
    public static PrintResult sendDocument(PrinterInfo printer, int jobId, byte[] documentBytes,
                                           String documentFormat, boolean lastDocument,
                                           UploadProgress progress, AtomicBoolean cancelled,
                                           AtomicReference<HttpURLConnection> activeConn) {
        PrintResult result = new PrintResult();
        result.jobId = jobId;
        if (cancelled != null && cancelled.get()) {
            result.ok = false;
            result.message = "Canceled";
            return result;
        }
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(documentBytes.length + 256);
            DataOutputStream out = new DataOutputStream(buf);
            out.writeByte(2);
            out.writeByte(0);
            out.writeShort(IPP_OP_SEND_DOCUMENT);
            out.writeInt(6);

            out.writeByte(TAG_OPERATION);
            writeStringAttr(out, VAL_CHARSET, "attributes-charset", "utf-8");
            writeStringAttr(out, VAL_NATURAL_LANG, "attributes-natural-language", "en");
            writeStringAttr(out, VAL_URI, "printer-uri", printer.getIppUri());
            writeIntAttr(out, VAL_INTEGER, "job-id", jobId);
            writeStringAttr(out, VAL_NAME_NO_LANG, "requesting-user-name", "MyEpsonPrint");
            if (documentFormat != null && !documentFormat.isEmpty()) {
                writeStringAttr(out, VAL_MIME, "document-format", documentFormat);
            }
            writeBooleanAttr(out, "last-document", lastDocument);
            out.writeByte(TAG_END);
            out.write(documentBytes);

            byte[] response = postIppWithUpgrade(printer, printer.getIppHttpUrl(), buf.toByteArray(),
                    8000, 30000, true, progress, cancelled, activeConn);
            IppResponse parsed = parseResponse(response);
            result.ippStatus = parsed.statusCode;
            result.ok = parsed.statusCode < 0x0400;
            int returnedId = parsed.firstInt("job-id", jobId);
            if (returnedId > 0) result.jobId = returnedId;
            result.jobUri = parsed.firstString("job-uri", "");
            String msg = parsed.firstString("status-message", "");
            result.message = result.ok
                    ? (msg.isEmpty() ? "Document sent" : msg)
                    : friendlyIppError(parsed.statusCode, msg);
        } catch (Exception e) {
            result.ok = false;
            result.message = (cancelled != null && cancelled.get())
                    ? "Canceled"
                    : (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
        return result;
    }

    /**
     * Queries RFC 8011 job attributes including physical page counts, duplex sheet counts,
     * processed kilobytes, and state reasons. Prefers job-uri when available, falling back
     * to printer-uri + job-id (matching Epson EcoTank IPP firmware quirks).
     */
    public static JobAttributes getJobAttributes(PrinterInfo printer, int jobId) {
        return getJobAttributes(printer, jobId, null);
    }

    public static JobAttributes getJobAttributes(PrinterInfo printer, int jobId, String jobUri) {
        boolean hasUri = jobUri != null && !jobUri.trim().isEmpty();
        if (hasUri) {
            JobAttributes byUri = queryJobAttributesInternal(printer, jobId, jobUri.trim());
            if (byUri.ok) return byUri;
            if (jobId <= 0) return byUri;
        }
        if (jobId > 0) {
            return queryJobAttributesInternal(printer, jobId, null);
        }
        return new JobAttributes();
    }

    private static JobAttributes queryJobAttributesInternal(PrinterInfo printer, int jobId, String jobUri) {
        JobAttributes attrs = new JobAttributes();
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buf);
            out.writeByte(2);
            out.writeByte(0);
            out.writeShort(IPP_OP_GET_JOB_ATTRIBUTES);
            out.writeInt(3);

            out.writeByte(TAG_OPERATION);
            writeStringAttr(out, VAL_CHARSET, "attributes-charset", "utf-8");
            writeStringAttr(out, VAL_NATURAL_LANG, "attributes-natural-language", "en");
            if (jobUri != null && !jobUri.isEmpty()) {
                writeStringAttr(out, VAL_URI, "job-uri", jobUri);
            } else {
                writeStringAttr(out, VAL_URI, "printer-uri", printer.getIppUri());
                writeIntAttr(out, VAL_INTEGER, "job-id", jobId);
            }
            writeStringAttr(out, VAL_KEYWORD, "requested-attributes", "job-state");
            writeAdditionalString(out, VAL_KEYWORD, "job-state-reasons");
            writeAdditionalString(out, VAL_KEYWORD, "job-impressions");
            writeAdditionalString(out, VAL_KEYWORD, "job-impressions-completed");
            writeAdditionalString(out, VAL_KEYWORD, "job-media-sheets");
            writeAdditionalString(out, VAL_KEYWORD, "job-media-sheets-completed");
            writeAdditionalString(out, VAL_KEYWORD, "job-k-octets");
            writeAdditionalString(out, VAL_KEYWORD, "job-k-octets-processed");
            out.writeByte(TAG_END);

            byte[] response = postIpp(printer, buf.toByteArray(), 3500, 4500, null, null);
            IppResponse parsed = parseResponse(response);
            attrs.ippStatus = parsed.statusCode;
            if (parsed.statusCode >= 0x0400) return attrs;
            attrs.ok = true;
            attrs.jobState = parsed.firstInt("job-state", -1);
            attrs.impressionsTotal = parsed.firstInt("job-impressions", -1);
            attrs.impressionsCompleted = parsed.firstInt("job-impressions-completed", -1);
            attrs.mediaSheetsTotal = parsed.firstInt("job-media-sheets", -1);
            attrs.mediaSheetsCompleted = parsed.firstInt("job-media-sheets-completed", -1);
            attrs.kOctets = parsed.firstInt("job-k-octets", -1);
            attrs.kOctetsProcessed = parsed.firstInt("job-k-octets-processed", -1);
            attrs.jobStateReasons = parsed.getStrings("job-state-reasons");
            return attrs;
        } catch (Exception e) {
            return attrs;
        }
    }

    /**
     * Lightweight printer-state + printer-state-reasons check (skips SNMP fallback so
     * mid-job polling never blocks on UDP 161 or fires unnecessary network traffic).
     */
    public static PrinterInfo.PrinterStatus getPrinterStateOnly(PrinterInfo printer) {
        PrinterInfo.PrinterStatus st = new PrinterInfo.PrinterStatus();
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buf);
            out.writeByte(2);
            out.writeByte(0);
            out.writeShort(IPP_OP_GET_PRINTER_ATTRIBUTES);
            out.writeInt(6);

            out.writeByte(TAG_OPERATION);
            writeStringAttr(out, VAL_CHARSET, "attributes-charset", "utf-8");
            writeStringAttr(out, VAL_NATURAL_LANG, "attributes-natural-language", "en");
            writeStringAttr(out, VAL_URI, "printer-uri", printer.getIppUri());
            writeStringAttr(out, VAL_KEYWORD, "requested-attributes", "printer-state");
            writeAdditionalString(out, VAL_KEYWORD, "printer-state-reasons");
            out.writeByte(TAG_END);

            byte[] response = postIpp(printer, buf.toByteArray(), 2500, 3000, null, null);
            IppResponse parsed = parseResponse(response);
            st.ok = parsed.statusCode < 0x0400;
            st.stateCode = parsed.firstInt("printer-state", 0);
            st.stateReasons = parsed.getStrings("printer-state-reasons");
        } catch (Exception ignored) {}
        return st;
    }

    /**
     * Queries RFC 8011 job-state for a submitted print job.
     * Returns -1 if unavailable.
     */
    public static int getJobState(PrinterInfo printer, int jobId) {
        return getJobAttributes(printer, jobId).jobState;
    }

    /**
     * Sends Cancel-Job (0x0008) so a cancelled job doesn't leave the printer busy.
     */
    public static boolean cancelJob(PrinterInfo printer, int jobId) {
        return cancelJob(printer, jobId, null);
    }

    /**
     * Sends Cancel-Job (0x0008) preferring job-uri when available, falling back
     * to printer-uri + job-id. Returns a structured CancelResult.
     */
    public static boolean cancelJob(PrinterInfo printer, int jobId, String jobUri) {
        return cancelJobWithResult(printer, jobId, jobUri).accepted;
    }

    public static CancelResult cancelJobWithResult(PrinterInfo printer, int jobId, String jobUri) {
        CancelResult res = new CancelResult();
        boolean hasJobUri = jobUri != null && !jobUri.trim().isEmpty();
        if (!hasJobUri && jobId <= 0) {
            res.message = "No job identifier";
            return res;
        }

        if (hasJobUri) {
            try {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(buf);
                out.writeByte(2);
                out.writeByte(0);
                out.writeShort(IPP_OP_CANCEL_JOB);
                out.writeInt(4);

                out.writeByte(TAG_OPERATION);
                writeStringAttr(out, VAL_CHARSET, "attributes-charset", "utf-8");
                writeStringAttr(out, VAL_NATURAL_LANG, "attributes-natural-language", "en");
                writeStringAttr(out, VAL_URI, "job-uri", jobUri.trim());
                writeStringAttr(out, VAL_NAME_NO_LANG, "requesting-user-name", "MyEpsonPrint");
                out.writeByte(TAG_END);

                byte[] response = postIpp(printer, buf.toByteArray(), 3500, 4000, null, null);
                IppResponse parsed = parseResponse(response);
                res.ippStatus = parsed.statusCode;
                res.message = parsed.firstString("status-message", "");
                if (parsed.statusCode < 0x0400) {
                    res.accepted = true;
                    return res;
                }
            } catch (Exception e) {
                res.message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                // Fall back to printer-uri + job-id below
            }
        }

        if (jobId <= 0) return res;
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buf);
            out.writeByte(2);
            out.writeByte(0);
            out.writeShort(IPP_OP_CANCEL_JOB);
            out.writeInt(4);

            out.writeByte(TAG_OPERATION);
            writeStringAttr(out, VAL_CHARSET, "attributes-charset", "utf-8");
            writeStringAttr(out, VAL_NATURAL_LANG, "attributes-natural-language", "en");
            writeStringAttr(out, VAL_URI, "printer-uri", printer.getIppUri());
            writeIntAttr(out, VAL_INTEGER, "job-id", jobId);
            writeStringAttr(out, VAL_NAME_NO_LANG, "requesting-user-name", "MyEpsonPrint");
            out.writeByte(TAG_END);

            byte[] response = postIpp(printer, buf.toByteArray(), 3500, 4000, null, null);
            IppResponse parsed = parseResponse(response);
            res.ippStatus = parsed.statusCode;
            res.accepted = parsed.statusCode < 0x0400;
            res.message = parsed.firstString("status-message", "");
            AppLog.log("IPP", "Cancel-Job jobId=" + jobId
                    + " -> 0x" + Integer.toHexString(parsed.statusCode)
                    + " accepted=" + res.accepted);
            return res;
        } catch (Exception e) {
            res.accepted = false;
            res.message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return res;
        }
    }

    private static String friendlyIppError(int code, String serverMsg) {
        String label;
        switch (code) {
            case 0x040A: label = "Document format not supported"; break;
            case 0x040B: label = "Print option not supported"; break;
            case 0x0500: label = "Printer internal error"; break;
            case 0x0502: label = "Service unavailable"; break;
            case 0x0507: label = "Printer is busy — please wait a moment and try again"; break;
            default: label = "IPP error"; break;
        }
        String hex = "0x" + Integer.toHexString(code);
        return label + " (" + hex + ")" + (serverMsg == null || serverMsg.isEmpty() ? "" : ": " + serverMsg);
    }

    private static byte[] postIpp(PrinterInfo printer, byte[] payload, int connectTimeout,
                                  int readTimeout, UploadProgress progress, AtomicBoolean cancelled) throws IOException {
        return postIppWithUpgrade(printer, printer.getIppHttpUrl(), payload, connectTimeout, readTimeout, true, progress, cancelled, null);
    }

    private static byte[] postIppWithUpgrade(PrinterInfo printer, String urlStr, byte[] payload,
                                             int connectTimeout, int readTimeout, boolean allowUpgrade,
                                             UploadProgress progress, AtomicBoolean cancelled,
                                             AtomicReference<HttpURLConnection> activeConn) throws IOException {
        HttpURLConnection conn = null;
        InputStream is = null;
        OutputStream os = null;
        try {
            conn = LanHttp.openConnection(urlStr, printer.getUniqueKey());
            if (activeConn != null) activeConn.set(conn);
            if (cancelled != null && cancelled.get()) {
                throw new IOException("Upload canceled by user");
            }
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout(readTimeout);
            conn.setRequestProperty("Content-Type", "application/ipp");
            conn.setRequestProperty("Connection", "close");
            conn.setFixedLengthStreamingMode(payload.length);

            os = conn.getOutputStream();
            int chunkSize = 8192;
            int sent = 0;
            while (sent < payload.length) {
                if (cancelled != null && cancelled.get()) {
                    throw new IOException("Upload canceled by user");
                }
                int len = Math.min(chunkSize, payload.length - sent);
                os.write(payload, sent, len);
                sent += len;
                if (progress != null && payload.length > 0) {
                    progress.onUploadPercent(Math.min(100, (sent * 100) / payload.length));
                }
            }
            os.flush();
            os.close();
            os = null;

            int code = conn.getResponseCode();
            if (allowUpgrade && code == 426 && urlStr.startsWith("http://")) {
                AppLog.log("IPP", "HTTP 426 upgrade -> HTTPS for " + urlStr);
                if (activeConn != null) activeConn.compareAndSet(conn, null);
                conn.disconnect();
                conn = null;
                String httpsUrl = "https://" + urlStr.substring("http://".length());
                try {
                    byte[] res = postIppWithUpgrade(printer, httpsUrl, payload, connectTimeout, readTimeout, false, progress, cancelled, activeConn);
                    printer.ippUseTls = true;
                    return res;
                } catch (IOException tlsOnSamePort) {
                    URL u = new URL(httpsUrl);
                    if (u.getPort() != 443) {
                        String altUrl = "https://" + u.getHost() + ":443" + u.getFile();
                        byte[] res = postIppWithUpgrade(printer, altUrl, payload, connectTimeout, readTimeout, false, progress, cancelled, activeConn);
                        printer.ippUseTls = true;
                        printer.ippPort = 443;
                        return res;
                    }
                    throw tlsOnSamePort;
                }
            }
            if (allowUpgrade && (code == 301 || code == 302 || code == 307 || code == 308)) {
                String loc = conn.getHeaderField("Location");
                if (activeConn != null) activeConn.compareAndSet(conn, null);
                conn.disconnect();
                conn = null;
                if (loc != null && !loc.isEmpty()) {
                    if (!LanHttp.isSameHostRedirect(urlStr, loc)) {
                        throw new IOException("Blocked redirect to different host: " + loc);
                    }
                    URL resolved = new URL(new URL(urlStr), loc);
                    byte[] res = postIppWithUpgrade(printer, resolved.toString(), payload, connectTimeout, readTimeout, false, progress, cancelled, activeConn);
                    boolean isHttps = "https".equalsIgnoreCase(resolved.getProtocol());
                    printer.ippUseTls = isHttps;
                    int rp = resolved.getPort();
                    printer.ippPort = rp > 0 ? rp : (isHttps ? 443 : 80);
                    String rPath = resolved.getPath();
                    if (rPath != null && !rPath.isEmpty()) printer.ippPath = rPath;
                    return res;
                }
            }
            is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) throw new IOException("HTTP " + code + " from printer");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int n;
            while ((n = is.read(tmp)) != -1) out.write(tmp, 0, n);
            if (code >= 400) throw new IOException("HTTP " + code + " from printer");
            return out.toByteArray();
        } finally {
            if (activeConn != null && conn != null) activeConn.compareAndSet(conn, null);
            if (os != null) { try { os.close(); } catch (Exception ignored) {} }
            if (is != null) { try { is.close(); } catch (Exception ignored) {} }
            if (conn != null) { try { conn.disconnect(); } catch (Exception ignored) {} }
        }
    }

    private static void writeStringAttr(DataOutputStream out, byte tag, String name, String val) throws IOException {
        byte[] nb = (name == null ? "" : name).getBytes(StandardCharsets.UTF_8);
        byte[] vb = (val == null ? "" : val).getBytes(StandardCharsets.UTF_8);
        out.writeByte(tag);
        out.writeShort(nb.length);
        out.write(nb);
        out.writeShort(vb.length);
        out.write(vb);
    }

    private static void writeAdditionalString(DataOutputStream out, byte tag, String val) throws IOException {
        byte[] vb = val.getBytes(StandardCharsets.UTF_8);
        out.writeByte(tag);
        out.writeShort(0);
        out.writeShort(vb.length);
        out.write(vb);
    }

    private static void writeBorderlessMediaCol(DataOutputStream out) throws IOException {
        byte[] name = "media-col".getBytes(StandardCharsets.UTF_8);
        out.writeByte(VAL_BEGIN_COLLECTION);
        out.writeShort(name.length);
        out.write(name);
        out.writeShort(0);
        String[] margins = new String[]{
                "media-bottom-margin", "media-left-margin", "media-right-margin", "media-top-margin"
        };
        for (String m : margins) {
            byte[] mb = m.getBytes(StandardCharsets.UTF_8);
            out.writeByte(VAL_MEMBER_ATTR_NAME);
            out.writeShort(0);
            out.writeShort(mb.length);
            out.write(mb);
            out.writeByte(VAL_INTEGER);
            out.writeShort(0);
            out.writeShort(4);
            out.writeInt(0);
        }
        out.writeByte(VAL_END_COLLECTION);
        out.writeShort(0);
        out.writeShort(0);
    }

    private static void writeIntAttr(DataOutputStream out, byte tag, String name, int val) throws IOException {
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        out.writeByte(tag);
        out.writeShort(nb.length);
        out.write(nb);
        out.writeShort(4);
        out.writeInt(val);
    }

    private static void writeBooleanAttr(DataOutputStream out, String name, boolean val) throws IOException {
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        out.writeByte(VAL_BOOLEAN);
        out.writeShort(nb.length);
        out.write(nb);
        out.writeShort(1);
        out.writeByte(val ? 1 : 0);
    }

    private static String guessColor(String name) {
        if (name == null) return "#607D8B";
        String l = name.toLowerCase();
        if (l.contains("cyan")) return "#00AEEF";
        if (l.contains("magenta")) return "#EC008C";
        if (l.contains("yellow")) return "#FFD200";
        if (l.contains("black") || l.contains("bk") || l.contains("k")) return "#212121";
        return "#607D8B";
    }

    private static class IppResponse {
        int statusCode;
        Map<String, List<String>> strings = new HashMap<>();
        Map<String, List<Integer>> ints = new HashMap<>();
        Map<String, List<Boolean>> booleans = new HashMap<>();

        Boolean firstBoolean(String key) {
            List<Boolean> list = booleans.get(key);
            return (list != null && !list.isEmpty()) ? list.get(0) : null;
        }

        String firstString(String key, String fallback) {
            List<String> list = strings.get(key);
            return (list != null && !list.isEmpty()) ? list.get(0) : fallback;
        }

        int firstInt(String key, int fallback) {
            List<Integer> list = ints.get(key);
            return (list != null && !list.isEmpty()) ? list.get(0) : fallback;
        }

        List<String> getStrings(String key) {
            List<String> list = strings.get(key);
            return list != null ? list : new ArrayList<>();
        }

        List<Integer> getInts(String key) {
            List<Integer> list = ints.get(key);
            return list != null ? list : new ArrayList<>();
        }
    }

    private static IppResponse parseResponse(byte[] data) throws IOException {
        IppResponse res = new IppResponse();
        if (data == null || data.length < 8) {
            res.statusCode = 0x0500;
            return res;
        }
        DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(data));
        in.readUnsignedByte();
        in.readUnsignedByte();
        res.statusCode = in.readUnsignedShort();
        in.readInt();

        String lastName = "";
        while (in.available() > 0) {
            int tag = in.readUnsignedByte();
            if (tag == TAG_END) break;
            if (tag < 0x10) {
                lastName = "";
                continue;
            }
            if (in.available() < 2) break;
            int nameLen = in.readUnsignedShort();
            if (nameLen > 0) {
                if (in.available() < nameLen) break;
                byte[] nb = new byte[nameLen];
                in.readFully(nb);
                lastName = new String(nb, StandardCharsets.UTF_8);
            }
            if (in.available() < 2) break;
            int valLen = in.readUnsignedShort();
            if (valLen < 0 || in.available() < valLen) break;
            byte[] vb = new byte[valLen];
            in.readFully(vb);

            if (tag == VAL_INTEGER || tag == VAL_ENUM) {
                if (valLen == 4) {
                    int v = ((vb[0] & 0xFF) << 24) | ((vb[1] & 0xFF) << 16)
                            | ((vb[2] & 0xFF) << 8) | (vb[3] & 0xFF);
                    res.ints.computeIfAbsent(lastName, k -> new ArrayList<>()).add(v);
                }
            } else if (tag == VAL_BOOLEAN) {
                if (valLen == 1) {
                    res.booleans.computeIfAbsent(lastName, k -> new ArrayList<>()).add(vb[0] != 0);
                }
            } else if (tag == VAL_TEXT_NO_LANG || tag == VAL_NAME_NO_LANG
                    || tag == VAL_KEYWORD || tag == VAL_URI
                    || tag == VAL_CHARSET || tag == VAL_NATURAL_LANG || tag == VAL_MIME) {
                String s = new String(vb, StandardCharsets.UTF_8);
                res.strings.computeIfAbsent(lastName, k -> new ArrayList<>()).add(s);
            } else if (tag == 0x35 || tag == 0x36) {
                // textWithLanguage / nameWithLanguage: [2B langLen][lang][2B textLen][text]
                if (valLen >= 4) {
                    int langLen = ((vb[0] & 0xFF) << 8) | (vb[1] & 0xFF);
                    int textLenOff = 2 + langLen;
                    if (textLenOff + 2 <= valLen) {
                        int textLen = ((vb[textLenOff] & 0xFF) << 8) | (vb[textLenOff + 1] & 0xFF);
                        int textOff = textLenOff + 2;
                        if (textOff + textLen <= valLen) {
                            String s = new String(vb, textOff, textLen, StandardCharsets.UTF_8);
                            res.strings.computeIfAbsent(lastName, k -> new ArrayList<>()).add(s);
                        }
                    }
                }
            }
        }
        return res;
    }
}
