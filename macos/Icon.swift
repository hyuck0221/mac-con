import AppKit

let directory = URL(fileURLWithPath: CommandLine.arguments[1])
try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
for size in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let pixels = size * scale
        let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: pixels, pixelsHigh: pixels,
            bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
            colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
        NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: bitmap)
        let factor = CGFloat(pixels) / 48
        NSGraphicsContext.current!.cgContext.scaleBy(x: factor, y: factor)
        let shape = NSBezierPath(roundedRect: NSRect(x: 4, y: 4, width: 40, height: 40), xRadius: 9, yRadius: 9)
        NSGradient(starting: NSColor(srgbRed: 0.27, green: 0.55, blue: 1, alpha: 1),
                   ending: NSColor(srgbRed: 0.12, green: 0.23, blue: 0.91, alpha: 1))!.draw(in: shape, angle: -80)
        NSColor.white.setFill()
        for (i, height) in [10, 22, 16, 8].enumerated() {
            NSBezierPath(roundedRect: NSRect(x: 11 + i * 7, y: 24 - height / 2,
                width: 5, height: height), xRadius: 2.5, yRadius: 2.5).fill()
        }
        NSGraphicsContext.current = nil
        let name = "icon_\(size)x\(size)" + (scale == 2 ? "@2x" : "") + ".png"
        try bitmap.representation(using: .png, properties: [:])!.write(to: directory.appendingPathComponent(name))
    }
}
