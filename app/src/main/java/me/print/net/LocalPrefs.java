package me.print.net;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import me.print.model.PrinterInfo;
import org.json.JSONArray;
import org.json.JSONObject;

public class LocalPrefs {
    private static final Object LOCK = new Object();

    private static final String PREFS = "my_epson_print_prefs";
    private static final String KEY_PRINTERS_JSON = "saved_printers_json";
    private static final String KEY_ACTIVE_HOST = "active_printer_host";

    // Legacy single-printer keys for seamless migration
    private static final String KEY_NAME = "printer_name";
    private static final String KEY_HOST = "printer_host";
    private static final String KEY_IPP_PORT = "printer_ipp_port";
    private static final String KEY_IPP_PATH = "printer_ipp_path";
    private static final String KEY_ESCL_PORT = "printer_escl_port";
    private static final String KEY_ESCL_PATH = "printer_escl_path";
    private static final String KEY_IPP_TLS = "printer_ipp_tls";
    private static final String KEY_ESCL_TLS = "printer_escl_tls";
    private static final String KEY_SCAN = "printer_supports_scan";

    // Saved print settings keys
    private static final String KEY_SET_PAPER = "set_paper";
    private static final String KEY_SET_MEDIA_KEYWORD = "set_media_keyword";
    private static final String KEY_SET_BORDERLESS = "set_borderless";
    private static final String KEY_SET_GRAYSCALE = "set_grayscale";
    private static final String KEY_SET_QUALITY = "set_quality";
    private static final String KEY_SET_DUPLEX = "set_duplex";
    private static final String KEY_SET_SYSTEM_PRINT = "set_system_print";
    private static final String KEY_SET_MEDIA_TYPE = "set_media_type";
    private static final String KEY_SET_PAPER_SOURCE = "set_paper_source";
    private static final String KEY_SET_PRINT_DATE = "set_print_date";
    private static final String KEY_SET_AUTO_CORRECT = "set_auto_correct";
    private static final String KEY_SET_SHARPNESS = "set_sharpness";
    private static final String KEY_SET_DENSITY = "set_density";

    // Saved scan settings keys (unused Gamma removed)
    private static final String KEY_SCAN_SOURCE = "scan_source";
    private static final String KEY_SCAN_SIZE = "scan_size";
    private static final String KEY_SCAN_COLOR = "scan_color";
    private static final String KEY_SCAN_DPI = "scan_dpi";
    private static final String KEY_SCAN_FORMAT = "scan_format";
    private static final String KEY_SCAN_DUPLEX = "scan_duplex";
    private static final String KEY_PRINT_HISTORY = "print_history_json";
    private static final String KEY_SHOW_ALL_NEARBY = "show_all_nearby_printers";
    private static final int MAX_HISTORY = 15;

