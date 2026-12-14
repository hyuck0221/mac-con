package dev.maccon.remote;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

@SuppressWarnings("deprecation")
final class Discovery {
    static final String SERVICE = "_maccon._tcp.";
    final ConnectivityManager connectivity;
    private final NsdManager nsd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
    private final Set<String> seen = new HashSet<>();
    private NsdManager.DiscoveryListener listener;
    private boolean resolving;
    private Consumer<Device> found;
    private Consumer<String> status;

    static final class Device {
        final String id;
        final String name;
        final RemoteApi.Endpoint endpoint;

        Device(String id, String name, RemoteApi.Endpoint endpoint) {
            this.id = id;
            this.name = name;
            this.endpoint = endpoint;
        }
    }

    Discovery(Context context) {
        connectivity = context.getSystemService(ConnectivityManager.class);
        nsd = context.getSystemService(NsdManager.class);
    }

    void start(Consumer<Device> onDevice, Consumer<String> onStatus) {
        if (listener != null) return;
        found = onDevice;
        status = onStatus;
        listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onServiceLost(NsdServiceInfo info) {
                main.post(() -> { if (listener == this) seen.remove(info.getServiceName()); });
            }
            @Override public void onDiscoveryStopped(String type) {}
            @Override public void onStopDiscoveryFailed(String type, int error) {}
            @Override public void onStartDiscoveryFailed(String type, int error) {
                main.post(() -> {
                    if (listener != this) return;
                    listener = null;
                    status.accept("동일 네트워크 검색을 시작할 수 없습니다. 주소로 연결할 수 있어요.");
                });
            }
            @Override public void onServiceFound(NsdServiceInfo service) {
                main.post(() -> {
                    if (listener != this || !seen.add(service.getServiceName())) return;
                    queue.add(service);
                    resolveNext();
                });
            }
        };
        try {
            nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (RuntimeException error) {
            listener = null;
            status.accept("동일 네트워크 검색을 시작할 수 없습니다.");
        }
    }

    private void resolveNext() {
        if (listener == null || resolving || queue.isEmpty()) return;
        NsdManager.DiscoveryListener generation = listener;
        resolving = true;
        NsdServiceInfo pending = queue.remove();
        try {
            nsd.resolveService(pending, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo service, int error) {
                    main.post(() -> finish(generation, null));
                }
                @Override public void onServiceResolved(NsdServiceInfo service) {
                    main.post(() -> finish(generation, service));
                }
            });
        } catch (RuntimeException error) {
            resolving = false;
            main.post(this::resolveNext);
        }
    }

    private void finish(NsdManager.DiscoveryListener generation, NsdServiceInfo service) {
        resolving = false;
        if (listener == generation && service != null) {
            InetAddress address = service.getHost();
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                for (InetAddress available : service.getHostAddresses()) {
                    if (address == null || available instanceof Inet4Address) address = available;
                }
            }
            byte[] id = service.getAttributes().get("id");
            if (address != null && service.getPort() > 0) {
                String identity = id == null ? "" : new String(id, StandardCharsets.US_ASCII);
                found.accept(new Device(identity, service.getServiceName(),
                        new RemoteApi.Endpoint(address.getHostAddress(), service.getPort(), RemoteApi.LAN)));
            }
        }
        resolveNext();
    }

    void stop() {
        NsdManager.DiscoveryListener previous = listener;
        listener = null;
        seen.clear();
        queue.clear();
        if (previous != null) {
            try { nsd.stopServiceDiscovery(previous); } catch (IllegalArgumentException ignored) {}
        }
    }

}
