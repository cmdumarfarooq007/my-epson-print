package me.print.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class PrinterInfo implements Serializable {
    public String name;
    public String host;
    public int ippPort = 631;
    public String ippPath = "/ipp/print";
    public int esclPort = 80;
    public String esclPath = "/eSCL";
    public boolean ippUseTls = false;
    public boolean esclUseTls = false;
    public boolean supportsScan = false;
    public boolean supportsPrint = true;
    public boolean isSaved = false;
    public String wifiSsid = "";
    public String wifiPassword = "";

    public PrinterInfo() {}

    public PrinterInfo(String name, String host) {
        this.name = name;
        this.host = host;
    }

    public String getIppHttpUrl() {
        String p = ippPath.startsWith("/") ? ippPath : "/" + ippPath;
        String scheme = ippUseTls ? "https" : "http";
        return scheme + "://" + host + ":" + ippPort + p;
    }

    public String getIppUri() {
        String p = ippPath.startsWith("/") ? ippPath : "/" + ippPath;
        String scheme = ippUseTls ? "ipps" : "ipp";
        return scheme + "://" + host + ":" + ippPort + p;
    }

    public String getEsclBaseUrl() {
        String p = esclPath.startsWith("/") ? esclPath : "/" + esclPath;
        if (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        String scheme = esclUseTls ? "https" : "http";
        return scheme + "://" + host + ":" + esclPort + p;
    }

    public String getWebConfigUrl() {
        return "http://" + host + "/";
    }

    public String getDisplayModel() {
        if (name != null && !name.isEmpty()) return name;
        return "Epson Printer (" + host + ")";
    }

    /**
     * Unique identity supporting multiple Wi-Fi Direct printers that share 192.168.223.1.
     */
    public String getUniqueKey() {
        String h = host == null ? "" : host.trim().toLowerCase();
        String s = wifiSsid == null ? "" : wifiSsid.trim().toLowerCase();
        return s.isEmpty() ? h : (h + "|" + s);
    }

    /**
     * Normalizes model name (e.g. "EPSON L6460 Series" -> "l6460") so Router and
     * Wi-Fi Direct entries for the same physical printer can be deduplicated.
     */
    public String normalizedModelKey() {
        String raw = name == null ? "" : name.toLowerCase();
        raw = raw.replace("epson", "")
                .replace("series", "")
                .replace("ecotank", "")
                .replaceAll("[^a-z0-9]", "");
        return raw.isEmpty() ? getUniqueKey() : raw;
    }

    /**
     * When both a Router IP entry (empty wifiSsid) and a Wi-Fi Direct entry exist
     * for the same physical printer model, keeps the Router IP entry automatically.
     */
    public static List<PrinterInfo> deduplicatePreferRouter(List<PrinterInfo> printers) {
        List<PrinterInfo> result = new ArrayList<>();
        java.util.Map<String, Integer> modelToIdx = new java.util.LinkedHashMap<>();
        for (PrinterInfo p : printers) {
            String key = p.normalizedModelKey();
            boolean isRouter = (p.wifiSsid == null || p.wifiSsid.trim().isEmpty());
            Integer existingIdx = modelToIdx.get(key);
            if (existingIdx == null) {
                modelToIdx.put(key, result.size());
                result.add(p);
            } else {
                PrinterInfo existing = result.get(existingIdx);
                boolean existingIsRouter = (existing.wifiSsid == null || existing.wifiSsid.trim().isEmpty());
                if (isRouter && !existingIsRouter) {
                    result.set(existingIdx, p);
                }
            }
        }
        return result;
    }

    public boolean isKnownEcoTank() {
        String lower = (name == null ? "" : name).toLowerCase();
        return lower.contains("l6460") || lower.contains("l6390") || lower.contains("epson");
    }

    public static class PrinterStatus {
        public String model = "";
        public int stateCode = 0; // 3=idle, 4=processing, 5=stopped
        public String stateText = "Unknown";
        public List<String> stateReasons = new ArrayList<>();
        public List<InkLevel> inkLevels = new ArrayList<>();
        public List<String> supportedFormats = new ArrayList<>();
        public List<String> supportedSides = new ArrayList<>();
        public PrinterCapabilities capabilities = new PrinterCapabilities();
        public String errorMessage = null;
        public boolean ok = false;
    }

    public static class InkLevel {
        public String name;
        public int level; // 0-100, or -1/-2/-3 unknown
        public String colorHex;
        public String markerType = "";
        public boolean isWaste = false;

        public InkLevel(String name, int level, String colorHex) {
            this(name, level, colorHex, "");
        }

        public InkLevel(String name, int level, String colorHex, String markerType) {
            this.name = name;
            this.level = level;
            this.colorHex = colorHex;
            this.markerType = markerType == null ? "" : markerType;
            String nl = name == null ? "" : name.toLowerCase();
            String tl = this.markerType.toLowerCase();
            this.isWaste = tl.contains("waste")
                    || nl.contains("maintenance")
                    || nl.contains("waste")
                    || nl.contains("absorber")
                    || nl.contains("ink pad");
        }
    }
}