    public static boolean isShowAllNearbyPrinters(Context ctx) {
        synchronized (LOCK) {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_SHOW_ALL_NEARBY, false);
        }
    }

    public static void setShowAllNearbyPrinters(Context ctx, boolean showAll) {
        synchronized (LOCK) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_SHOW_ALL_NEARBY, showAll)
                    .apply();
        }
    }

    public static class PrintHistoryItem {
        public String title = "";
        public String uri = "";
        public boolean isPdf = false;
        public String printerName = "";
        public int copies = 1;
        public long timestampMs = 0L;
    }

    public static void addPrintHistory(Context ctx, PrintHistoryItem item) {
        if (item == null || item.uri == null || item.uri.trim().isEmpty()) return;
        synchronized (LOCK) {
            List<PrintHistoryItem> list = loadPrintHistoryLocked(ctx);
            list.removeIf(h -> item.uri.equals(h.uri) && item.isPdf == h.isPdf);
            list.add(0, item);
            while (list.size() > MAX_HISTORY) {
                list.remove(list.size() - 1);
            }
            JSONArray arr = new JSONArray();
            for (PrintHistoryItem h : list) {
                JSONObject o = new JSONObject();
                try {
                    o.put("title", h.title == null ? "" : h.title);
                    o.put("uri", h.uri);
                    o.put("isPdf", h.isPdf);
                    o.put("printerName", h.printerName == null ? "" : h.printerName);
                    o.put("copies", h.copies);
                    o.put("ts", h.timestampMs);
                } catch (Exception ignored) {}
                arr.put(o);
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_PRINT_HISTORY, arr.toString())
                    .apply();
        }
    }

    public static List<PrintHistoryItem> loadPrintHistory(Context ctx) {
        synchronized (LOCK) {
            return loadPrintHistoryLocked(ctx);
        }
    }

    private static List<PrintHistoryItem> loadPrintHistoryLocked(Context ctx) {
        List<PrintHistoryItem> list = new ArrayList<>();
        String json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PRINT_HISTORY, null);
        if (json == null || json.isEmpty()) return list;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                PrintHistoryItem h = new PrintHistoryItem();
                h.title = o.optString("title", "Document");
                h.uri = o.optString("uri", "");
                h.isPdf = o.optBoolean("isPdf", false);
                h.printerName = o.optString("printerName", "");
                h.copies = o.optInt("copies", 1);
                h.timestampMs = o.optLong("ts", 0L);
                if (!h.uri.isEmpty()) list.add(h);
            }
        } catch (Exception ignored) {}
        return list;
    }

    public static class ScanSettings {
        public int sourceIdx = 0; // 0=Document Table, 1=ADF
        public int sizeIdx = 0;   // 0=A4, 1=Letter
        public int colorIdx = 0;  // 0=Color, 1=Grayscale, 2=B&W
        public int dpiIdx = 0;    // 0=150dpi, 1=300dpi, 2=600dpi
        public int formatIdx = 0; // 0=JPEG, 1=PDF
        public boolean duplex = false;
    }

    public static void saveScanSettings(Context ctx, ScanSettings s) {
        synchronized (LOCK) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putInt(KEY_SCAN_SOURCE, s.sourceIdx)
                    .putInt(KEY_SCAN_SIZE, s.sizeIdx)
                    .putInt(KEY_SCAN_COLOR, s.colorIdx)
                    .putInt(KEY_SCAN_DPI, s.dpiIdx)
                    .putInt(KEY_SCAN_FORMAT, s.formatIdx)
                    .putBoolean(KEY_SCAN_DUPLEX, s.duplex)
                    .apply();
        }
    }

    private static final String KEY_SCAN_SETTINGS_BY_PRINTER = "scan_settings_by_printer_json";

    public static void saveScanSettings(Context ctx, String printerKey, ScanSettings s) {
        if (s == null) return;
        saveScanSettings(ctx, s);
        if (printerKey == null || printerKey.trim().isEmpty()) return;
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            try {
                JSONObject root = new JSONObject(sp.getString(KEY_SCAN_SETTINGS_BY_PRINTER, "{}"));
                JSONObject o = new JSONObject();
                o.put("sourceIdx", s.sourceIdx);
                o.put("sizeIdx", s.sizeIdx);
                o.put("colorIdx", s.colorIdx);
                o.put("dpiIdx", s.dpiIdx);
                o.put("formatIdx", s.formatIdx);
                o.put("duplex", s.duplex);
                root.put(printerKey.trim().toLowerCase(), o);
                sp.edit().putString(KEY_SCAN_SETTINGS_BY_PRINTER, root.toString()).apply();
            } catch (Exception ignored) {}
        }
    }

    public static ScanSettings loadScanSettings(Context ctx, String printerKey) {
        if (printerKey == null || printerKey.trim().isEmpty()) return loadScanSettings(ctx);
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            try {
                JSONObject root = new JSONObject(sp.getString(KEY_SCAN_SETTINGS_BY_PRINTER, "{}"));
                JSONObject o = root.optJSONObject(printerKey.trim().toLowerCase());
                if (o != null) {
                    ScanSettings s = new ScanSettings();
                    s.sourceIdx = o.optInt("sourceIdx", 0);
                    s.sizeIdx = o.optInt("sizeIdx", 0);
                    s.colorIdx = o.optInt("colorIdx", 0);
                    s.dpiIdx = o.optInt("dpiIdx", 0);
                    s.formatIdx = o.optInt("formatIdx", 0);
                    s.duplex = o.optBoolean("duplex", false);
                    return s;
                }
            } catch (Exception ignored) {}
        }
        return loadScanSettings(ctx);
    }

    public static ScanSettings loadScanSettings(Context ctx) {
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            ScanSettings s = new ScanSettings();
            s.sourceIdx = sp.getInt(KEY_SCAN_SOURCE, 0);
            s.sizeIdx = sp.getInt(KEY_SCAN_SIZE, 0);
            s.colorIdx = sp.getInt(KEY_SCAN_COLOR, 0);
            s.dpiIdx = sp.getInt(KEY_SCAN_DPI, 0);
            s.formatIdx = sp.getInt(KEY_SCAN_FORMAT, 0);
            s.duplex = sp.getBoolean(KEY_SCAN_DUPLEX, false);
            return s;
        }
    }

    public static class PrintSettings {
        public int paper = 0;
        public String mediaKeyword = "";
        public boolean borderless = false;
        public boolean grayscale = false;
        public int qualityIdx = 1;
        public int duplexIdx = 0;
        public boolean useSystemPrint = false;
        public int mediaTypeIdx = 0;
        public int paperSourceIdx = 0;
        public boolean printDate = false;
        public boolean autoCorrect = false;
        public boolean sharpness = false;
        public int density = 0; // -4 (lighter) .. 0 (Standard) .. +4 (darker)
    }

    private static final String KEY_SETTINGS_BY_PRINTER = "settings_by_printer_json";
    private static final String KEY_CAPS_BY_PRINTER = "caps_by_printer_json";

    public static void saveCapabilities(Context ctx, String printerKey, me.print.model.PrinterCapabilities caps) {
        if (printerKey == null || printerKey.trim().isEmpty() || caps == null) return;
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            try {
                JSONObject root = new JSONObject(sp.getString(KEY_CAPS_BY_PRINTER, "{}"));
                JSONObject o = new JSONObject();
                o.put("fromPrinter", caps.fromPrinter);
                o.put("duplexLong", caps.supportsDuplexLongEdge);
                o.put("duplexShort", caps.supportsDuplexShortEdge);
                o.put("color", caps.supportsColor);
                o.put("borderless", caps.supportsBorderless);
                o.put("media", new JSONArray(caps.supportedMedia));
                o.put("mediaTypes", new JSONArray(caps.supportedMediaTypes));
                o.put("mediaSources", new JSONArray(caps.supportedMediaSources));
                o.put("qualities", new JSONArray(caps.supportedQualities));
                o.put("formats", new JSONArray(caps.supportedFormats));
                o.put("ops", new JSONArray(caps.supportedOperations));
                o.put("pwgSheetBack", caps.pwgSheetBack == null ? "" : caps.pwgSheetBack);
                root.put(printerKey.trim().toLowerCase(), o);
                sp.edit().putString(KEY_CAPS_BY_PRINTER, root.toString()).apply();
            } catch (Exception ignored) {}
        }
    }

    public static me.print.model.PrinterCapabilities loadCapabilities(Context ctx, String printerKey) {
        me.print.model.PrinterCapabilities caps = new me.print.model.PrinterCapabilities();
        if (printerKey == null || printerKey.trim().isEmpty()) return caps;
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            try {
                JSONObject root = new JSONObject(sp.getString(KEY_CAPS_BY_PRINTER, "{}"));
                JSONObject o = root.optJSONObject(printerKey.trim().toLowerCase());
                if (o == null) return caps;
                caps.fromPrinter = o.optBoolean("fromPrinter", false);
                caps.supportsDuplexLongEdge = o.optBoolean("duplexLong", true);
                caps.supportsDuplexShortEdge = o.optBoolean("duplexShort", true);
                caps.supportsColor = o.optBoolean("color", true);
                caps.supportsBorderless = o.optBoolean("borderless", true);
                caps.supportedMedia = jsonToStringList(o.optJSONArray("media"));
                caps.supportedMediaTypes = jsonToStringList(o.optJSONArray("mediaTypes"));
                caps.supportedMediaSources = jsonToStringList(o.optJSONArray("mediaSources"));
                caps.supportedQualities = jsonToIntList(o.optJSONArray("qualities"));
                caps.supportedFormats = jsonToStringList(o.optJSONArray("formats"));
                caps.supportedOperations = jsonToIntList(o.optJSONArray("ops"));
                caps.pwgSheetBack = o.optString("pwgSheetBack", "");
            } catch (Exception ignored) {}
        }
        return caps;
    }

    private static List<String> jsonToStringList(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, null);
            if (s != null) out.add(s);
        }
        return out;
    }

    private static List<Integer> jsonToIntList(JSONArray arr) {
        List<Integer> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            out.add(arr.optInt(i, 0));
        }
        return out;
    }

    public static void savePrintSettings(Context ctx, String printerKey, PrintSettings s) {
        if (s == null) return;
        savePrintSettings(ctx, s); // keep global fallback updated
        if (printerKey == null || printerKey.trim().isEmpty()) return;
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            try {
                JSONObject root = new JSONObject(sp.getString(KEY_SETTINGS_BY_PRINTER, "{}"));
                JSONObject o = new JSONObject();
                o.put("paper", s.paper);
                o.put("mediaKeyword", s.mediaKeyword == null ? "" : s.mediaKeyword);
                o.put("borderless", s.borderless);
                o.put("grayscale", s.grayscale);
                o.put("qualityIdx", s.qualityIdx);
                o.put("duplexIdx", s.duplexIdx);
                o.put("useSystemPrint", s.useSystemPrint);
                o.put("mediaTypeIdx", s.mediaTypeIdx);
                o.put("paperSourceIdx", s.paperSourceIdx);
                o.put("printDate", s.printDate);
                o.put("autoCorrect", s.autoCorrect);
                o.put("sharpness", s.sharpness);
                o.put("density", me.print.print.PrintDensityHelper.clamp(s.density));
                root.put(printerKey.trim().toLowerCase(), o);
                sp.edit().putString(KEY_SETTINGS_BY_PRINTER, root.toString()).apply();
            } catch (Exception ignored) {}
        }
    }

    public static PrintSettings loadPrintSettings(Context ctx, String printerKey) {
        if (printerKey == null || printerKey.trim().isEmpty()) {
            return loadPrintSettings(ctx);
        }
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            try {
                JSONObject root = new JSONObject(sp.getString(KEY_SETTINGS_BY_PRINTER, "{}"));
                JSONObject o = root.optJSONObject(printerKey.trim().toLowerCase());
                if (o != null) {
                    PrintSettings s = new PrintSettings();
                    s.paper = o.optInt("paper", 0);
                    s.mediaKeyword = o.optString("mediaKeyword", "");
                    s.borderless = o.optBoolean("borderless", false);
                    s.grayscale = o.optBoolean("grayscale", false);
                    s.qualityIdx = o.optInt("qualityIdx", 1);
                    s.duplexIdx = o.optInt("duplexIdx", 0);
                    s.useSystemPrint = o.optBoolean("useSystemPrint", false);
                    s.mediaTypeIdx = o.optInt("mediaTypeIdx", 0);
                    s.paperSourceIdx = o.optInt("paperSourceIdx", 0);
                    s.printDate = o.optBoolean("printDate", false);
                    s.autoCorrect = o.optBoolean("autoCorrect", false);
                    s.sharpness = o.optBoolean("sharpness", false);
                    s.density = me.print.print.PrintDensityHelper.clamp(o.optInt("density", 0));
                    return s;
                }
            } catch (Exception ignored) {}
        }
        // Return clean defaults for a newly selected printer so settings never leak
        return new PrintSettings();
    }

    public static void savePrintSettings(Context ctx, PrintSettings s) {
        synchronized (LOCK) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putInt(KEY_SET_PAPER, s.paper)
                    .putString(KEY_SET_MEDIA_KEYWORD, s.mediaKeyword == null ? "" : s.mediaKeyword)
                    .putBoolean(KEY_SET_BORDERLESS, s.borderless)
                    .putBoolean(KEY_SET_GRAYSCALE, s.grayscale)
                    .putInt(KEY_SET_QUALITY, s.qualityIdx)
                    .putInt(KEY_SET_DUPLEX, s.duplexIdx)
                    .putBoolean(KEY_SET_SYSTEM_PRINT, s.useSystemPrint)
                    .putInt(KEY_SET_MEDIA_TYPE, s.mediaTypeIdx)
                    .putInt(KEY_SET_PAPER_SOURCE, s.paperSourceIdx)
                    .putBoolean(KEY_SET_PRINT_DATE, s.printDate)
                    .putBoolean(KEY_SET_AUTO_CORRECT, s.autoCorrect)
                    .putBoolean(KEY_SET_SHARPNESS, s.sharpness)
                    .putInt(KEY_SET_DENSITY, me.print.print.PrintDensityHelper.clamp(s.density))
                    .apply();
        }
    }

    public static PrintSettings loadPrintSettings(Context ctx) {
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            PrintSettings s = new PrintSettings();
            s.paper = sp.getInt(KEY_SET_PAPER, 0);
            s.mediaKeyword = sp.getString(KEY_SET_MEDIA_KEYWORD, "");
            s.borderless = sp.getBoolean(KEY_SET_BORDERLESS, false);
            s.grayscale = sp.getBoolean(KEY_SET_GRAYSCALE, false);
            s.qualityIdx = sp.getInt(KEY_SET_QUALITY, 1);
            s.duplexIdx = sp.getInt(KEY_SET_DUPLEX, 0);
            s.useSystemPrint = sp.getBoolean(KEY_SET_SYSTEM_PRINT, false);
            s.mediaTypeIdx = sp.getInt(KEY_SET_MEDIA_TYPE, 0);
            s.paperSourceIdx = sp.getInt(KEY_SET_PAPER_SOURCE, 0);
            s.printDate = sp.getBoolean(KEY_SET_PRINT_DATE, false);
            s.autoCorrect = sp.getBoolean(KEY_SET_AUTO_CORRECT, false);
            s.sharpness = sp.getBoolean(KEY_SET_SHARPNESS, false);
            s.density = me.print.print.PrintDensityHelper.clamp(sp.getInt(KEY_SET_DENSITY, 0));
            return s;
        }
    }

    public static List<PrinterInfo> loadAllPrinters(Context ctx) {
        synchronized (LOCK) {
            return loadAllPrintersLocked(ctx);
        }
    }

    private static List<PrinterInfo> loadAllPrintersLocked(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        List<PrinterInfo> list = new ArrayList<>();
        String json = sp.getString(KEY_PRINTERS_JSON, null);
        boolean migratedPlaintext = false;
        if (json != null && !json.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    String rawPwd = obj.optString("wifiPassword", "");
                    if (!rawPwd.isEmpty() && !rawPwd.startsWith("enc:")) {
                        migratedPlaintext = true;
                    }
                    PrinterInfo p = fromJson(obj);
                    if (p != null) list.add(p);
                }
            } catch (Exception ignored) {}
        }
        if (migratedPlaintext && !list.isEmpty()) {
            String active = sp.getString(KEY_ACTIVE_HOST, sp.getString(KEY_HOST, null));
            persistListLocked(ctx, list, active);
        }
        if (list.isEmpty()) {
            String legacyHost = sp.getString(KEY_HOST, null);
            if (legacyHost != null && !legacyHost.trim().isEmpty()) {
                PrinterInfo info = new PrinterInfo();
                info.name = sp.getString(KEY_NAME, "Epson Printer");
                info.host = legacyHost;
                info.ippPort = sp.getInt(KEY_IPP_PORT, 631);
                info.ippPath = sp.getString(KEY_IPP_PATH, "/ipp/print");
                info.esclPort = sp.getInt(KEY_ESCL_PORT, 80);
                info.esclPath = sp.getString(KEY_ESCL_PATH, "/eSCL");
                info.ippUseTls = sp.getBoolean(KEY_IPP_TLS, false);
                info.esclUseTls = sp.getBoolean(KEY_ESCL_TLS, false);
                info.supportsScan = sp.getBoolean(KEY_SCAN, true);
                info.isSaved = true;
                list.add(info);
            }
        }
        return list;
    }

    /**
     * Saves or updates a printer AND sets it as the active printer.
     * Use updatePrinterMetadata() from background status checks so active printer never changes.
     */
    public static void savePrinter(Context ctx, PrinterInfo info) {
        if (info == null || info.host == null || info.host.trim().isEmpty()) return;
        synchronized (LOCK) {
            info.isSaved = true;
            String key = info.getUniqueKey();
            List<PrinterInfo> all = loadAllPrintersLocked(ctx);
            boolean replaced = false;
            for (int i = 0; i < all.size(); i++) {
                if (key.equals(all.get(i).getUniqueKey())) {
                    all.set(i, info);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                all.add(info);
            }
            persistListLocked(ctx, all, key);
        }
    }

    /**
     * Thread-safe metadata update (TLS flags, ports) that NEVER changes the active printer.
     */
    public static void updatePrinterMetadata(Context ctx, PrinterInfo info) {
        if (info == null || info.host == null || info.host.trim().isEmpty()) return;
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String currentActive = sp.getString(KEY_ACTIVE_HOST, sp.getString(KEY_HOST, null));
            String key = info.getUniqueKey();
            List<PrinterInfo> all = loadAllPrintersLocked(ctx);
            boolean updated = false;
            for (int i = 0; i < all.size(); i++) {
                PrinterInfo existing = all.get(i);
                if (key.equals(existing.getUniqueKey())) {
                    existing.ippPort = info.ippPort;
                    existing.ippPath = info.ippPath;
                    existing.ippUseTls = info.ippUseTls;
                    existing.esclPort = info.esclPort;
                    existing.esclPath = info.esclPath;
                    existing.esclUseTls = info.esclUseTls;
                    updated = true;
                    break;
                }
            }
            if (updated) {
                persistListLocked(ctx, all, currentActive);
            }
        }
    }

    public static void deletePrinter(Context ctx, String hostOrKey) {
        if (hostOrKey == null) return;
        List<String> removedKeys = new ArrayList<>();
        synchronized (LOCK) {
            List<PrinterInfo> all = loadAllPrintersLocked(ctx);
            for (PrinterInfo p : all) {
                if (hostOrKey.equalsIgnoreCase(p.getUniqueKey()) || hostOrKey.equalsIgnoreCase(p.host)) {
                    removedKeys.add(p.getUniqueKey());
                }
            }
            all.removeIf(p -> hostOrKey.equalsIgnoreCase(p.getUniqueKey()) || hostOrKey.equalsIgnoreCase(p.host));
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String active = sp.getString(KEY_ACTIVE_HOST, null);
            if (active != null && (hostOrKey.equalsIgnoreCase(active) || removedKeys.contains(active))) {
                active = all.isEmpty() ? null : all.get(0).getUniqueKey();
            }
            persistListLocked(ctx, all, active);
            sp.edit().remove(KEY_HOST).remove(KEY_NAME).apply();
        }
        if (removedKeys.isEmpty()) {
            LanHttp.clearPin(ctx, hostOrKey);
        } else {
            for (String k : removedKeys) {
                LanHttp.clearPin(ctx, k);
            }
        }
    }

    public static void setActivePrinter(Context ctx, PrinterInfo info) {
        savePrinter(ctx, info);
    }

    public static PrinterInfo loadPrinter(Context ctx) {
        synchronized (LOCK) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            List<PrinterInfo> all = loadAllPrintersLocked(ctx);
            if (all.isEmpty()) return null;
            String activeKey = sp.getString(KEY_ACTIVE_HOST, sp.getString(KEY_HOST, null));
            if (activeKey != null) {
                for (PrinterInfo p : all) {
                    if (activeKey.equalsIgnoreCase(p.getUniqueKey()) || activeKey.equalsIgnoreCase(p.host)) {
                        return p;
                    }
                }
            }
            return all.get(0);
        }
    }

    public static void clearPrinter(Context ctx) {
        synchronized (LOCK) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove(KEY_PRINTERS_JSON)
                    .remove(KEY_ACTIVE_HOST)
                    .remove(KEY_HOST)
                    .apply();
        }
    }

    private static void persistListLocked(Context ctx, List<PrinterInfo> list, String activeHost) {
        JSONArray arr = new JSONArray();
        for (PrinterInfo p : list) {
            arr.put(toJson(p));
        }
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        ed.putString(KEY_PRINTERS_JSON, arr.toString());
        ed.remove(KEY_HOST);
        if (activeHost != null) {
            ed.putString(KEY_ACTIVE_HOST, activeHost);
        } else {
            ed.remove(KEY_ACTIVE_HOST);
        }
        ed.apply();
    }

    private static JSONObject toJson(PrinterInfo p) {
        JSONObject o = new JSONObject();
        try {
            o.put("name", p.name);
            o.put("host", p.host);
            o.put("ippPort", p.ippPort);
            o.put("ippPath", p.ippPath);
            o.put("esclPort", p.esclPort);
            o.put("esclPath", p.esclPath);
            o.put("ippUseTls", p.ippUseTls);
            o.put("esclUseTls", p.esclUseTls);
            o.put("supportsScan", p.supportsScan);
            o.put("supportsPrint", p.supportsPrint);
            o.put("wifiSsid", p.wifiSsid == null ? "" : p.wifiSsid);
            // Encrypt Wi-Fi Direct password with Android Keystore AES-256-GCM
            o.put("wifiPassword", KeystoreCrypto.encrypt(p.wifiPassword));
        } catch (Exception ignored) {}
        return o;
    }

    private static PrinterInfo fromJson(JSONObject o) {
        String host = o.optString("host", "").trim();
        if (host.isEmpty()) return null;
        PrinterInfo p = new PrinterInfo();
        p.name = o.optString("name", "Epson Printer");
        p.host = host;
        p.ippPort = o.optInt("ippPort", 631);
        p.ippPath = o.optString("ippPath", "/ipp/print");
        p.esclPort = o.optInt("esclPort", 80);
        p.esclPath = o.optString("esclPath", "/eSCL");
        p.ippUseTls = o.optBoolean("ippUseTls", false);
        p.esclUseTls = o.optBoolean("esclUseTls", false);
        p.supportsScan = o.optBoolean("supportsScan", true);
        p.supportsPrint = o.optBoolean("supportsPrint", true);
        p.wifiSsid = o.optString("wifiSsid", "");
        p.wifiPassword = KeystoreCrypto.decrypt(o.optString("wifiPassword", ""));
        p.isSaved = true;
        return p;
    }
}
