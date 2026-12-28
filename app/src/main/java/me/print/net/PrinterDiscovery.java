package me.print.net;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.print.model.PrinterInfo;

/**
 * Discovers Wi-Fi IPP printers (_ipp._tcp.) and eSCL scanners (_uscan._tcp.) via mDNS/NSD.
 */
public class PrinterDiscovery {
    public interface Callback {
        void onUpdate(List<PrinterInfo> printers);
        void onFinished(List<PrinterInfo> printers);
    }

    private final Context context;
    private final NsdManager nsdManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, PrinterInfo> found = new LinkedHashMap<>();
    private final List<NsdManager.DiscoveryListener> listeners = new ArrayList<>();
    private WifiManager.MulticastLock multicastLock;
    private boolean running = false;

    public PrinterDiscovery(Context context) {
        this.context = context.getApplicationContext();
        this.nsdManager = (NsdManager) this.context.getSystemService(Context.NSD_SERVICE);
    }

    public void start(long durationMs, Callback cb) {
        stop();
        found.clear();
        running = true;

        try {
            WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("my-epson-print-mdns");
                multicastLock.setReferenceCounted(true);
                multicastLock.acquire();
            }
        } catch (Exception ignored) {}

        startServiceDiscovery("_ipp._tcp.", false, false, cb);
        startServiceDiscovery("_ipps._tcp.", false, true, cb);
        startServiceDiscovery("_uscan._tcp.", true, false, cb);
        startServiceDiscovery("_uscans._tcp.", true, true, cb);

        mainHandler.postDelayed(() -> {
            List<PrinterInfo> snapshot;
            synchronized (found) {
                snapshot = new ArrayList<>(found.values());
            }
            stop();
            cb.onFinished(snapshot);
        }, durationMs);
    }

    public void stop() {
        running = false;
        mainHandler.removeCallbacksAndMessages(null);
        for (NsdManager.DiscoveryListener l : listeners) {
            try {
                nsdManager.stopServiceDiscovery(l);
            } catch (Exception ignored) {}
        }
        listeners.clear();
        if (multicastLock != null && multicastLock.isHeld()) {
            try { multicastLock.release(); } catch (Exception ignored) {}
        }
    }

    private void startServiceDiscovery(String serviceType, boolean isScan, boolean useTls, Callback cb) {
        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String regType) {}
            @Override public void onServiceFound(NsdServiceInfo service) {
                if (!running) return;
                try {
                    nsdManager.resolveService(service, new NsdManager.ResolveListener() {
                        @Override public void onResolveFailed(NsdServiceInfo info, int errorCode) {}
                        @Override public void onServiceResolved(NsdServiceInfo info) {
                            InetAddress hostAddr = info.getHost();
                            if (hostAddr == null) return;
                            String ip = hostAddr.getHostAddress();
                            if (ip == null || ip.contains(":")) return; // prefer IPv4

                            Map<String, byte[]> attrs = info.getAttributes();
                            String model = getTxt(attrs, "ty");
                            if (model == null || model.isEmpty()) model = info.getServiceName();
                            String rp = getTxt(attrs, "rp");
                            String rs = getTxt(attrs, "rs");

                            List<PrinterInfo> snapshot;
                            synchronized (found) {
                                PrinterInfo p = found.get(ip);
                                if (p == null) {
                                    p = new PrinterInfo(model, ip);
                                    found.put(ip, p);
                                } else if (model != null && model.length() > p.name.length()) {
                                    p.name = model;
                                }
                                if (isScan) {
                                    p.supportsScan = true;
                                    if (useTls || !p.esclUseTls) {
                                        p.esclUseTls = useTls;
                                        p.esclPort = info.getPort() > 0 ? info.getPort() : (useTls ? 443 : 80);
                                    }
                                    if (rs != null && !rs.isEmpty()) {
                                        p.esclPath = rs.startsWith("/") ? rs : "/" + rs;
                                    }
                                } else {
                                    p.supportsPrint = true;
                                    if (useTls || !p.ippUseTls) {
                                        p.ippUseTls = useTls;
                                        p.ippPort = info.getPort() > 0 ? info.getPort() : 631;
                                    }
                                    if (rp != null && !rp.isEmpty()) {
                                        p.ippPath = rp.startsWith("/") ? rp : "/" + rp;
                                    }
                                }
                                snapshot = new ArrayList<>(found.values());
                            }
                            mainHandler.post(() -> cb.onUpdate(snapshot));
                        }
                    });
                } catch (Exception ignored) {}
            }
            @Override public void onServiceLost(NsdServiceInfo service) {}
            @Override public void onDiscoveryStopped(String serviceType) {}
            @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {}
            @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
        };
        listeners.add(listener);
        try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Exception ignored) {}
    }

    private static String getTxt(Map<String, byte[]> attrs, String key) {
        if (attrs == null) return null;
        byte[] b = attrs.get(key);
        return b == null ? null : new String(b, StandardCharsets.UTF_8).trim();
    }
}
