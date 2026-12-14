package dev.maccon.remote;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** SRP-6a key exchange for the one-time code. Keep its wire format in sync with pairing.py. */
final class PairingClient {
    private static final byte[] CONTEXT = ascii("maccon-pair-v1");
    private static final int WIDTH = 256;
    private static final SecureRandom RANDOM = new SecureRandom();
    // RFC 5054 Appendix A, 2048-bit group.
    private static final BigInteger N = new BigInteger(
            "ac6bdb41324a9a9bf166de5e1389582faf72b6651987ee07fc3192943db56050"
            + "a37329cbb4a099ed8193e0757767a13dd52312ab4b03310dcd7f48a9da04fd50"
            + "e8083969edb767b0cf6095179a163ab3661a05fbd5faaae82918a9962f0b93b8"
            + "55f97993ec975eeaa80d740adbf4ff747359d041d5c33ea71d281e446b14773b"
            + "ca97b43a23fb801676bd207a436c6481f1d2b9078717461a5b9d32e688f87748"
            + "544523b524b0d57d5ea77a2775d2ecfa032cfbdbf52fb3786160279004e57ae6"
            + "af874e7303ce53299ccc041c7bc308d82a5698f3a8d0c38271ae35f8e9dbfbb6"
            + "94b5c803d89f7ae435de236d525f54759b65e372fcd68ef20fa7111f9e4aff73", 16);
    private static final BigInteger G = BigInteger.valueOf(2);

    static final class Credential {
        final String client;
        final String key;

        Credential(String client, String key) {
            this.client = client;
            this.key = key;
        }
    }

    static Credential pair(RemoteApi.Endpoint endpoint, String code) throws Exception {
        BigInteger secret = new BigInteger(256, RANDOM).add(BigInteger.ONE);
        byte[] a = padded(G.modPow(secret, N));
        JSONObject start = post(endpoint, "start", new JSONObject().put("a", RemoteApi.hex(a)));
        String client = start.getString("client");
        byte[] clientBytes = decode(client, 32);
        byte[] salt = decode(start.getString("salt"), 32);
        byte[] b = decode(start.getString("b"), 512);
        BigInteger bPublic = number(b);
        if (bPublic.signum() <= 0 || bPublic.compareTo(N) >= 0) throw new IOException("Mac의 연결 응답이 올바르지 않습니다.");
        BigInteger scrambling = number(hash(a, b));
        if (scrambling.signum() == 0) throw new IOException("Mac의 연결 응답이 올바르지 않습니다.");
        BigInteger x = number(hash(salt, hash(CONTEXT, ascii(":"), ascii(code))));
        BigInteger multiplier = number(hash(padded(N), padded(G)));
        BigInteger base = bPublic.subtract(multiplier.multiply(G.modPow(x, N))).mod(N);
        if (base.signum() == 0) throw new IOException("Mac의 연결 응답이 올바르지 않습니다.");
        byte[] sessionKey = hash(padded(base.modPow(secret.add(scrambling.multiply(x)), N)));
        byte[] transcript = hash(CONTEXT, clientBytes, salt, a, b);

        JSONObject result = post(endpoint, "finish", new JSONObject().put("client", client)
                .put("proof", RemoteApi.hex(mac(sessionKey, "client proof:", transcript))));
        byte[] expected = mac(sessionKey, "server proof:", transcript);
        if (!MessageDigest.isEqual(expected, decode(result.getString("proof"), 64))) {
            throw new IOException("Mac의 연결 응답을 인증할 수 없습니다.");
        }
        return new Credential(client, RemoteApi.hex(mac(sessionKey, "device key:", transcript)));
    }

    private static JSONObject post(RemoteApi.Endpoint endpoint, String step, JSONObject request)
            throws Exception {
        URL url = endpoint.url("/v1/pair/" + step);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        try {
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(7500);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            byte[] payload = request.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream output = connection.getOutputStream()) { output.write(payload); }
            int status = connection.getResponseCode();
            if (status == 404) throw new IOException("Mac의 맥컨 프로그램을 최신 버전으로 다시 실행해 주세요.");
            if (status == 401) throw new IOException("연결 코드가 일치하지 않습니다.");
            if (status == 410 || status == 429) throw new IOException("Mac에서 새 연결 코드를 발급해 주세요.");
            if (status != 200) throw new IOException("Mac과 연결하지 못했습니다.");
            return new JSONObject(RemoteApi.read(connection.getInputStream(), 4096));
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] decode(String value, int length) throws IOException {
        if (value.length() != length || !value.matches("[0-9a-f]+")) {
            throw new IOException("Mac의 연결 응답이 올바르지 않습니다.");
        }
        return RemoteApi.unhex(value);
    }

    private static byte[] hash(byte[]... parts) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        for (byte[] part : parts) hash.update(part);
        return hash.digest();
    }

    private static byte[] mac(byte[] key, String label, byte[] message) throws Exception {
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(key, "HmacSHA256"));
        hmac.update(ascii(label));
        return hmac.doFinal(message);
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static BigInteger number(byte[] bytes) {
        return new BigInteger(1, bytes);
    }

    private static byte[] padded(BigInteger value) {
        byte[] encoded = value.toByteArray();
        byte[] result = new byte[WIDTH];
        int length = Math.min(WIDTH, encoded.length);
        System.arraycopy(encoded, encoded.length - length, result, WIDTH - length, length);
        return result;
    }
}
