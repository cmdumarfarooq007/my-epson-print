package me.print.net;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HTTP/HTTPS helper for local LAN printers with Trust-On-First-Use (TOFU)
 * SHA-256 certificate pinning per printer host.
 *
 * - First TLS connection to a private/link-local LAN host pins its leaf cert SHA-256.
 * - Subsequent connections MUST match the pinned fingerprint or fail closed.
 * - Non-LAN hosts always use Android's default system trust verification.
 */
public class LanHttp {
    private static final String PIN_PREFS = "lan_cert_pins";
    private static volatile Context appContext;
    private static final Object PIN_LOCK = new Object();

    public static void init(Context ctx) {
        if (ctx != null) {
            appContext = ctx.getApplicationContext();
        }
    }

    public static HttpURLConnection openConnection(String urlStr) throws IOException {
        URL url = new URL(urlStr);
        String host = url.getHost();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        if (conn instanceof HttpsURLConnection && isPrivateLanHost(host)) {
            HttpsURLConnection https = (HttpsURLConnection) conn;
            https.setSSLSocketFactory(createPinningSocketFactory(host));
            https.setHostnameVerifier((hostname, session) ->
                    isPrivateLanHost(hostname) && hostname.equalsIgnoreCase(host));
        }
        return conn;
    }

    /**
     * Checks that a redirect Location URL stays on the exact same host (blocks cross-host redirects).
     */
    public static boolean isSameHostRedirect(String originalUrl, String redirectUrl) {
        try {
            URL orig = new URL(originalUrl);
            URL redir = new URL(orig, redirectUrl);
            return orig.getHost().equalsIgnoreCase(redir.getHost());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isPrivateLanHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String lower = host.toLowerCase();
        if (lower.endsWith(".local")) return true;
        try {
            InetAddress addr = InetAddress.getByName(host);
            return addr.isSiteLocalAddress()
                    || addr.isLinkLocalAddress()
                    || addr.isLoopbackAddress();
        } catch (Exception e) {
            return lower.startsWith("192.168.")
                    || lower.startsWith("10.")
                    || lower.startsWith("169.254.");
        }
    }

    public static void clearPinForHost(Context ctx, String host) {
        if (ctx == null || host == null) return;
        synchronized (PIN_LOCK) {
            ctx.getApplicationContext().getSharedPreferences(PIN_PREFS, Context.MODE_PRIVATE)
                    .edit().remove(host.toLowerCase()).apply();
        }
    }

    private static SSLSocketFactory createPinningSocketFactory(String targetHost) throws IOException {
        final String hostKey = targetHost.toLowerCase();
        try {
            TrustManager[] tofuManager = new TrustManager[]{
                    new X509TrustManager() {
                        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                            throw new CertificateException("Client certs not supported");
                        }

                        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                            if (chain == null || chain.length == 0) {
                                throw new CertificateException("Empty server certificate chain");
                            }
                            if (!isPrivateLanHost(hostKey)) {
                                throw new CertificateException("Refusing unverified cert for non-LAN host: " + hostKey);
                            }
                            String fingerprint = sha256Hex(chain[0].getEncoded());
                            Context ctx = appContext;
                            if (ctx == null) {
                                throw new CertificateException("LanHttp not initialized for cert pinning");
                            }
                            synchronized (PIN_LOCK) {
                                SharedPreferences sp = ctx.getSharedPreferences(PIN_PREFS, Context.MODE_PRIVATE);
                                String pinned = sp.getString(hostKey, null);
                                if (pinned == null || pinned.isEmpty()) {
                                    // First connection: pin leaf certificate fingerprint
                                    sp.edit().putString(hostKey, fingerprint).apply();
                                } else if (!pinned.equalsIgnoreCase(fingerprint)) {
                                    throw new CertificateException(
                                            "Certificate mismatch for printer " + targetHost
                                                    + ". Pinned cert changed — remove and re-add printer if firmware was updated.");
                                }
                            }
                        }

                        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                    }
            };
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tofuManager, new SecureRandom());
            return ctx.getSocketFactory();
        } catch (Exception e) {
            throw new IOException("TLS pinning init failed: " + e.getMessage(), e);
        }
    }

    private static String sha256Hex(byte[] data) throws CertificateException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new CertificateException("SHA-256 failed", e);
        }
    }
}
