package me.print.net;

import android.content.Context;
import android.content.SharedPreferences;
import me.print.model.PrinterInfo;

public class LocalPrefs {
    private static final String PREFS = "my_epson_print_prefs";
    private static final String KEY_NAME = "printer_name";
    private static final String KEY_HOST = "printer_host";
    private static final String KEY_IPP_PORT = "printer_ipp_port";
    private static final String KEY_IPP_PATH = "printer_ipp_path";
    private static final String KEY_ESCL_PORT = "printer_escl_port";
    private static final String KEY_ESCL_PATH = "printer_escl_path";
    private static final String KEY_IPP_TLS = "printer_ipp_tls";
    private static final String KEY_ESCL_TLS = "printer_escl_tls";
    private static final String KEY_SCAN = "printer_supports_scan";

    public static void savePrinter(Context ctx, PrinterInfo info) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit()
                .putString(KEY_NAME, info.name)
                .putString(KEY_HOST, info.host)
                .putInt(KEY_IPP_PORT, info.ippPort)
                .putString(KEY_IPP_PATH, info.ippPath)
                .putInt(KEY_ESCL_PORT, info.esclPort)
                .putString(KEY_ESCL_PATH, info.esclPath)
                .putBoolean(KEY_IPP_TLS, info.ippUseTls)
                .putBoolean(KEY_ESCL_TLS, info.esclUseTls)
                .putBoolean(KEY_SCAN, info.supportsScan)
                .apply();
    }

    public static PrinterInfo loadPrinter(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String host = sp.getString(KEY_HOST, null);
        if (host == null || host.trim().isEmpty()) return null;
        PrinterInfo info = new PrinterInfo();
        info.name = sp.getString(KEY_NAME, "Epson Printer");
        info.host = host;
        info.ippPort = sp.getInt(KEY_IPP_PORT, 631);
        info.ippPath = sp.getString(KEY_IPP_PATH, "/ipp/print");
        info.esclPort = sp.getInt(KEY_ESCL_PORT, 80);
        info.esclPath = sp.getString(KEY_ESCL_PATH, "/eSCL");
        info.ippUseTls = sp.getBoolean(KEY_IPP_TLS, false);
        info.esclUseTls = sp.getBoolean(KEY_ESCL_TLS, false);
        info.supportsScan = sp.getBoolean(KEY_SCAN, true);
        info.isSaved = true;
        return info;
    }

    public static void clearPrinter(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
    }
}
