import SwiftUI
import ServiceManagement
import CoreImage.CIFilterBuiltins

// Prefer a physical interface over virtual adapters and VPNs.
func localAddress() -> String? {
    var list: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&list) == 0 else { return nil }
    defer { freeifaddrs(list) }
    var fallback: String?
    var cursor = list
    while let item = cursor {
        cursor = item.pointee.ifa_next
        let interface = item.pointee
        guard let addr = interface.ifa_addr, addr.pointee.sa_family == AF_INET,
              interface.ifa_flags & UInt32(IFF_UP) != 0 else { continue }
        var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        guard getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count),
                          nil, 0, NI_NUMERICHOST) == 0 else { continue }
        let ip = String(cString: host)
        guard ip.hasPrefix("10.") || ip.hasPrefix("192.168.") ||
              ip.range(of: #"^172\.(1[6-9]|2[0-9]|3[01])\."#, options: .regularExpression) != nil else { continue }
        if String(cString: interface.ifa_name).hasPrefix("en") { return ip }
        fallback = ip
    }
    return fallback
}

func qrImage(_ link: String) -> CGImage? {
    let generator = CIFilter.qrCodeGenerator()
    generator.message = Data(link.utf8)
    generator.correctionLevel = "M"
    guard let qr = generator.outputImage else { return nil }
    let scaled = qr.transformed(by: CGAffineTransform(scaleX: 10, y: 10))
    return CIContext().createCGImage(scaled, from: scaled.extent)
}

final class Server: ObservableObject {
    @Published var ready = false
    @Published var changing = false
    var starting: Bool { changing && input != nil }
    @Published var error: String?
    @Published var paired = false
    @Published var pin = ""
    @Published var address = localAddress()
    private var identity = ""
    private var process: Process?
    private var input: FileHandle?
    private var visible = false
    private var issued = false

    var link: String? {
        guard let address, !pin.isEmpty else { return nil }
        return "maccon://pair/\(address)/\(identity)/\(pin)"
    }

    func display(_ open: Bool) {
        visible = open
        if open && ready && !issued { issue() }
    }

    func issue() {
        guard ready else { return }
        paired = false
        issued = true
        try? input?.write(contentsOf: Data("issue\n".utf8))
    }

    func stop() {
        UserDefaults.standard.set(true, forKey: "disabled")
        changing = true
        ready = false
        pin = ""
        close()
    }

    func close() {
        try? input?.close()
        input = nil
    }

    func start() {
        guard process == nil else { return }
        UserDefaults.standard.set(false, forKey: "disabled")
        changing = true
        error = nil
        paired = false
        issued = false
        let child = Process()
        let commands = Pipe(), events = Pipe()
        child.executableURL = Bundle.main.url(forResource: "MacConServer", withExtension: nil,
                                              subdirectory: "MacConServer")
        child.arguments = ["--desktop"]
        child.standardInput = commands
        child.standardOutput = events
        do {
            try child.run()
        } catch {
            self.error = "서버를 실행할 수 없습니다. 앱을 다시 설치해 주세요."
            changing = false
            return
        }
        process = child
        input = commands.fileHandleForWriting
        Task {
            do {
                for try await event in events.fileHandleForReading.bytes.lines {
                    await MainActor.run {
                        if event.hasPrefix("ready ") {
                            self.identity = String(event.dropFirst(6))
                            self.ready = true
                            self.changing = false
                            self.display(self.visible)
                        } else if event.hasPrefix("code ") {
                            self.pin = String(event.dropFirst(5))
                        } else if event == "paired" {
                            self.paired = true
                            self.pin = ""
                        }
                    }
                }
            } catch { }
            await MainActor.run {
                if self.input != nil {
                    self.error = "서버를 실행할 수 없습니다. 기존 맥컨 서버가 켜져 있다면 종료한 뒤 다시 켜세요."
                }
                self.close()
                self.ready = false
                self.pin = ""
                self.changing = false
                self.process = nil
            }
        }
    }
}

struct Panel: View {
    @ObservedObject var server: Server
    @State private var login = SMAppService.mainApp.status
    @State private var loginError = false
    private let timer = Timer.publish(every: 3, on: .main, in: .common).autoconnect()

