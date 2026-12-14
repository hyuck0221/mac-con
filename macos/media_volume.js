/* Executed by osascript in the logged-in Mac session. */
ObjC.import("AppKit");

const players = {
    "com.apple.Music": "Apple Music",
    "com.apple.TV": "Apple TV",
    "com.spotify.client": "Spotify",
    "com.apple.QuickTimePlayerX": "QuickTime Player",
    "com.apple.Safari": "Safari",
    "com.google.Chrome": "Chrome",
    "com.naver.Whale": "Whale",
    "com.microsoft.edgemac": "Edge",
};

function nextVolume(volume, step) {
    return Math.max(0, Math.min(100, Math.round(volume + step)));
}

function updatePlayer(app, step, supportsMute) {
    if (app.playerState() !== "playing") return null;
    const muted = supportsMute && app.mute();
    app.soundVolume = nextVolume(muted ? 0 : app.soundVolume(), step);
    if (muted) app.mute = false;
    return app.soundVolume();
}

function updateQuickTime(app, step) {
    for (const movie of app.documents()) {
        if (!movie.playing()) continue;
        movie.audioVolume = nextVolume(movie.muted() ? 0 : movie.audioVolume() * 100, step) / 100;
        movie.muted = false;
        return Math.round(movie.audioVolume() * 100);
    }
    return null;
}

// This function runs in the browser tab. The step is the only input from macOS.
function updatePage(step) {
    const playing = Array.from(document.querySelectorAll("video, audio")).filter(
        media => !media.paused && !media.ended && media.readyState >= 2
    );
    const media = playing.find(item => !item.muted) || playing[0];
    if (!media) return "";

    const volume = Math.max(0, Math.min(1, (media.muted ? 0 : media.volume) + step / 100));
    media.volume = volume;
    if (volume > 0) media.muted = false;
    return "volume:" + Math.round((media.muted ? 0 : media.volume) * 100);
}

function* browserTabs(app, safari) {
    const windows = app.windows();
    for (const window of windows) {
        yield safari ? window.currentTab : window.activeTab();
    }
    for (const window of windows) yield* window.tabs();
}

function updateBrowser(app, safari, step) {
    const script = "(" + updatePage.toString() + ")(" + step + ")";
    for (const tab of browserTabs(app, safari)) {
        // Browser settings and new-tab pages do not expose a web player.
        if (!/^(https?|file):/.test(tab.url())) continue;
        const result = safari ? app.doJavaScript(script, { in: tab }) : tab.execute({ javascript: script });
        const match = /^volume:(\d+)$/.exec(result);
        if (match) return Number(match[1]);
    }
    return null;
}

function run(args) {
    const step = Number(args[0]);
    if (step !== 6 && step !== -6) throw new Error("Invalid volume step");

    const workspace = $.NSWorkspace.sharedWorkspace;
    const front = ObjC.unwrap(workspace.frontmostApplication.bundleIdentifier);
    const running = ObjC.unwrap(workspace.runningApplications)
        .map(app => ObjC.unwrap(app.bundleIdentifier));
    const candidates = Object.keys(players).filter(id => running.includes(id));
    if (candidates.includes(front)) {
        candidates.splice(candidates.indexOf(front), 1);
        candidates.unshift(front);
    }

    let error = "재생 중인 지원 미디어를 찾지 못했습니다.";
    for (const id of candidates) {
        const app = Application(id);
        try {
            let volume;
            switch (id) {
                case "com.apple.Music":
                case "com.apple.TV":
                case "com.spotify.client":
                    volume = updatePlayer(app, step, id !== "com.spotify.client");
                    break;
                case "com.apple.QuickTimePlayerX":
                    volume = updateQuickTime(app, step);
                    break;
                default:
                    volume = updateBrowser(app, id === "com.apple.Safari", step);
            }
            if (Number.isInteger(volume) && volume >= 0 && volume <= 100) {
                return JSON.stringify({ mediaVolume: volume });
            }
        } catch (failure) {
            const name = players[id];
            if (failure.errorNumber === -1743) {
                error = `Mac의 시스템 설정 → 개인정보 보호 및 보안 → 자동화에서 ${name} 제어를 허용해 주세요.`;
            } else if (/JavaScript from Apple Events/i.test(failure.message)) {
                error = `${name}에서 ‘Apple 이벤트에서 JavaScript 허용’을 켜 주세요.`;
            } else {
                return JSON.stringify({ error: `${name}의 재생 음량을 조절할 수 없습니다.` });
            }
        }
    }
    return JSON.stringify({ error });
}
