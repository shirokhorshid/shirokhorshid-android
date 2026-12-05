package com.psiphon3.psiphonlibrary;

import android.text.TextUtils;
import android.util.Base64;

import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Finds the public IP the tunnel exits from, by asking a "what's my IP" service through the
 * tunnel's local HTTP proxy. Going through the proxy (not a plain request) matters: the app's
 * own traffic may bypass the VPN, and a direct request would reveal the user's real IP.
 * Nothing is stored.
 */
public final class ExitIpLookup {
    private static final String HOST = "api.ipify.org";
    private static final int TIMEOUT_MS = 15000;
    private static final int MAX_RESPONSE_BYTES = 8192;
    private static final Pattern IP_PATTERN = Pattern.compile(
            "^(\\d{1,3}(\\.\\d{1,3}){3}|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*)$");

    private ExitIpLookup() {
    }

    /**
     * Blocking; call off the main thread. {@code proxyUser}/{@code proxyPassword} are the LAN
     * sharing credentials, sent only when both are set (the local proxy then requires them).
     */
    public static String lookup(int httpProxyPort, @Nullable String proxyUser,
                                @Nullable String proxyPassword) throws IOException {
        if (httpProxyPort <= 0) {
            throw new IOException("tunnel proxy not available");
        }
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress("127.0.0.1", httpProxyPort), TIMEOUT_MS);
            raw.setSoTimeout(TIMEOUT_MS);

            StringBuilder connect = new StringBuilder()
                    .append("CONNECT ").append(HOST).append(":443 HTTP/1.1\r\n")
                    .append("Host: ").append(HOST).append(":443\r\n");
            if (!TextUtils.isEmpty(proxyUser) && !TextUtils.isEmpty(proxyPassword)) {
                String token = Base64.encodeToString(
                        (proxyUser + ":" + proxyPassword).getBytes(StandardCharsets.UTF_8),
                        Base64.NO_WRAP);
                connect.append("Proxy-Authorization: Basic ").append(token).append("\r\n");
            }
            connect.append("\r\n");
            OutputStream rawOut = raw.getOutputStream();
            rawOut.write(connect.toString().getBytes(StandardCharsets.US_ASCII));
            rawOut.flush();

            String status = readHeaders(raw.getInputStream());
            // Only the status line matters, e.g. "HTTP/1.1 200 OK".
            String statusLine = status.substring(0, status.indexOf("\r\n"));
            if (!statusLine.matches("HTTP/1\\.[01] 200( .*)?")) {
                throw new IOException("proxy refused CONNECT");
            }

            SSLSocket tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(raw, HOST, 443, true);
            try {
                tls.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(HOST, tls.getSession())) {
                    throw new IOException("certificate does not match " + HOST);
                }
                OutputStream out = tls.getOutputStream();
                out.write(("GET / HTTP/1.1\r\nHost: " + HOST + "\r\n"
                        + "Accept: text/plain\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return parseIp(readAll(tls.getInputStream()));
            } finally {
                tls.close();
            }
        } finally {
            raw.close();
        }
    }

    /** Reads the CONNECT response headers byte by byte, so no TLS bytes are consumed. */
    private static String readHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int b = in.read();
            if (b < 0 || buf.size() > MAX_RESPONSE_BYTES) {
                throw new IOException("bad proxy response");
            }
            buf.write(b);
            matched = (b == '\r' && (matched == 0 || matched == 2))
                    || (b == '\n' && (matched == 1 || matched == 3)) ? matched + 1 : 0;
        }
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] chunk = new byte[1024];
        int n;
        while ((n = in.read(chunk)) > 0) {
            buf.write(chunk, 0, n);
            if (buf.size() > MAX_RESPONSE_BYTES) {
                throw new IOException("response too large");
            }
        }
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static String parseIp(String response) throws IOException {
        int bodyStart = response.indexOf("\r\n\r\n");
        if (!response.startsWith("HTTP/1.1 200") || bodyStart < 0) {
            throw new IOException("bad response");
        }
        // Plain text body, possibly chunked: take the first line that is an IP address.
        for (String line : response.substring(bodyStart + 4).split("\r\n")) {
            String s = line.trim();
            if (s.length() <= 45 && IP_PATTERN.matcher(s).matches()) {
                return s;
            }
        }
        throw new IOException("no IP in response");
    }
}
