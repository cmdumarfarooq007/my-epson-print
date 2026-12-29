package me.print.net;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private final Deque<PendingResolve> resolveQueue = new ArrayDeque<>();
    private final Set<String> queuedKeys = new HashSet<>();
    private boolean isResolving = false;
    private Runnable resolveTimeoutRunnable = null;
    private WifiManager.MulticastLock multicastLock;
    private boolean running = false;

    private static final class PendingResolve {
        final NsdServiceInfo service;
        final boolean isScan;
        final boolean useTls;
        final Callback cb;

        PendingResolve(NsdServiceInfo service, boolean isScan, boolean useTls, Callback cb) {
            this.service = service;
            this.isScan = isScan;
            this.useTls = useTls;
            this.cb = cb;
        }
    }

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
        synchronized (resolveQueue) {
            resolveQueue.clear();
            queuedKeys.clear();
            isResolving = false;
            resolveTimeoutRunnable = null;
        }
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
                if (!running || service == null) return;
                String dedupKey = (service.getServiceType() == null ? "" : service.getServiceType())
                        + "|" + (service.getServiceName() == null ? "" : service.getServiceName());
                synchronized (resolveQueue) {
                    if (!queuedKeys.add(dedupKey)) return;
                    resolveQueue.addLast(new PendingResolve(service, isScan, useTls, cb));
                }
                drainNextResolve();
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

    private void drainNextResolve() {
        final PendingResolve next;
        synchronized (resolveQueue) {
            if (!running || isResolving) return;
            next = resolveQueue.pollFirst();
            if (next == null) return;
            isResolving = true;
        }
        final boolean[] finished = new boolean[]{false};
        final Runnable finishAndNext = () -> {
            synchronized (resolveQueue) {
                if (finished[0]) return;
                finished[0] = true;
                if (resolveTimeoutRunnable != null) {
                    mainHandler.removeCallbacks(resolveTimeoutRunnable);
                    resolveTimeoutRunnable = null;
                }
                isResolving = false;
            }
            drainNextResolve();
        };
        resolveTimeoutRunnable = finishAndNext;
        mainHandler.postDelayed(finishAndNext, 2500);

        try {
            nsdManager.resolveService(next.service, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo info, int errorCode) {
                    finishAndNext.run();
                }

                @Override public void onServiceResolved(NsdServiceInfo info) {
                    try {
                        InetAddress hostAddr = info.getHost();
                        if (hostAddr != null) {
                            String ip = hostAddr.getHostAddress();
                            if (ip != null && !ip.contains(":")) {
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
                                    if (next.isScan) {
                                        p.supportsScan = true;
                                        if (next.useTls || !p.esclUseTls) {
                                            p.esclUseTls = next.useTls;
                                            p.esclPort = info.getPort() > 0 ? info.getPort() : (next.useTls ? 443 : 80);
                                        }
                                        if (rs != null && !rs.isEmpty()) {
                                            p.esclPath = rs.startsWith("/") ? rs : "/" + rs;
                                        }
                                    } else {
                                        p.supportsPrint = true;
                                        if (next.useTls || !p.ippUseTls) {
                                            p.ippUseTls = next.useTls;
                                            p.ippPort = info.getPort() > 0 ? info.getPort() : 631;
                                        }
                                        if (rp != null && !rp.isEmpty()) {
                                            p.ippPath = rp.startsWith("/") ? rp : "/" + rp;
                                        }
                                    }
                                    snapshot = new ArrayList<>(found.values());
                                }
                                mainHandler.post(() -> next.cb.onUpdate(snapshot));
                            }
                        }
                    } finally {
                        finishAndNext.run();
                    }
                }
            });
        } catch (Exception e) {
            finishAndNext.run();
        }
    }

    private static String getTxt(Map<String, byte[]> attrs, String key) {
        if (attrs == null) return null;
        byte[] b = attrs.get(key);
        return b == null ? null : new String(b, StandardCharsets.UTF_8).trim();
    }
}
