package dev.maccon.remote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Shared wallpaper for the pairing illustration and device panel. */
@android.annotation.SuppressLint("ViewConstructor") // Created programmatically with a required artwork variant.
final class SignalArt extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final boolean monitor;
    private final RadialGradient glow = new RadialGradient(0, 0, 150, 0x604579ff, 0x004579ff, Shader.TileMode.CLAMP);
    private final RadialGradient shadow = new RadialGradient(0, 0, 100, 0x6542599b, 0x0042599b, Shader.TileMode.CLAMP);
    private final LinearGradient sky = gradient(40, 120, 350, 0, 0xff102477, 0xff234efe, 0xff86e7ff);
    private final LinearGradient azure = gradient(222, 149, 291, 31, 0xff101f83, 0xff264cff, 0xff72bbff);
    private final LinearGradient violet = gradient(222, 149, 291, 31, 0xff101f83, 0xff264cff, 0xff756afa);
    private final LinearGradient shade = gradient(40, 0, 294, 0, 0xff122570, 0x00122570);
    private final LinearGradient stand = gradient(0, 51, 0, 88, 0xff596380, 0xffb4bed4, 0xfff6f9ff);
    private final LinearGradient foot = gradient(-36, 0, 36, 0, 0xff9daac8, 0xffffffff, 0xffa5b1ca);
    private final LinearGradient frame = gradient(-103, 0, 103, 0, 0xffaab7d1, 0xffe4eafa, 0xffa5b3cc);

    SignalArt(Context context, boolean monitor) {
        super(context);
        this.monitor = monitor;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private static LinearGradient gradient(float x, float y, float endX, float endY, int... colors) {
        return new LinearGradient(x, y, endX, endY, colors, null, Shader.TileMode.CLAMP);
    }

    private void solid(int color) {
        paint.setShader(null);
        paint.setColor(color);
    }

    // Draw in a 360 × 180 coordinate system, independent of screen density.
    private void wallpaper(Canvas c) {
        paint.setShader(sky);
        c.drawRect(0, 0, 360, 180, paint);
        for (int i = 0; i < 4; i++) {
            float offset = i * 39;
            path.rewind();
            path.moveTo(0, 88 + offset);
            path.cubicTo(170, 12 + offset, 188 + offset, 208, 306 + offset, -8);
            path.lineTo(370, -8);
            path.lineTo(370, 190);
            path.lineTo(0, 190);
            path.close();
            paint.setShader(i % 2 == 0 ? azure : violet);
            c.drawPath(path, paint);
            solid(0x60ffffff);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(.65f);
            c.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            solid(0xffffffff);
        }
        if (!monitor) {
            paint.setShader(shade);
            c.drawRect(0, 0, 360, 180, paint);
        }
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(resolveSize(0, widthSpec), resolveSize(0, heightSpec));
    }

    @Override protected void onDraw(Canvas c) {
        if (!monitor) {
            c.scale(getWidth() / 360f, getHeight() / 180f);
            wallpaper(c);
            return;
        }
        float scale = Math.min(getWidth() / 360f, getHeight() / 300f);
        c.translate(getWidth() / 2f, getHeight() / 2f);
        c.scale(scale, scale);
        paint.setShader(glow);
        c.drawCircle(0, 0, 150, paint);
        solid(0x384674ff);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.8f);
        for (int r = 95; r <= 145; r += 25) c.drawCircle(0, 0, r, paint);
        paint.setStyle(Paint.Style.FILL);
        solid(0xff709aff);
        c.drawCircle(-116, -87, 4, paint);
        c.drawCircle(116, 31, 3, paint);
        c.save();
        c.translate(0, 89);
        c.scale(1, .095f);
        paint.setShader(shadow);
        c.drawCircle(0, 0, 100, paint);
        c.restore();
        solid(0xffffffff);
        paint.setShader(stand);
        c.drawRoundRect(-22, 46, 22, 87, 3, 3, paint);
        paint.setShader(foot);
        c.drawRoundRect(-36, 85, 36, 89, 2, 2, paint);
        paint.setShader(frame);
        c.drawRoundRect(-103, -79, 103, 61, 10, 10, paint);
        solid(0xff101831);
        c.drawRoundRect(-102, -78, 102, 44, 9, 9, paint);
        c.save();
        path.rewind();
        path.addRoundRect(-96, -72, 96, 38, 4, 4, Path.Direction.CW);
        c.clipPath(path);
        c.translate(-96, -72);
        c.scale(192f / 360, 110f / 180);
        wallpaper(c);
        c.restore();
        solid(0x280c2575);
        c.drawCircle(87, -59, 32, paint);
        solid(0xffffffff);
        c.drawCircle(87, -63, 32, paint);
        solid(0xff2855ef);
        c.drawCircle(87, -54, 3, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(4);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int r = 10; r <= 18; r += 8) {
            c.drawArc(87-r, -54-r, 87+r, -54+r, 225, 90, false, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }
}
