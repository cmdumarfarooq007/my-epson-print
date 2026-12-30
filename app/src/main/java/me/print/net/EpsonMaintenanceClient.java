package me.print.net;

import java.io.InputStream;
import java.net.HttpURLConnection;
import me.print.model.PrinterInfo;

/**
 * Best-effort probe for Epson WebConfig maintenance endpoints on L6460 / L6390 firmware.
 * NEVER bypasses authentication or fakes hardware maintenance success — if the printer
 * requires login or does not expose a direct trigger, it reports that honestly so the UI
 * can show guided on-panel steps and a 1-tap "Open Printer Web Page" button.
 */
public final class EpsonMaintenanceClient {
    public enum Status {
        ENDPOINT_OPEN,
        AUTH_REQUIRED,
        UNSUPPORTED
    }

    public static final class ProbeResult {
        public final Status status;
        public final String url;
        public final int httpCode;
        public final String detail;

        public ProbeResult(Status status, String url, int httpCode, String detail) {
            this.status = status;
            this.url = url;
            this.httpCode = httpCode;
            this.detail = detail;
        }
    }

    private static final String[] CANDIDATE_PATHS = new String[]{
            "/PRESENTATION/ADVANCED/INFO_MENT/TOP",
            "/PRESENTATION/HTML/TOP/INDEX.HTML",
            "/cgi-bin/dynamic/printer/config/reports.html"
    };

    private EpsonMaintenanceClient() {}

    public static ProbeResult probeMaintenance(PrinterInfo printer) {
        if (printer == null || printer.host == null || printer.host.trim().isEmpty()) {
            return new ProbeResult(Status.UNSUPPORTED, "", -1, "No printer host configured.");
        }
        String pinKey = printer.getUniqueKey();
        String[] schemes = new String[]{"https", "http"};
        for (String scheme : schemes) {
            int port = "https".equals(scheme) ? 443 : 80;
            for (String path : CANDIDATE_PATHS) {
                String url = scheme + "://" + printer.host + ":" + port + path;
                HttpURLConnection conn = null;
                InputStream is = null;
                try {
                    conn = LanHttp.openConnection(url, pinKey);
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(2500);
                    conn.setReadTimeout(2500);
                    conn.setInstanceFollowRedirects(false);
                    conn.setRequestProperty("Connection", "close");
                    int code = conn.getResponseCode();
                    if (code == 401 || code == 403) {
                        return new ProbeResult(
                                Status.AUTH_REQUIRED,
                                url,
                                code,
                                "Printer WebConfig requires administrator login.");
                    }
                    if (code >= 200 && code < 300) {
                        // Read small snippet to detect login page / password gate
                        is = conn.getInputStream();
                        byte[] buf = new byte[1024];
                        int n = is.read(buf);
                        String snippet = n > 0 ? new String(buf, 0, n).toLowerCase() : "";
                        if (snippet.contains("type=\"password\"") || snippet.contains("login")) {
                            return new ProbeResult(
                                    Status.AUTH_REQUIRED,
                                    url,
                                    code,
                                    "Printer WebConfig shows a password login screen.");
                        }
                        if (path.contains("INFO_MENT")) {
                            return new ProbeResult(
                                    Status.ENDPOINT_OPEN,
                                    url,
                                    code,
                                    "Epson maintenance page is reachable in WebConfig.");
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (is != null) { try { is.close(); } catch (Exception ignored) {} }
                    if (conn != null) { try { conn.disconnect(); } catch (Exception ignored) {} }
                }
            }
        }
        return new ProbeResult(
                Status.UNSUPPORTED,
                printer.getWebConfigUrl(),
                -1,
                "Direct app-triggered maintenance is not exposed on this printer firmware.");
    }
}
