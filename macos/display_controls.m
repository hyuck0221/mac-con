#import <AppKit/AppKit.h>
#import <IOKit/hidsystem/ev_keymap.h>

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

static BOOL dragging;
static NSTimer *releaseTimer;
static NSTimeInterval lastClick;
static CGPoint lastPoint;
static int clickCount;

static BOOL postMouse(CGEventType type, CGPoint point, CGMouseButton button, int count, int dx, int dy) {
    CGEventRef event = CGEventCreateMouseEvent(NULL, type, point, button);
    if (!event) return NO;
    CGEventSetIntegerValueField(event, kCGMouseEventClickState, count);
    CGEventSetIntegerValueField(event, kCGMouseEventDeltaX, dx);
    CGEventSetIntegerValueField(event, kCGMouseEventDeltaY, dy);
    CGEventPost(kCGHIDEventTap, event);
    CFRelease(event);
    return YES;
}

static CGPoint cursor(void) {
    CGEventRef event = CGEventCreate(NULL);
    CGPoint point = CGEventGetLocation(event);
    CFRelease(event);
    return point;
}

static void releaseDrag(void) {
    [releaseTimer invalidate];
    releaseTimer = nil;
    if (dragging) postMouse(kCGEventLeftMouseUp, cursor(), kCGMouseButtonLeft, 1, 0, 0);
    dragging = NO;
}

static NSDictionary *pointer(NSString *action) {
    NSArray<NSString *> *fields = [action componentsSeparatedByString:@"/"];
    if (fields.count != 4) return @{@"error": @"잘못된 포인터 명령입니다."};
    NSString *kind = fields[1];
    int dx = fields[2].intValue, dy = fields[3].intValue;
    NSDictionary *ok = @{@"ok": @YES};
    NSDictionary *failed = @{@"error": @"Mac에서 마우스 입력을 만들 수 없습니다."};
    if ([kind isEqualToString:@"release"]) {
        releaseDrag();
        return ok;
    }
    if (!CGPreflightPostEventAccess()) {
        if ([kind isEqualToString:@"ready"]) CGRequestPostEventAccess();
        return @{@"error": @"Mac 시스템 설정 → 개인정보 보호 및 보안 → 손쉬운 사용에서 MacConControls를 허용한 뒤 다시 연결하세요."};
    }
    if ([kind isEqualToString:@"ready"]) return ok;
    BOOL drag = [kind isEqualToString:@"drag"];
    if (!drag && dragging) releaseDrag();
    if ([kind isEqualToString:@"scroll"]) {
        CGEventRef event = CGEventCreateScrollWheelEvent(NULL, kCGScrollEventUnitPixel, 2, dy, dx);
        if (!event) return failed;
        CGEventPost(kCGHIDEventTap, event);
        CFRelease(event);
        return ok;
    }
    CGPoint point = cursor();
    BOOL doubleClick = [kind isEqualToString:@"double"];
    if ([kind isEqualToString:@"left"] || [kind isEqualToString:@"right"] || doubleClick) {
        BOOL right = [kind isEqualToString:@"right"];
        NSTimeInterval now = NSProcessInfo.processInfo.systemUptime;
        BOOL repeated = !right && now - lastClick <= NSEvent.doubleClickInterval &&
            hypot(point.x - lastPoint.x, point.y - lastPoint.y) < 5;
        clickCount = doubleClick ? 2 : repeated ? clickCount + 1 : 1;
        lastClick = right ? 0 : now;
        lastPoint = point;
        CGMouseButton button = right ? kCGMouseButtonRight : kCGMouseButtonLeft;
        for (int count = doubleClick ? 1 : clickCount; count <= clickCount; count++) {
            if (!postMouse(right ? kCGEventRightMouseDown : kCGEventLeftMouseDown, point, button, count, 0, 0) ||
                !postMouse(right ? kCGEventRightMouseUp : kCGEventLeftMouseUp, point, button, count, 0, 0))
                return failed;
        }
        return ok;
    }
    if (drag) {
        if (!dragging && !postMouse(kCGEventLeftMouseDown, point, kCGMouseButtonLeft, 1, 0, 0)) return failed;
        dragging = YES;
        // Release even if the phone sleeps, disconnects or loses the touch-up packet.
        [releaseTimer invalidate];
        releaseTimer = [NSTimer scheduledTimerWithTimeInterval:1.5 repeats:NO block:^(NSTimer *timer) {
            releaseDrag();
        }];
        if (!dx && !dy) return ok;
    } else if (![kind isEqualToString:@"move"]) return failed;
    CGPoint target = CGPointMake(point.x + dx, point.y + dy);
    return postMouse(drag ? kCGEventLeftMouseDragged : kCGEventMouseMoved, target,
                     kCGMouseButtonLeft, drag ? 1 : 0, dx, dy) ? ok : failed;
}

static NSDictionary *handle(NSString *action) {
    if ([action hasPrefix:@"pointer/"]) return pointer(action);
    if ([action hasPrefix:@"brightness-"]) {
        if (NSScreen.screens.count == 0) return @{@"error": @"Mac에 활성 화면이 없습니다."};
        brightness = MAX(20, MIN(100, brightness + ([action isEqualToString:@"brightness-up"] ? 10 : -10)));
        updateShades();
        return @{@"ok": @YES, @"brightness": @(brightness)};
    }
    if ([action isEqualToString:@"play-pause"]) return mediaKey(NX_KEYTYPE_PLAY);
    if ([action isEqualToString:@"previous"]) return mediaKey(NX_KEYTYPE_REWIND);
    if ([action isEqualToString:@"next"]) return mediaKey(NX_KEYTYPE_FAST);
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
            dispatch_async(dispatch_get_main_queue(), ^{ releaseDrag(); [NSApp terminate:nil]; });
        });
        [NSApp run];
    }
    return 0;
}
