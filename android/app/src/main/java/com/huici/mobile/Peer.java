package com.huici.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class Peer {
    private final String address;
    private final int port;
    private final String pin;
    private final String token;
    private final SSLSocketFactory sockets;

    record State(String round, String title, String thought, long version, long validForMs, long startedAgoMs) {}

    static final class Revoked extends IOException {}

    static final class PairingFailure extends IOException {
        final String nextStep;

        PairingFailure(String title, String nextStep) {
            super(title);
            this.nextStep = nextStep;
        }
    }

    private static final class HttpFailure extends IOException {
        final int status;

        HttpFailure(int status) { this.status = status; }
    }

    private Peer(String address, int port, String pin, String token) throws GeneralSecurityException {
        this.address = address;
        this.port = port;
        this.pin = pin;
        this.token = token;
        this.sockets = createPinnedSocketFactory(pin);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("connection", Context.MODE_PRIVATE);
    }

    static Peer restore(Context context) throws GeneralSecurityException {
        var prefs = preferences(context);
        if (!prefs.contains("token")) return null;
        return new Peer(prefs.getString("address", ""), prefs.getInt("port", 47831),
            prefs.getString("pin", ""), prefs.getString("token", ""));
    }

    static Peer pair(String input) throws PairingFailure {
        String value = input.replaceAll("[\\s\\p{Z}\\u200b\\ufeff]+", "");
        String address;
        int port;
        String pin;
        String secret;
        try {
            if (!value.matches("huici1\\.[A-Za-z0-9_-]{1,593}")) throw new IllegalArgumentException();
            byte[] decoded = Base64.decode(value.substring(7), Base64.URL_SAFE | Base64.NO_WRAP);
            JSONObject code = new JSONObject(new String(decoded, StandardCharsets.UTF_8));
            address = code.getString("address");
            port = code.getInt("port");
            pin = code.getString("pin");
            secret = code.getString("code");
            if (!isPrivateAddress(address) || port < 1 || port > 65535 ||
                !pin.matches("[0-9a-f]{64}") || !secret.matches("[A-Za-z0-9_-]{32}")) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException | JSONException invalid) {
            throw new PairingFailure("配对码格式不完整", "从电脑重新复制完整配对码，回到这里点「粘贴」。");
        }
        String endpoint = address + ":" + port;
        try {
            Peer candidate = new Peer(address, port, pin, "");
            JSONObject request = new JSONObject().put("code", secret);
            JSONObject reply = candidate.exchange("POST", "/pair", request, 4000);
            if (reply == null) throw new JSONException("Missing pairing response");
            String token = reply.getString("token");
            if (!token.matches("[A-Za-z0-9_-]{43}")) throw new JSONException("Invalid pairing token");
            return new Peer(address, port, pin, token);
        } catch (HttpFailure error) {
            if (error.status == 403) {
                throw new PairingFailure("配对码已失效", "在电脑重新复制配对码，回到这里点「粘贴」。");
            }
            throw new PairingFailure("电脑未完成配对（" + error.status + "）", "重开 Windows 小窗，再复制新的配对码。");
        } catch (ConnectException refused) {
            throw new PairingFailure("电脑没有接受连接", "在 Windows 小窗确认「联动已启动」和地址 " + endpoint + "，然后重试。");
        } catch (SocketTimeoutException timeout) {
            throw new PairingFailure("连接电脑超时", "检查两台设备是否在同一局域网，再连接 " + endpoint + "。访客 Wi‑Fi 可能隔离设备。");
        } catch (SSLException | GeneralSecurityException untrusted) {
            throw new PairingFailure("无法验证电脑身份", "在要连接的 Windows 小窗重新复制配对码，回到这里点「粘贴」。");
        } catch (JSONException invalid) {
            throw new PairingFailure("无法读取电脑的配对信息", "重开 Windows 小窗，再复制新的配对码。");
        } catch (IOException unavailable) {
            throw new PairingFailure("无法访问电脑", "确认 Windows 联动已启动，且两台设备可在局域网互访。电脑地址为 " + endpoint + "。");
        }
    }

    private static boolean isPrivateAddress(String address) {
        if (!address.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) return false;
        String[] parts = address.split("\\.");
        int first = Integer.parseInt(parts[0]);
        int second = Integer.parseInt(parts[1]);
        for (String part : parts) {
            int value = Integer.parseInt(part);
            if (value > 255 || !Integer.toString(value).equals(part)) return false;
        }
        return first == 10 || first == 127 || first == 172 && second >= 16 && second <= 31 ||
            first == 192 && second == 168;
    }

    void save(Context context) {
        preferences(context).edit().putString("address", address).putInt("port", port)
            .putString("pin", pin).putString("token", token).apply();
    }

    static void forget(Context context) {
        preferences(context).edit().clear().apply();
    }

    void forgetIfCurrent(Context context) {
        var prefs = preferences(context);
        if (token.equals(prefs.getString("token", ""))) prefs.edit().clear().apply();
    }

    String address() {
        return address;
    }

    State current() throws IOException, JSONException {
        JSONObject reply = exchange("GET", "/state", null, 450);
        if (reply == null) return null;
        String round = reply.getString("round");
        String title = reply.getString("title");
        String thought = reply.getString("thought");
        long version = reply.getLong("version");
        long freshness = reply.getLong("validForMs");
        long age = reply.getLong("startedAgoMs");
        if (!round.matches("[0-9a-f]{64}") || title.trim().isEmpty() || title.length() > 96 ||
            thought.length() > 240 || version < 1 || freshness < 1 || freshness > 25_000 || age < 0) {
            throw new IOException("Invalid task state");
        }
        return new State(round, title, thought, version, freshness, age);
    }

    void unpair() throws IOException, JSONException {
        try {
            exchange("POST", "/unpair", null, 1500);
        } catch (Revoked alreadyUnpaired) {
            // Windows already dropped this credential.
        }
    }

    private JSONObject exchange(String method, String path, JSONObject data, int timeout)
        throws IOException, JSONException {
        URL url = new URL("https", address, port, path);
        var connection = (HttpsURLConnection) url.openConnection(Proxy.NO_PROXY);
        connection.setSSLSocketFactory(sockets);
        // The certificate is checked against the one-time pairing pin, independently of the LAN IP.
        connection.setHostnameVerifier((host, session) -> address.equals(host));
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(timeout);
        connection.setReadTimeout(timeout);
        connection.setRequestMethod(method);
        if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (data != null) {
                byte[] body = data.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body);
                }
            }
            int status = connection.getResponseCode();
            if (status == 204) return null;
            if (status == 401) throw new Revoked();
            if (status != 200) throw new HttpFailure(status);
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[512];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (output.size() + read > 4096) throw new IOException("Task response too large");
                    output.write(buffer, 0, read);
                }
                return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static SSLSocketFactory createPinnedSocketFactory(String fingerprint) throws GeneralSecurityException {
        byte[] pin = new byte[32];
        for (int index = 0; index < pin.length; index++) {
            pin[index] = (byte) Integer.parseInt(fingerprint.substring(index * 2, index * 2 + 2), 16);
        }
        var context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                throw new CertificateException("No client certificate expected");
            }

            @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("No peer certificate");
                chain[0].checkValidity();
                try {
                    byte[] actual = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if (!MessageDigest.isEqual(pin, actual)) throw new CertificateException("Different Windows certificate");
                } catch (GeneralSecurityException error) {
                    throw new CertificateException(error);
                }
            }

            @Override public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }}, null);
        return context.getSocketFactory();
    }
}
