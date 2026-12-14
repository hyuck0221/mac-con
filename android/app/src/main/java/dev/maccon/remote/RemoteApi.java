package dev.maccon.remote;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class RemoteApi {
    static final int PORT = 47283;
    static final String LAN = "lan";
    static final String MANUAL = "manual";
    private static final SecureRandom RANDOM = new SecureRandom();

    static final class Endpoint {
        final String host;
        final int port;
        final String route;

        Endpoint(String host, int port, String route) {
            String value = host.trim();
            if (value.startsWith("[") && value.endsWith("]")) value = value.substring(1, value.length() - 1);
            if (!value.matches("[A-Za-z0-9_.:%-]{1,253}") || port < 1 || port > 65535
                    || (value.contains(":") && !value.matches("[A-Fa-f0-9:.]+(%[A-Za-z0-9_.-]+)?"))) {
                throw new IllegalArgumentException("올바른 호스트 주소와 포트를 입력해 주세요.");
            }
            this.host = value;
            this.port = port;
            this.route = route;
        }

        URL url(String path) throws IOException {
            return new URL("http", host.contains(":") ? "[" + host + "]" : host, port, path);
        }

        String label() {
            return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("host", host).put("port", port).put("route", route);
        }

        static Endpoint from(JSONObject json) throws JSONException {
            return new Endpoint(json.getString("host"), json.getInt("port"), LAN.equals(json.optString("route")) ? LAN : MANUAL);
        }
    }

    static JSONObject call(Endpoint endpoint, String key, String client, String action, String instance)
            throws Exception {
        String method = action.equals("status") ? "GET" : "POST";
        boolean pointer = action.startsWith("pointer/");
        String path = pointer ? "/v1/" + action : action.equals("status") ? "/v1/status" :
                (action.equals("sleep") || action.equals("wake") ? "/v1/display/" : "/v1/control/") + action;
        byte[] nonceBytes = new byte[16];
        RANDOM.nextBytes(nonceBytes);
        String nonce = hex(nonceBytes);
        String when = Long.toString(System.currentTimeMillis() / 1000);
        byte[] signingKey = unhex(key);
        URL url = endpoint.url(path);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        try {
            connection.setRequestMethod(method);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(pointer && !action.startsWith("pointer/ready/") ? 2000 :
                    action.equals("status") ? 4000 : 55000);
            connection.setRequestProperty("X-MacCon-Time", when);
            connection.setRequestProperty("X-MacCon-Nonce", nonce);
            if (!instance.isEmpty()) connection.setRequestProperty("X-MacCon-Instance", instance);
            if (!client.isEmpty()) connection.setRequestProperty("X-MacCon-Client", client);
            connection.setRequestProperty("X-MacCon-Proof",
                    sign(signingKey, "maccon-v1-request\n" + method + "\n" + path + "\n" + when + "\n" + nonce + "\n" + instance));
            int status = connection.getResponseCode();
            if (status == 404) throw new IOException("Mac의 맥컨 제어 프로그램을 최신 버전으로 다시 실행해 주세요.");
            if (status == 401) throw new IOException("연결 코드 또는 두 기기의 날짜·시간을 확인해 주세요.");
            String body = read(status >= 400 ? connection.getErrorStream() : connection.getInputStream(), 16_384);
            String returned = connection.getHeaderField("X-MacCon-Proof");
            String expected = sign(signingKey, "maccon-v1-response\n" + nonce + "\n" + status + "\n" + body);
            if (returned == null || !MessageDigest.isEqual(
                    returned.getBytes(StandardCharsets.US_ASCII), expected.getBytes(StandardCharsets.US_ASCII))) {
                throw new IOException("Mac의 응답을 인증할 수 없습니다.");
            }
            JSONObject response = new JSONObject(body);
            if (status != 200) throw new IOException(response.optString("error", "Mac에서 명령을 처리하지 못했습니다."));
            return response;
        } finally {
            connection.disconnect();
        }
    }

    static String read(InputStream stream, int limit) throws IOException {
        if (stream == null) return "";
        try (InputStream input = stream; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > limit) throw new IOException("응답이 너무 큽니다.");
                bytes.write(buffer, 0, count);
            }
            return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String sign(byte[] key, String value) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return hex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    }

    static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            result[i * 2] = digits[(bytes[i] & 0xff) >>> 4];
            result[i * 2 + 1] = digits[bytes[i] & 0xf];
        }
        return new String(result);
    }

    static byte[] unhex(String source) {
        byte[] result = new byte[source.length() / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) Integer.parseInt(source.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }
}
