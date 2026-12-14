#import <AppKit/AppKit.h>
#import <IOKit/IOKitLib.h>
#import <IOKit/hidsystem/ev_keymap.h>
#import <dlfcn.h>
#import <unistd.h>

static NSInteger brightness = 100;
static NSMutableArray<NSWindow *> *shades;

static void updateShades(void) {
    for (NSWindow *shade in shades) [shade orderOut:nil];
    [shades removeAllObjects];
    if (brightness == 100) return;

    for (NSScreen *screen in NSScreen.screens) {
        NSWindow *shade = [[NSWindow alloc] initWithContentRect:screen.frame
            styleMask:NSWindowStyleMaskBorderless backing:NSBackingStoreBuffered defer:NO];
        shade.backgroundColor = NSColor.blackColor;
        shade.opaque = NO;
        shade.alphaValue = 1.0 - brightness / 100.0;
        shade.ignoresMouseEvents = YES;
        shade.hasShadow = NO;
        shade.level = NSStatusWindowLevel + 1;
        shade.collectionBehavior = NSWindowCollectionBehaviorCanJoinAllSpaces |
            NSWindowCollectionBehaviorFullScreenAuxiliary | NSWindowCollectionBehaviorIgnoresCycle;
        [shade orderFrontRegardless];
        [shades addObject:shade];
    }
}

static NSDictionary *mediaKey(int key) {
    if (!CGPreflightPostEventAccess()) {
        CGRequestPostEventAccess();
        return @{@"error": @"Mac의 시스템 설정 → 개인정보 보호 및 보안 → 손쉬운 사용에서 MacConControls를 허용해 주세요."};
    }
    for (int down = 1; down >= 0; down--) {
        int state = down ? NX_KEYDOWN : NX_KEYUP;
        NSEvent *event = [NSEvent otherEventWithType:NSEventTypeSystemDefined location:NSZeroPoint
            modifierFlags:(state << 8) timestamp:0 windowNumber:0 context:nil subtype:NX_SUBTYPE_AUX_CONTROL_BUTTONS
            data1:(key << 16) | (state << 8) data2:-1];
        CGEventRef signal = event.CGEvent;
        if (!signal) return @{@"error": @"macOS 미디어 키를 만들 수 없습니다."};
        CGEventPost(kCGHIDEventTap, signal);
    }
    return @{@"ok": @YES};
}

// These IOAV calls expose the built-in HDMI CEC tunnel on supported Apple silicon Macs.
typedef CFTypeRef (*CreateTunnel)(CFAllocatorRef, io_service_t);
typedef int (*ReadTunnel)(CFTypeRef, uint32_t, void *, uint32_t);
typedef int (*WriteTunnel)(CFTypeRef, uint32_t, const void *, uint32_t);

static BOOL cecSend(CFTypeRef tunnel, ReadTunnel read, WriteTunnel write,
                    const uint8_t *frame, uint8_t length) {
    uint8_t control = 0;
    for (int attempt = 0; attempt < 50; attempt++) {
        if (read(tunnel, 0x3003, &control, 1)) return NO;
        if (!(control & 0x80)) break;
        usleep(10000);
    }
    if (control & 0x80) return NO;
    const uint8_t clear = 0xf0;
    const uint8_t start = 0x90 | (length - 1);
    if (write(tunnel, 0x3004, &clear, 1) || write(tunnel, 0x3020, frame, length)
        || write(tunnel, 0x3003, &start, 1)) return NO;
    for (int attempt = 0; attempt < 800; attempt++) {
        uint8_t flags = 0;
        if (read(tunnel, 0x3004, &flags, 1) || read(tunnel, 0x3003, &control, 1)) return NO;
        if (flags & 0xe0) return NO;
        if ((flags & 0x10) || control == (0x10 | (length - 1))) return YES;
        usleep(1000);
    }
    return NO;
}

