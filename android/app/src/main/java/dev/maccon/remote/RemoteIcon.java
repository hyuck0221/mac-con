package dev.maccon.remote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

@android.annotation.SuppressLint("ViewConstructor") // Programmatic icons always specify a symbol.
final class RemoteIcon extends View {
    enum Symbol { HELP, POINTER, SIGNAL, GEAR, DOWN, BACK, REFRESH, ADD, POWER, SCREEN_OFF, SCREEN_ON,
        PLUS, MINUS, SOUND, MUTE, SUN, PREVIOUS, PLAY_PAUSE, NEXT, MAC, REMOVE }

    private final Symbol symbol;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF arc = new RectF();

    RemoteIcon(Context context, Symbol symbol, int color) {
        super(context);
        this.symbol = symbol;
        setColor(color);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setColor(int color) {
        paint.setColor(color);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = Math.min(getWidth(), getHeight()) / 24f;
        canvas.save();
        canvas.translate((getWidth() - 24 * scale) / 2, (getHeight() - 24 * scale) / 2);
        canvas.scale(scale, scale);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.7f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        switch (symbol) {
            case HELP:
                canvas.drawCircle(12, 12, 9, paint);
                arc.set(9, 6.5f, 15, 12);
                canvas.drawArc(arc, 187, 260, false, paint);
                lines(canvas, 12, 12, 12, 13.5f);
                canvas.drawPoint(12, 17, paint);
                break;
            case POINTER:
                lines(canvas, 4, 3, 20.5f, 11, 13.5f, 12.5f, 18.5f, 19, 15.5f, 21,
                        10.5f, 14.5f, 7, 20, 4, 3);
                break;
            case SIGNAL:
                paint.setStrokeWidth(3.3f);
                lines(canvas, 3, 10, 3, 14);
                lines(canvas, 9, 4, 9, 20);
                lines(canvas, 15, 7, 15, 17);
                lines(canvas, 21, 11, 21, 13);
                break;
            case GEAR:
                canvas.drawCircle(12, 12, 6.5f, paint);
                canvas.drawCircle(12, 12, 2.5f, paint);
                for (int angle = 0; angle < 360; angle += 45) {
                    canvas.save();
                    canvas.rotate(angle, 12, 12);
                    canvas.drawLine(12, 3.5f, 12, 5.5f, paint);
                    canvas.restore();
                }
                break;
            case DOWN: lines(canvas, 7, 9.5f, 12, 14.5f, 17, 9.5f); break;
            case BACK:
                lines(canvas, 12, 5.5f, 5.5f, 12, 12, 18.5f);
                lines(canvas, 5.5f, 12, 19, 12);
                break;
            case REFRESH:
                arc.set(5, 5, 19, 19);
                canvas.drawArc(arc, 8, 305, false, paint);
                lines(canvas, 19, 5, 19, 10, 14, 10);
                break;
            case ADD: case PLUS:
                lines(canvas, 6, 12, 18, 12);
                lines(canvas, 12, 6, 12, 18);
                break;
            case MINUS: lines(canvas, 6, 12, 18, 12); break;
            case POWER:
                arc.set(4.5f, 5, 19.5f, 20);
                canvas.drawArc(arc, -53, 286, false, paint);
                lines(canvas, 12, 3, 12, 11);
                break;
            case SCREEN_OFF: case SCREEN_ON: case MAC:
                canvas.drawRoundRect(3, 4.5f, 21, 17, 2, 2, paint);
                lines(canvas, 12, 17, 12, 20);
                lines(canvas, 8.5f, 20, 15.5f, 20);
                if (symbol == Symbol.SCREEN_ON) {
                    lines(canvas, 12, 8, 12, 13.5f);
                } else if (symbol == Symbol.SCREEN_OFF) {
                    lines(canvas, 9.5f, 10.75f, 14.5f, 10.75f);
                }
                break;
            case SOUND: case MUTE:
                lines(canvas, 4, 9, 7, 9, 11.5f, 5.5f, 11.5f, 18.5f, 7, 15, 4, 15, 4, 9);
                if (symbol == Symbol.MUTE) {
                    lines(canvas, 15, 9, 20, 15);
                    lines(canvas, 20, 9, 15, 15);
                } else {
                    arc.set(8, 8, 17, 16);
                    canvas.drawArc(arc, -58, 116, false, paint);
                    arc.set(5, 5, 21, 19);
                    canvas.drawArc(arc, -55, 110, false, paint);
                }
                break;
            case SUN:
                canvas.drawCircle(12, 12, 4, paint);
                for (int angle = 0; angle < 360; angle += 45) {
                    canvas.save();
                    canvas.rotate(angle, 12, 12);
                    canvas.drawLine(12, 3, 12, 5, paint);
                    canvas.restore();
                }
                break;
            case PREVIOUS: case NEXT:
                if (symbol == Symbol.PREVIOUS) {
                    canvas.translate(24, 0);
                    canvas.scale(-1, 1);
                }
                triangle(canvas, 6, 6, 15.5f, 12, 6, 18);
                lines(canvas, 18, 6, 18, 18);
                break;
            case PLAY_PAUSE:
                triangle(canvas, 4, 5, 14, 12, 4, 19);
                lines(canvas, 16, 7.5f, 16, 16.5f);
                lines(canvas, 20, 7.5f, 20, 16.5f);
                break;
            case REMOVE:
                lines(canvas, 5, 6.5f, 19, 6.5f);
                lines(canvas, 9, 6.5f, 9, 4, 15, 4, 15, 6.5f);
                lines(canvas, 7, 7, 8, 20, 16, 20, 17, 7);
                lines(canvas, 10.5f, 10, 10.5f, 16.5f);
                lines(canvas, 13.5f, 10, 13.5f, 16.5f);
                break;
        }
        canvas.restore();
    }

    private void lines(Canvas canvas, float... points) {
        path.rewind();
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        canvas.drawPath(path, paint);
    }

    private void triangle(Canvas canvas, float x1, float y1, float x2, float y2, float x3, float y3) {
        path.rewind();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        path.lineTo(x3, y3);
        path.close();
        paint.setStyle(Paint.Style.FILL);
        canvas.drawPath(path, paint);
        paint.setStyle(Paint.Style.STROKE);
    }
}
