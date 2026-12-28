package me.print.net;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HTTP/HTTPS helper for local LAN printers (Epson L6390 / L6460 often return
 * HTTP 426 Upgrade Required and use self-signed TLS certificates on port 631/443).
 *
 * Self-signed cert acceptance is strictly restricted to private/link-local LAN hosts.
 */
public class LanHttp {
    private static volatile SSLSocketFactory lanSslSocketFactory;
    private static final HostnameVerifier LAN_HOSTNAME_VERIFIER = (hostname, session) ->
            isPrivateLanHost(hostname);

    public static HttpURLConnection openConnection(String urlStr) throws IOException {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        if (conn instanceof HttpsURLConnection && isPrivateLanHost(url.getHost())) {
            HttpsURLConnection https = (HttpsURLConnection) conn;
            https.setSSLSocketFactory(getLanSslSocketFactory());
            https.setHostnameVerifier(LAN_HOSTNAME_VERIFIER);
        }
        return conn;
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

    private static SSLSocketFactory getLanSslSocketFactory() throws IOException {
        if (lanSslSocketFactory != null) return lanSslSocketFactory;
        synchronized (LanHttp.class) {
            if (lanSslSocketFactory != null) return lanSslSocketFactory;
            try {
                TrustManager[] trustLan = new TrustManager[]{
                        new X509TrustManager() {
                            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                        }
                };
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, trustLan, new SecureRandom());
                lanSslSocketFactory = ctx.getSocketFactory();
                return lanSslSocketFactory;
            } catch (Exception e) {
                throw new IOException("TLS init failed: " + e.getMessage(), e);
            }
        }
    }
}
