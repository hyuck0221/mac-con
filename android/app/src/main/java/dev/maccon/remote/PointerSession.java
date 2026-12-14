package dev.maccon.remote;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Main-thread queue. A single in-flight request preserves click and drag order. */
final class PointerSession {
    private static final class Input {
        final String kind;
        int x, y;

        Input(String kind, int x, int y) {
            this.kind = kind;
            this.x = x;
            this.y = y;
        }
    }

    private final ArrayDeque<Input> queue = new ArrayDeque<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker;
    private final RemoteApi.Endpoint endpoint;
    private final PairingClient.Credential credential;
    private final String instance;
    private final Consumer<Exception> failed;
    private final Consumer<Boolean> waiting;
    private final Runnable revealWait;
    private boolean waitVisible;
    private final Runnable dispatch = this::flush;
    private boolean closed, sending, dragging;

    PointerSession(ExecutorService worker, RemoteApi.Endpoint endpoint, PairingClient.Credential credential,
                   String instance, Consumer<Exception> failed, Consumer<Boolean> waiting) {
        this.worker = worker;
        this.endpoint = endpoint;
        this.credential = credential;
        this.instance = instance;
        this.failed = failed;
        this.waiting = waiting;
        revealWait = () -> {
            waitVisible = true;
            waiting.accept(true);
        };
    }

    void send(String kind, int x, int y) {
        if (closed) return;
        Input last = queue.peekLast();
        boolean motion = kind.equals("move") || kind.equals("scroll") || kind.equals("drag");
        if (motion && last != null && last.kind.equals(kind)
                && Math.abs(last.x + x) <= 9999 && Math.abs(last.y + y) <= 9999) {
            last.x += x;
            last.y += y;
        } else {
            if (queue.size() >= 24) {
                close();
                failed.accept(new java.io.IOException("연결이 느립니다. 네트워크를 확인해 주세요."));
                return;
            }
            queue.addLast(new Input(kind, x, y));
        }
        if (!sending && queue.size() == 1 && !main.hasCallbacks(dispatch)) {
            main.postDelayed(dispatch, motion ? 12 : 0);
        }
    }

    private void request(Input event) throws Exception {
        RemoteApi.call(endpoint, credential.key, credential.client,
                "pointer/" + event.kind + "/" + event.x + "/" + event.y, instance);
    }

    private void flush() {
        if (closed || sending || queue.isEmpty()) return;
        Input input = queue.removeFirst();
        sending = true;
        main.postDelayed(revealWait, 180);
        dragging = input.kind.equals("drag");
        worker.execute(() -> {
            try {
                request(input);
                main.post(() -> {
                    if (closed) return;
                    clearWait();
                    sending = false;
                    flush();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (closed) return;
                    close();
                    failed.accept(error);
                });
            }
        });
    }

    private void clearWait() {
        main.removeCallbacks(revealWait);
        if (waitVisible) waiting.accept(false);
        waitVisible = false;
    }

    void close() {
        if (closed) return;
        closed = true;
        clearWait();
        main.removeCallbacks(dispatch);
        queue.clear();
        if (dragging) {
            worker.execute(() -> {
                try { request(new Input("release", 0, 0)); }
                catch (Exception ignored) { /* The Mac also expires a lost drag. */ }
            });
        }
    }
}