static NSDictionary *hdmiVolume(uint8_t key) {
    static const char *framework = "/System/Library/Frameworks/IOKit.framework/IOKit";
    void *library = dlopen(framework, RTLD_LAZY);
    if (!library) return @{@"error": @"HDMI 음량 제어를 사용할 수 없습니다."};
    CreateTunnel create = (CreateTunnel)dlsym(library, "IODPDeviceCreateWithService");
    ReadTunnel read = (ReadTunnel)dlsym(library, "IODPDeviceReadDPCD");
    WriteTunnel write = (WriteTunnel)dlsym(library, "IODPDeviceWriteDPCD");
    io_iterator_t nodes = 0;
    CFTypeRef tunnel = NULL;
    unsigned count = 0;
    if (create && read && write &&
        !IOServiceGetMatchingServices(kIOMainPortDefault, IOServiceMatching("DCPDPDeviceProxy"), &nodes)) {
        for (io_service_t node; (node = IOIteratorNext(nodes)); IOObjectRelease(node)) {
            CFTypeRef candidate = create(kCFAllocatorDefault, node);
            if (!candidate) continue;
            uint8_t cap = 0, control = 0;
            if (!read(candidate, 0x3000, &cap, 1) && (cap & 1) &&
                !read(candidate, 0x3001, &control, 1) && (control & 1) && ++count == 1) {
                tunnel = candidate;
            } else CFRelease(candidate);
        }
        IOObjectRelease(nodes);
    }

    BOOL sent = NO;
    if (count == 1) {
        const unsigned addresses[] = {4, 8, 11};
        uint8_t mask[2] = {0};
        if (!read(tunnel, 0x300e, mask, 2)) {
            for (int index = 0; index < 3; index++) {
                unsigned source = addresses[index];
                if (!((mask[0] | (mask[1] << 8)) & (1u << source))) continue;
                const uint8_t press[] = {(uint8_t)(source << 4), 0x44, key};
                const uint8_t release[] = {(uint8_t)(source << 4), 0x45};
                BOOL pressed = cecSend(tunnel, read, write, press, sizeof press);
                usleep(60000);
                sent = cecSend(tunnel, read, write, release, sizeof release) && pressed;
                break;
            }
        }
    }
    if (tunnel) CFRelease(tunnel);
    dlclose(library);
    return sent ? @{@"ok": @YES, @"hdmi": @YES}
                : @{@"error": @"현재 HDMI 출력에서 음량을 조절할 수 없습니다. TV의 HDMI-CEC 설정을 확인해 주세요."};
}

static NSDictionary *handle(NSString *action) {
    if ([action hasPrefix:@"brightness-"]) {
        if (NSScreen.screens.count == 0) return @{@"error": @"Mac에 활성 화면이 없습니다."};
        brightness = MAX(20, MIN(100, brightness + ([action isEqualToString:@"brightness-up"] ? 10 : -10)));
        updateShades();
        return @{@"ok": @YES, @"brightness": @(brightness)};
    }
    if ([action isEqualToString:@"play-pause"]) return mediaKey(NX_KEYTYPE_PLAY);
    if ([action isEqualToString:@"previous"]) return mediaKey(NX_KEYTYPE_REWIND);
    if ([action isEqualToString:@"next"]) return mediaKey(NX_KEYTYPE_FAST);
    if ([action isEqualToString:@"hdmi-volume-up"]) return hdmiVolume(0x41);
    if ([action isEqualToString:@"hdmi-volume-down"]) return hdmiVolume(0x42);
    if ([action isEqualToString:@"hdmi-mute"]) return hdmiVolume(0x43);
    return @{@"error": @"지원하지 않는 명령입니다."};
}

int main(void) {
    @autoreleasepool {
        [NSApplication sharedApplication];
        [NSApp setActivationPolicy:NSApplicationActivationPolicyAccessory];
        shades = [NSMutableArray array];
        [NSNotificationCenter.defaultCenter addObserverForName:NSApplicationDidChangeScreenParametersNotification
            object:NSApp queue:NSOperationQueue.mainQueue usingBlock:^(__unused NSNotification *note) {
                updateShades();
            }];
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
            char buffer[128];
            while (fgets(buffer, sizeof buffer, stdin)) {
                @autoreleasepool {
                    NSString *action = [[NSString stringWithUTF8String:buffer]
                        stringByTrimmingCharactersInSet:NSCharacterSet.newlineCharacterSet];
                    dispatch_sync(dispatch_get_main_queue(), ^{
                        NSData *data = [NSJSONSerialization dataWithJSONObject:handle(action) options:0 error:nil];
                        fwrite(data.bytes, 1, data.length, stdout);
                        fputc('\n', stdout);
                        fflush(stdout);
                    });
                }
            }
            dispatch_async(dispatch_get_main_queue(), ^{ [NSApp terminate:nil]; });
        });
        [NSApp run];
    }
    return 0;
}
