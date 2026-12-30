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
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HTTP/HTTPS helper for local LAN printers with Trust-On-First-Use (TOFU)
 * SHA-256 certificate pinning keyed by printer unique key (host|wifiSsid),
 * so dual Wi-Fi Direct printers sharing 192.168.223.1 never clash!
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
        return openConnection(urlStr, null);
    }

    public static HttpURLConnection openConnection(String urlStr, String pinKey) throws IOException {
        URL url = new URL(urlStr);
        String host = url.getHost();
        if (host == null || host.isEmpty()) {
            throw new IOException("Invalid URL host: " + urlStr);
        }
        String resolvedKey = (pinKey != null && !pinKey.trim().isEmpty())
                ? pinKey.trim().toLowerCase()
                : host.toLowerCase();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        if (conn instanceof HttpsURLConnection && isPrivateLanHost(host)) {
            HttpsURLConnection https = (HttpsURLConnection) conn;
            https.setSSLSocketFactory(createPinningSocketFactory(host, resolvedKey));
            https.setHostnameVerifier((hostname, session) ->
                    isPrivateLanHost(hostname) && hostname.equalsIgnoreCase(host));
        }
        return conn;
    }

    public static boolean isSameHostRedirect(String originalUrl, String redirectUrl) {
        try {
            URL orig = new URL(originalUrl);
            URL redir = new URL(orig, redirectUrl);
            String origProto = orig.getProtocol().toLowerCase();
            String redirProto = redir.getProtocol().toLowerCase();
            if (!"http".equals(redirProto) && !"https".equals(redirProto)) return false;
            // Disallow silent HTTPS -> HTTP downgrade on redirects
            if ("https".equals(origProto) && !"https".equals(redirProto)) return false;
            String origHost = orig.getHost();
            String redirHost = redir.getHost();
            return origHost != null && redirHost != null && origHost.equalsIgnoreCase(redirHost);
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
            byte[] b = addr.getAddress();
            boolean isIpv6Ula = b != null && b.length == 16 && (b[0] & 0xFE) == 0xFC;
            return addr.isSiteLocalAddress()
                    || addr.isLinkLocalAddress()
                    || addr.isLoopbackAddress()
                    || isIpv6Ula;
        } catch (Exception e) {
            return lower.startsWith("192.168.")
                    || lower.startsWith("10.")
                    || lower.startsWith("127.")
                    || lower.startsWith("169.254.")
                    || lower.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*");
        }
    }

    public static void clearPinForHost(Context ctx, String pinKeyOrHost) {
        clearPin(ctx, pinKeyOrHost);
    }

    public static void clearPin(Context ctx, String pinKeyOrHost) {
        if (ctx == null || pinKeyOrHost == null) return;
        synchronized (PIN_LOCK) {
            ctx.getApplicationContext().getSharedPreferences(PIN_PREFS, Context.MODE_PRIVATE)
                    .edit().remove(pinKeyOrHost.trim().toLowerCase()).apply();
        }
    }

    public static String getPinnedFingerprint(Context ctx, String pinKey) {
        if (ctx == null || pinKey == null) return null;
        synchronized (PIN_LOCK) {
            return ctx.getApplicationContext().getSharedPreferences(PIN_PREFS, Context.MODE_PRIVATE)
                    .getString(pinKey.trim().toLowerCase(), null);
        }
    }

    private static SSLSocketFactory createPinningSocketFactory(String targetHost, String pinKey) throws IOException {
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
                            if (!isPrivateLanHost(targetHost)) {
                                throw new CertificateException("Refusing unverified cert for non-LAN host: " + targetHost);
                            }
                            String fingerprint = sha256Hex(chain[0].getEncoded());
                            Context ctx = appContext;
                            if (ctx == null) {
                                throw new CertificateException("LanHttp not initialized for cert pinning");
                            }
                            synchronized (PIN_LOCK) {
                                SharedPreferences sp = ctx.getSharedPreferences(PIN_PREFS, Context.MODE_PRIVATE);
                                String pinned = sp.getString(pinKey, null);
                                if (pinned == null || pinned.isEmpty()) {
                                    sp.edit().putString(pinKey, fingerprint).apply();
                                } else if (!pinned.equalsIgnoreCase(fingerprint)) {
                                    throw new CertificateException(
                                            "Certificate mismatch for " + pinKey
                                                    + ". Reset TLS Certificate Pin in Manage Saved Printers if firmware was updated.");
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