    var body: some View {
        VStack(spacing: 16) {
            HStack(spacing: 10) {
                Image(nsImage: NSApp.applicationIconImage).resizable().frame(width: 46, height: 46)
                VStack(alignment: .leading, spacing: 3) {
                    Text("맥컨").font(.title2.bold())
                    HStack(spacing: 5) {
                        Circle().fill(server.ready ? Color.green : .secondary).frame(width: 7, height: 7)
                        Text(server.changing ? "처리 중" : server.ready ? "서버 실행 중" : "서버 꺼짐")
                            .foregroundStyle(.secondary)
                    }.font(.callout)
                }
                Spacer()
                Toggle("서버", isOn: Binding(get: { server.ready }, set: { $0 ? server.start() : server.stop() }))
                    .labelsHidden().toggleStyle(.switch).disabled(server.changing)
            }
            Group {
                if let error = server.error {
                    Label(error, systemImage: "exclamationmark.triangle").foregroundStyle(.orange)
                } else if server.ready && !server.pin.isEmpty {
                    VStack(spacing: 12) {
                        if let link = server.link, let image = qrImage(link) {
                            Image(decorative: image, scale: 1).interpolation(.none).resizable()
                                .frame(width: 164, height: 164).padding(18)
                                .background(.white, in: RoundedRectangle(cornerRadius: 18))
                            Text("같은 Wi-Fi에서 QR 코드를 스캔하세요").font(.callout)
                        } else {
                            Text("Wi-Fi에 연결하면 QR 코드가 표시됩니다.")
                        }
                        Divider()
                        HStack {
                            VStack(alignment: .leading, spacing: 4) {
                                Text("직접 연결").font(.caption).foregroundStyle(.secondary)
                                Text(server.address ?? "주소 없음").monospacedDigit().textSelection(.enabled)
                            }
                            Spacer()
                            Text(server.pin).font(.system(size: 22, weight: .semibold, design: .rounded))
                                .monospacedDigit().kerning(2).textSelection(.enabled)
                            Button(action: server.issue) { Image(systemName: "arrow.clockwise") }
                                .buttonStyle(.borderless).help("새 연결 코드 발급")
                        }
                    }
                } else if server.ready && server.paired {
                    VStack(spacing: 10) {
                        Label("Mac 연결 완료", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                        Button("다른 기기 연결", action: server.issue)
                    }
                } else if server.ready || server.changing {
                    ProgressView().controlSize(.small)
                        .frame(height: server.address != nil && (server.ready || server.starting) ? 285 : nil)
                } else {
                    Text("서버를 켜면 휴대폰에서 이 Mac을 제어할 수 있어요.").foregroundStyle(.secondary)
                }
            }
            .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            .padding(16).frame(maxWidth: .infinity)
            .background(.quaternary.opacity(0.6), in: RoundedRectangle(cornerRadius: 20))
            HStack {
                Text("로그인 시 자동 실행")
                Spacer()
                Toggle("로그인 시 자동 실행", isOn: Binding(get: { login == .enabled || login == .requiresApproval },
                set: { enabled in
                    do {
                        if enabled { try SMAppService.mainApp.register() }
                        else { try SMAppService.mainApp.unregister() }
                        loginError = false
                    } catch { loginError = true }
                    login = SMAppService.mainApp.status
                })).labelsHidden().toggleStyle(.switch).controlSize(.small)
            }
            if login == .requiresApproval || loginError {
                Button("시스템 설정에서 로그인 항목 확인", action: SMAppService.openSystemSettingsLoginItems)
            }
            Divider()
            HStack {
                Text(Host.current().localizedName ?? "Mac").lineLimit(1)
                Spacer()
                Button("맥컨 종료") { NSApp.terminate(nil) }.buttonStyle(.plain)
            }.font(.callout).foregroundStyle(.secondary)
        }.padding(20).frame(width: 336)
        .onReceive(timer) { _ in
            let current = localAddress()
            if current != server.address { server.address = current }
            login = SMAppService.mainApp.status
        }
    }
}

final class MenuPanel: NSPanel {
    override var canBecomeKey: Bool { true }
    override func cancelOperation(_ sender: Any?) { orderOut(nil) }

    func place(size: CGSize, below button: NSStatusBarButton) {
        guard let anchor = button.window, let screen = anchor.screen else { return }
        let bounds = screen.visibleFrame
        let buttonFrame = anchor.convertToScreen(button.convert(button.bounds, to: nil))
        let top = min(buttonFrame.minY, bounds.maxY) - 5
        let x = min(max(bounds.minX + 5, buttonFrame.midX - size.width / 2), bounds.maxX - size.width - 5)
        let rect = NSRect(x: x.rounded(), y: top - ceil(size.height), width: size.width, height: ceil(size.height))
        if frame != rect { setFrame(rect, display: true) }
    }
}

final class Delegate: NSObject, NSApplicationDelegate, NSWindowDelegate {
    let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
    let panel = MenuPanel(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel],
                          backing: .buffered, defer: false)
    let server = Server()

    func applicationDidFinishLaunching(_ notification: Notification) {
        signal(SIGPIPE, SIG_IGN)
        item.button?.image = NSImage(systemSymbolName: "waveform", accessibilityDescription: "맥컨")
        item.button?.target = self
        item.button?.action = #selector(toggle)
        panel.delegate = self
        panel.level = .popUpMenu
        panel.collectionBehavior = [.transient, .moveToActiveSpace, .fullScreenAuxiliary]
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.animationBehavior = .none
        panel.isMovable = false
        panel.hidesOnDeactivate = false
        panel.title = "맥컨"
        if !UserDefaults.standard.bool(forKey: "disabled") { server.start() }
        if SMAppService.mainApp.status != .enabled || server.error != nil { toggle() }
    }

    @objc func toggle() {
        if panel.isVisible { panel.orderOut(nil); return }
        guard let button = item.button else { return }
        server.address = localAddress()
        server.display(true)

        // Measure offscreen and set the whole frame before the first visible draw.
        let content = Panel(server: server)
            .onExitCommand { [weak panel] in panel?.orderOut(nil) }
            .fixedSize()
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
            .background(GeometryReader { [weak panel, weak button] geometry in
                Color.clear.onChange(of: geometry.size) { size in
                    if let button { panel?.place(size: size, below: button) }
                }
            })
            .frame(maxHeight: .infinity, alignment: .top)
        let host = NSHostingView(rootView: content)
        let size = host.fittingSize
        host.sizingOptions = []
        panel.contentView = host
        panel.place(size: size, below: button)
        host.layoutSubtreeIfNeeded()
        panel.makeKeyAndOrderFront(nil)
    }

    func windowDidResignKey(_ notification: Notification) {
        panel.orderOut(nil)
        server.display(false)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !panel.isVisible { toggle() }
        return true
    }
    func applicationWillTerminate(_ notification: Notification) { server.close() }
}

let app = NSApplication.shared
let delegate = Delegate()
app.delegate = delegate
app.run()
