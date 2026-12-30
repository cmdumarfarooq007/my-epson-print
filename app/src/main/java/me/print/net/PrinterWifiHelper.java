package me.print.net;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import androidx.annotation.NonNull;
import me.print.model.PrinterInfo;
import me.print.ui.AppDialog;

/**
 * Connects and binds app traffic to a printer's Wi-Fi Direct hotspot on Android 10+.
 * Uses the official WifiNetworkSpecifier API (Android shows a 1-tap system confirmation).
 */
public class PrinterWifiHelper {
    public interface Callback {
        void onConnected();
        void onUnavailable(String reason);
    }

    private static final Object CB_LOCK = new Object();
    private static ConnectivityManager.NetworkCallback activeCallback;
    private static volatile String cachedSsid = "";

    public static void setCachedSsid(String ssid) {
        cachedSsid = cleanSsid(ssid);
    }

    /**
     * Returns lowercase Wi-Fi SSIDs currently visible in range (powered on).
     * Requires ACCESS_FINE_LOCATION permission on Android 9+; returns empty set if unavailable.
     */
    public static java.util.Set<String> getVisibleSsids(Context ctx) {
        java.util.Set<String> result = new java.util.HashSet<>();
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null || !wm.isWifiEnabled()) return result;
            java.util.List<android.net.wifi.ScanResult> scans = wm.getScanResults();
            if (scans != null) {
                for (android.net.wifi.ScanResult sr : scans) {
                    if (sr.SSID != null && !sr.SSID.trim().isEmpty()) {
                        result.add(sr.SSID.trim().toLowerCase());
                    }
                }
            }
        } catch (SecurityException ignored) {
        } catch (Exception ignored) {}
        return result;
    }

    public static boolean hasLocationPermission(Context ctx) {
        return androidx.core.content.ContextCompat.checkSelfPermission(
                ctx, android.Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    public static boolean isLocationEnabled(Context ctx) {
        try {
            android.location.LocationManager lm = (android.location.LocationManager)
                    ctx.getApplicationContext().getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return false;
            return androidx.core.location.LocationManagerCompat.isLocationEnabled(lm);
        } catch (Exception e) {
            return false;
        }
    }

    public static void startWifiScan(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.isWifiEnabled()) {
                wm.startScan();
            }
        } catch (Exception ignored) {}
    }

    /**
     * Returns original-case SSIDs for nearby Epson Wi-Fi Direct printers (e.g. DIRECT-RF-EPSON-L6460 Series).
     * Reads cached scan results immediately without forcing a redundant scan trigger.
     */
    public static java.util.List<String> getVisibleEpsonDirectSsids(Context ctx) {
        return getVisibleEpsonDirectSsids(ctx, true);
    }

    public static java.util.List<String> getVisibleEpsonDirectSsids(Context ctx, boolean triggerScan) {
        java.util.List<String> result = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null || !wm.isWifiEnabled()) return result;
            if (triggerScan) {
                try { wm.startScan(); } catch (Exception ignored) {}
            }
            java.util.List<android.net.wifi.ScanResult> scans = wm.getScanResults();
            if (scans != null) {
                for (android.net.wifi.ScanResult sr : scans) {
                    if (sr.SSID == null) continue;
                    String raw = sr.SSID.trim();
                    if (isEpsonDirectSsid(raw) && seen.add(raw.toLowerCase())) {
                        result.add(raw);
                    }
                }
            }
        } catch (SecurityException ignored) {
        } catch (Exception ignored) {}
        return result;
    }

    public static boolean isEpsonDirectSsid(String ssid) {
        if (ssid == null) return false;
        String lower = ssid.trim().toLowerCase();
        return lower.startsWith("direct-") && lower.contains("epson");
    }

    public static String extractModelFromDirectSsid(String ssid) {
        if (ssid == null || ssid.trim().isEmpty()) return "EPSON Printer";
        String s = ssid.trim();
        int idx = s.toUpperCase().indexOf("EPSON");
        if (idx >= 0) {
            return s.substring(idx).replace('-', ' ').trim();
        }
        return s;
    }

    public static String getConnectedSsid(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network bound = cm.getBoundNetworkForProcess();
                if (bound != null) {
                    NetworkCapabilities bc = cm.getNetworkCapabilities(bound);
                    if (bc != null && bc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            android.net.TransportInfo ti = bc.getTransportInfo();
                            if (ti instanceof android.net.wifi.WifiInfo) {
                                String s = cleanSsid(((android.net.wifi.WifiInfo) ti).getSSID());
                                if (!s.isEmpty()) return s;
                            }
                        }
                    }
                }
                Network active = cm.getActiveNetwork();
                if (active != null) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            android.net.TransportInfo ti = caps.getTransportInfo();
                            if (ti instanceof android.net.wifi.WifiInfo) {
                                String s = cleanSsid(((android.net.wifi.WifiInfo) ti).getSSID());
                                if (!s.isEmpty()) return s;
                            }
                        }
                    }
                }
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            android.net.TransportInfo ti = caps.getTransportInfo();
                            if (ti instanceof android.net.wifi.WifiInfo) {
                                String s = cleanSsid(((android.net.wifi.WifiInfo) ti).getSSID());
                                if (!s.isEmpty()) return s;
                            }
                        }
                    }
                }
            }
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.isWifiEnabled()) {
                android.net.wifi.WifiInfo info = wm.getConnectionInfo();
                if (info != null) {
                    String s = cleanSsid(info.getSSID());
                    if (!s.isEmpty()) return s;
                }
            }
            if (cachedSsid != null && !cachedSsid.isEmpty()) return cachedSsid;
        } catch (Exception ignored) {}
        return "";
    }

    private static String cleanSsid(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.isEmpty() || "<unknown ssid>".equalsIgnoreCase(s)) return "";
        return s;
    }

    /**
     * Returns true when connected to a normal router Wi-Fi (e.g. JioFiber),
     * and false when connected to a DIRECT-*-EPSON* Wi-Fi Direct network or disconnected.
     * On Android 12-15 when Location is denied/off and SSID is redacted ("<unknown ssid>"),
     * uses NET_CAPABILITY_INTERNET on the Wi-Fi network so Router Wi-Fi isn't mislabeled as Wi-Fi Direct.
     */
    public static boolean isOnRouterWifi(Context ctx) {
        if (!isWifiConnected(ctx)) return false;
        String ssid = getConnectedSsid(ctx);
        if (!ssid.isEmpty()) {
            return !isEpsonDirectSsid(ssid);
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network bound = cm.getBoundNetworkForProcess();
                if (bound != null) {
                    NetworkCapabilities bc = cm.getNetworkCapabilities(bound);
                    if (bc != null && bc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            && !bc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        return false;
                    }
                }
                Network active = cm.getActiveNetwork();
                if (active != null) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        return true;
                    }
                }
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        return true;
                    }
                }
            }
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.isWifiEnabled()) {
                android.net.DhcpInfo dhcp = wm.getDhcpInfo();
                if (dhcp != null && dhcp.gateway != 0) {
                    int g = dhcp.gateway;
                    String gw = (g & 0xFF) + "." + ((g >> 8) & 0xFF) + "."
                            + ((g >> 16) & 0xFF) + "." + ((g >> 24) & 0xFF);
                    if (!"192.168.223.1".equals(gw)) return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    public static boolean isWifiConnected(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && !wm.isWifiEnabled()) return false;
            ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network active = cm.getActiveNetwork();
                if (active != null) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        return true;
                    }
                }
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        return true;
                    }
                }
            }
            // Fallback for Android 12+ where getAllNetworks() can lag or omit non-validated hotspots
            if (wm != null && wm.isWifiEnabled()) {
                android.net.wifi.WifiInfo info = wm.getConnectionInfo();
                if (info != null && (info.getSupplicantState() == android.net.wifi.SupplicantState.COMPLETED
                        || info.getNetworkId() != -1
                        || info.getIpAddress() != 0)) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isWifiEnabled(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            return wm != null && wm.isWifiEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    public static void showWifiDisabledDialog(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        AppDialog.confirmNavy(
                activity,
                null,
                "Wi-Fi is currently disabled. Do you want to enable Wi-Fi?",
                "CANCEL",
                "OK",
                () -> {
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            activity.startActivity(new Intent(Settings.Panel.ACTION_WIFI));
                        } else {
                            activity.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                        }
                    } catch (Exception e) {
                        try {
                            activity.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                        } catch (Exception ignored) {}
                    }
                });
    }

    public static void showConnectToPrinterDialog(Activity activity, PrinterInfo printer, Runnable onCancel) {
        if (!isWifiEnabled(activity)) {
            showWifiDisabledDialog(activity);
            return;
        }
        String ssidText;
        if (printer != null && printer.wifiSsid != null && !printer.wifiSsid.trim().isEmpty()) {
            ssidText = printer.wifiSsid.trim();
        } else if (printer != null && printer.name != null && !printer.name.trim().isEmpty()) {
            ssidText = printer.name.trim();
        } else {
            ssidText = "Your printer's Wi-Fi network";
        }

        String msg = "Select the following network(SSID) from Wi-Fi setting screen and establish a connection. "
                + "Then come back to this application. The process starts automatically.\n\n"
                + "SSID: " + ssidText;

        new AppDialog.Builder(activity)
                .setTitle("Connect to the printer.")
                .setMessage(msg)
                .setNegativeButton("CANCEL", () -> {
                    if (onCancel != null) onCancel.run();
                })
                .setPositiveButton("OPEN WI-FI SETTINGS...", () -> {
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            activity.startActivity(new Intent(Settings.Panel.ACTION_WIFI));
                        } else {
                            activity.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                        }
                    } catch (Exception e) {
                        try {
                            activity.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                        } catch (Exception ignored) {}
                    }
                })
                .setOnCancel(() -> {
                    if (onCancel != null) onCancel.run();
                })
                .show();
    }

    public static void connect(Context ctx, String ssid, String password, Callback cb) {
        Handler main = new Handler(Looper.getMainLooper());
        ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            main.post(() -> cb.onUnavailable("ConnectivityManager unavailable"));
            return;
        }
        if (ssid == null || ssid.trim().isEmpty()) {
            // No separate Wi-Fi SSID configured -> use default network (home Wi-Fi)
            release(ctx);
            main.post(cb::onConnected);
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            main.post(() -> cb.onUnavailable("Auto-connect requires Android 10+. Please switch Wi-Fi manually."));
            return;
        }

        release(ctx);

        WifiNetworkSpecifier.Builder specBuilder = new WifiNetworkSpecifier.Builder()
                .setSsid(ssid.trim());
        if (password != null && !password.trim().isEmpty()) {
            specBuilder.setWpa2Passphrase(password.trim());
        }

        NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specBuilder.build())
                .build();

        final ConnectivityManager.NetworkCallback myCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                synchronized (CB_LOCK) {
                    if (activeCallback != this) return;
                }
                try {
                    cm.bindProcessToNetwork(network);
                } catch (Exception ignored) {}
                main.post(cb::onConnected);
            }

            @Override
            public void onLost(@NonNull Network network) {
                synchronized (CB_LOCK) {
                    if (activeCallback != this) return;
                }
                try {
                    if (network.equals(cm.getBoundNetworkForProcess())) {
                        cm.bindProcessToNetwork(null);
                    }
                } catch (Exception ignored) {}
            }

            @Override
            public void onUnavailable() {
                synchronized (CB_LOCK) {
                    if (activeCallback != this) return;
                    activeCallback = null;
                }
                try {
                    cm.bindProcessToNetwork(null);
                } catch (Exception ignored) {}
                AppLog.log("WIFI", "Direct connect unavailable for " + ssid);
                main.post(() -> cb.onUnavailable("Could not connect to Wi-Fi '" + ssid + "'"));
            }
        };

        synchronized (CB_LOCK) {
            activeCallback = myCallback;
        }
        try {
            AppLog.log("WIFI", "Requesting Wi-Fi Direct bind: " + ssid);
            cm.requestNetwork(request, myCallback);
        } catch (Exception e) {
            synchronized (CB_LOCK) {
                if (activeCallback == myCallback) activeCallback = null;
            }
            AppLog.log("WIFI", "requestNetwork error: " + e.getMessage());
            main.post(() -> cb.onUnavailable(e.getMessage()));
        }
    }

    public static String getNetworkSummary(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            boolean wifiEnabled = isWifiEnabled(ctx);
            boolean wifiOn = isWifiConnected(ctx);
            boolean onRouter = isOnRouterWifi(ctx);
            String ssid = getConnectedSsid(ctx);
            boolean locPerm = hasLocationPermission(ctx);
            boolean locOn = isLocationEnabled(ctx);
            boolean bound = cm != null && cm.getBoundNetworkForProcess() != null;
            java.util.List<String> direct = getVisibleEpsonDirectSsids(ctx, false);
            return "Wi-Fi enabled: " + wifiEnabled + " | Connected: " + wifiOn
                    + " | Mode: " + (onRouter ? "Router" : (wifiOn ? "Wi-Fi Direct" : "Disconnected")) + "\n"
                    + "SSID: " + (ssid.isEmpty() ? "(hidden/none)" : ssid)
                    + " | Bound to printer net: " + bound + "\n"
                    + "Location perm: " + locPerm + " | Device GPS/Location: " + locOn + "\n"
                    + "Visible DIRECT-*-EPSON*: " + (direct.isEmpty() ? "(none)" : direct);
        } catch (Exception e) {
            return "Network summary error: " + e.getMessage();
        }
    }

    public static void release(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        try {
            cm.bindProcessToNetwork(null);
        } catch (Exception ignored) {}
        ConnectivityManager.NetworkCallback toUnreg;
        synchronized (CB_LOCK) {
            toUnreg = activeCallback;
            activeCallback = null;
        }
        if (toUnreg != null) {
            try {
                cm.unregisterNetworkCallback(toUnreg);
            } catch (Exception ignored) {}
        }
    }
}
