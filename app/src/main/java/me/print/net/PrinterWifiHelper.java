package me.print.net;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;

/**
 * Connects and binds app traffic to a printer's Wi-Fi Direct hotspot on Android 10+.
 * Uses the official WifiNetworkSpecifier API (Android shows a 1-tap system confirmation).
 */
public class PrinterWifiHelper {
    public interface Callback {
        void onConnected();
        void onUnavailable(String reason);
    }

    private static ConnectivityManager.NetworkCallback activeCallback;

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

        activeCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                try {
                    cm.bindProcessToNetwork(network);
                } catch (Exception ignored) {}
                main.post(cb::onConnected);
            }

            @Override
            public void onUnavailable() {
                main.post(() -> cb.onUnavailable("Could not connect to Wi-Fi '" + ssid + "'"));
            }
        };

        try {
            cm.requestNetwork(request, activeCallback);
        } catch (Exception e) {
            main.post(() -> cb.onUnavailable(e.getMessage()));
        }
    }

    public static void release(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        try {
            cm.bindProcessToNetwork(null);
        } catch (Exception ignored) {}
        if (activeCallback != null) {
            try {
                cm.unregisterNetworkCallback(activeCallback);
            } catch (Exception ignored) {}
            activeCallback = null;
        }
    }
}
