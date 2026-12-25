package dev.maccon.remote;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

final class AppUpdate {
    static final String INSTALL_RESULT = "dev.maccon.remote.UPDATE_RESULT";
    private static final String REPOSITORY = "hyuck0221/mac-con";
    private static final String LATEST = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";
    private static final String APK = "maccon.apk";
    private static final long MAX_APK_BYTES = 128L * 1024 * 1024;
    private static final int RELEASE_VERSION_OFFSET = 5; // Matches app/build.gradle.
    private static final Pattern TAG = Pattern.compile("v(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})");
    private static final List<String> DOWNLOAD_HOSTS = List.of("github.com",
            "release-assets.githubusercontent.com", "objects.githubusercontent.com");

    record Release(String tag, int versionCode, URI url, long size, String digest) {
        String versionName() {
            return tag.substring(1);
        }
    }

    private final Context context;
    private final PackageInfo installed;

    AppUpdate(Context context) {
        this.context = context.getApplicationContext();
        try {
            installed = this.context.getPackageManager().getPackageInfo(context.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException error) {
            throw new IllegalStateException(error);
        }
    }

    String versionName() {
        return installed.versionName;
    }

    Release check() throws Exception {
        HttpsURLConnection connection = open(URI.create(LATEST), "application/vnd.github+json");
        try {
            int status = connection.getResponseCode();
            if (status == 404) throw new IOException("GitHub에 게시된 Android 릴리스가 없습니다.");
            if (status != 200) throw new IOException("GitHub에서 릴리스를 불러오지 못했습니다. (HTTP " + status + ")");
            JSONObject release = new JSONObject(RemoteApi.read(connection.getInputStream(), 1_048_576));
            return availableRelease(release);
        } finally {
            connection.disconnect();
        }
    }

    Release availableRelease(JSONObject release) throws Exception {
        String tag = release.getString("tag_name");
        int version = versionCode(tag);
        if (version <= 0) throw new IOException("GitHub 릴리스의 버전 태그를 읽을 수 없습니다.");
        if (version <= Math.max(installed.getLongVersionCode(), versionCode("v" + versionName()))
                || release.optBoolean("draft") || release.optBoolean("prerelease")) return null;
        String expectedUrl = "https://github.com/" + REPOSITORY + "/releases/download/" + tag + "/" + APK;
        JSONArray assets = release.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (!APK.equals(asset.optString("name"))) continue;
            long size = asset.optLong("size");
            if (!expectedUrl.equals(asset.optString("browser_download_url")) || size <= 0 || size > MAX_APK_BYTES) {
                throw new IOException("GitHub 릴리스의 APK 정보를 확인할 수 없습니다.");
            }
            String digest = asset.isNull("digest") ? "" : asset.optString("digest");
            return new Release(tag, version, URI.create(expectedUrl), size, digest);
        }
        throw new IOException("최신 GitHub 릴리스에 Android APK가 없습니다.");
    }

    static int versionCode(String tag) {
        Matcher version = TAG.matcher(tag);
        if (!version.matches()) return -1;
        int major = Integer.parseInt(version.group(1));
        if (major > 2099) return -1;
        int code = RELEASE_VERSION_OFFSET + major * 1_000_000 + Integer.parseInt(version.group(2)) * 1_000
                + Integer.parseInt(version.group(3));
        return code > RELEASE_VERSION_OFFSET && code <= 2_100_000_000 ? code : -1;
    }

    void install(Release release) throws Exception {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        if (!installer.getMySessions().isEmpty()) throw new IOException("Android에서 이전 설치 요청을 처리 중입니다.");
        File apk = File.createTempFile("maccon-update-", ".apk", context.getCacheDir());
        try {
            download(release, apk);
            verify(release, apk);
            submitInstall(installer, apk);
        } finally {
            Files.deleteIfExists(apk.toPath());
        }
    }

    private static void download(Release release, File apk) throws Exception {
        URI url = release.url();
        for (int redirect = 0; redirect <= 5; redirect++) {
            if (!"https".equals(url.getScheme()) || !DOWNLOAD_HOSTS.contains(url.getHost())
                    || url.getRawUserInfo() != null || (url.getPort() != -1 && url.getPort() != 443)) {
                throw new IOException("GitHub의 APK 다운로드 주소를 확인할 수 없습니다.");
            }
            HttpsURLConnection connection = open(url, "application/octet-stream");
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) break;
                    url = url.resolve(location);
                    continue;
                }
                if (status != 200) throw new IOException("GitHub에서 APK를 다운로드하지 못했습니다. (HTTP " + status + ")");
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long size = 0;
                try (InputStream input = connection.getInputStream(); OutputStream output = Files.newOutputStream(apk.toPath())) {
                    byte[] buffer = new byte[32_768];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        size += count;
                        if (size > release.size()) throw new IOException("다운로드한 APK 크기가 릴리스 정보와 다릅니다.");
                        output.write(buffer, 0, count);
                        digest.update(buffer, 0, count);
                    }
                }
                String checksum = "sha256:" + RemoteApi.hex(digest.digest());
                if (size != release.size() || (!release.digest().isEmpty() && !checksum.equalsIgnoreCase(release.digest()))) {
                    throw new IOException("다운로드한 APK가 GitHub 릴리스 정보와 일치하지 않습니다.");
                }
                return;
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("GitHub의 APK 다운로드 주소를 확인할 수 없습니다.");
    }

    private void verify(Release release, File apk) throws IOException {
        PackageInfo candidate = context.getPackageManager().getPackageArchiveInfo(apk.getPath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (candidate == null || !context.getPackageName().equals(candidate.packageName)
                || candidate.getLongVersionCode() != release.versionCode()
                || !release.versionName().equals(candidate.versionName)) {
            throw new IOException("APK의 앱 정보가 GitHub 릴리스와 일치하지 않습니다.");
        }
        if (installed.signingInfo == null || candidate.signingInfo == null
                || !new HashSet<>(Arrays.asList(installed.signingInfo.getApkContentsSigners()))
                    .equals(new HashSet<>(Arrays.asList(candidate.signingInfo.getApkContentsSigners())))) {
            throw new IOException("설치된 맥컨과 업데이트 APK의 서명이 다릅니다. 같은 키로 서명된 APK가 필요합니다.");
        }
    }

    private void submitInstall(PackageInstaller installer, File apk) throws IOException {
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        if (Build.VERSION.SDK_INT >= 33) params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE);
        int sessionId = installer.createSession(params);
        boolean submitted = false;
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (OutputStream output = session.openWrite("base.apk", 0, apk.length())) {
                Files.copy(apk.toPath(), output);
                session.fsync(output);
            }
            Intent result = new Intent(context, UpdateInstallReceiver.class)
                    .setAction(INSTALL_RESULT);
            PendingIntent callback = PendingIntent.getBroadcast(context, sessionId, result,
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            session.commit(callback.getIntentSender());
            submitted = true;
        } finally {
            if (!submitted) installer.abandonSession(sessionId);
        }
    }

    private static HttpsURLConnection open(URI url, String accept) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) url.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(20_000);
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("User-Agent", "MacCon Android");
        return connection;
    }
}
