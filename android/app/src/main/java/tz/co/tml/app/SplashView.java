package tz.co.tml.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/** Lightweight animated BUJURA welcome screen shown while the app connects. */
public class SplashView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] px = new float[54];
    private final float[] py = new float[54];
    private final float[] speed = new float[54];
    private final float[] radius = new float[54];

    public SplashView(Context context) {
        super(context);
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        Random random = new Random(2606);
        for (int i = 0; i < px.length; i++) {
            px[i] = random.nextFloat();
            py[i] = random.nextFloat();
            speed[i] = 0.000012f + random.nextFloat() * 0.000035f;
            radius[i] = 1.2f + random.nextFloat() * 2.8f;
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        long time = SystemClock.uptimeMillis();
        float cx = w * 0.5f;
        float cy = h * 0.43f;

        canvas.drawColor(Color.rgb(4, 5, 10));
        paint.setShader(new RadialGradient(cx, cy, Math.max(w, h) * 0.72f,
                new int[]{Color.rgb(55, 37, 13), Color.rgb(15, 13, 12), Color.BLACK},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        paint.setShader(null);

        // Floating golden particles.
        for (int i = 0; i < px.length; i++) {
            float y = (py[i] * h - (time * speed[i] * h)) % h;
            if (y < 0) y += h;
            float x = px[i] * w + (float)Math.sin(time * 0.0007 + i) * 8f;
            int alpha = 90 + (int)(100 * (0.5 + 0.5 * Math.sin(time * 0.002 + i)));
            paint.setColor(Color.argb(alpha, 255, 205, 105));
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(x, y, radius[i], paint);
        }

        // Flower-like fireworks, kept soft behind the logo.
        drawFlower(canvas, w * 0.18f, h * 0.27f, 22f, time * 0.0007f, time);
        drawFlower(canvas, w * 0.82f, h * 0.30f, 28f, -time * 0.0005f, time + 900);
        drawFlower(canvas, w * 0.72f, h * 0.62f, 16f, time * 0.0008f, time + 1700);

        float pulse = 1f + 0.025f * (float)Math.sin(time * 0.003);
        canvas.save();
        canvas.scale(pulse, pulse, cx, cy);

        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD));
        paint.setShadowLayer(24f, 0, 0, Color.rgb(231, 174, 61));
        paint.setTextSize(Math.min(w * 0.105f, 48f));
        paint.setColor(Color.rgb(255, 218, 139));
        canvas.drawText("BUJURA", cx, cy, paint);
        paint.setTextSize(Math.min(w * 0.052f, 25f));
        paint.setColor(Color.WHITE);
        paint.setShadowLayer(12f, 0, 0, Color.rgb(207, 145, 35));
        canvas.drawText("STREAM+", cx, cy + 38f, paint);
        paint.clearShadowLayer();
        canvas.restore();

        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        paint.setTextSize(Math.min(w * 0.043f, 18f));
        paint.setColor(Color.WHITE);
        canvas.drawText("WELCOME BUJURA STREAM+", cx, h * 0.68f, paint);
        paint.setTextSize(Math.min(w * 0.034f, 14f));
        paint.setColor(Color.rgb(231, 190, 111));
        canvas.drawText("THE HOME OF ENTERTAINMENT", cx, h * 0.725f, paint);

        // Gold loading line.
        float lineW = w * 0.48f;
        float left = cx - lineW / 2f;
        float progress = (time % 1500L) / 1500f;
        paint.setColor(Color.argb(70, 255, 211, 125));
        paint.setStrokeWidth(3f);
        canvas.drawLine(left, h * 0.80f, left + lineW, h * 0.80f, paint);
        paint.setColor(Color.rgb(255, 205, 99));
        canvas.drawLine(left + lineW * Math.max(0f, progress - 0.22f), h * 0.80f,
                left + lineW * progress, h * 0.80f, paint);
        paint.setTextSize(12f);
        paint.setColor(Color.LTGRAY);
        canvas.drawText("CONNECTING...", cx, h * 0.845f, paint);
        postInvalidateDelayed(32);
    }

    private void drawFlower(Canvas canvas, float x, float y, float size, float rotation, long time) {
        float pulse = 0.72f + 0.28f * (float)Math.sin(time * 0.002);
        canvas.save();
        canvas.translate(x, y);
        canvas.rotate(rotation * 57.2958f);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(45, 255, 190, 80));
        for (int i = 0; i < 8; i++) {
            canvas.save();
            canvas.rotate(i * 45f);
            canvas.drawOval(-size * 0.20f, -size * pulse, size * 0.20f, -size * 0.18f, paint);
            canvas.restore();
        }
        paint.setColor(Color.argb(115, 255, 220, 145));
        canvas.drawCircle(0, 0, size * 0.12f, paint);
        canvas.restore();
    }
}
