package com.local.avplayer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

/**
 * 播放页的"唱片"：有封面时圆形封面缓慢旋转；无封面时绘制一张黑胶唱片缓慢旋转。
 * 两种情况下都带中心孔与光泽，播放时转、暂停时停。
 */
public class CoverView extends View {

    private Bitmap cover;
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint discPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint holePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint notePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path discPath = new Path();
    private final RectF oval = new RectF();
    private final RectF dst = new RectF();

    private Shader discShader;
    private Shader labelShader;
    private Shader shineShader;
    private float cacheSize;

    /** 旋转角度，约 40 秒一圈 */
    private float angle;
    private boolean spinning = true;
    private boolean running;
    private long lastFrame;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            long now = SystemClock.uptimeMillis();
            long dt = lastFrame == 0 ? 16L : now - lastFrame;
            lastFrame = now;
            if (spinning) {
                angle += dt * 0.0092f;
                if (angle >= 360f) angle -= 360f;
                invalidate();
            }
            postOnAnimation(this);
        }
    };

    public CoverView(Context context) {
        super(context);
        init();
    }

    public CoverView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public CoverView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        ringPaint.setStyle(Paint.Style.STROKE);
        notePaint.setStyle(Paint.Style.FILL);
        linePaint.setStyle(Paint.Style.STROKE);
        shinePaint.setStyle(Paint.Style.FILL);
        setLayerType(View.LAYER_TYPE_HARDWARE, null);
    }

    public void setCover(Bitmap bmp) {
        if (cover == bmp) return;
        cover = bmp;
        angle = 0f;
        invalidate();
    }

    public void setSpinning(boolean spin) {
        spinning = spin;
        lastFrame = 0;
        if (spin) postOnAnimation(ticker);
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        lastFrame = 0;
        postOnAnimation(ticker);
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        removeCallbacks(ticker);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cacheSize = Math.min(w, h);
        rebuildShaders();
    }

    private void rebuildShaders() {
        float s = Math.max(cacheSize, 1f);
        discShader = new LinearGradient(0, 0, s * 0.35f, s,
                new int[]{0xFF1B1B20, 0xFF0C0C0F, 0xFF050506}, null, Shader.TileMode.CLAMP);
        labelShader = new LinearGradient(0, 0, s * 0.4f, s * 0.4f,
                new int[]{0xFF3B7BFF, 0xFF8A5BFF, 0xFF4A3BD6}, null, Shader.TileMode.CLAMP);
        shineShader = new RadialGradient(s * 0.28f, s * 0.22f, s * 0.72f,
                new int[]{0x2EFFFFFF, 0x0AFFFFFF, 0x00000000}, null, Shader.TileMode.CLAMP);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (discShader == null) rebuildShaders();
        float cx = w / 2f;
        float cy = h / 2f;
        float r = Math.min(w, h) / 2f - dp(2f);
        if (r <= 1f) return;

        boolean hasCover = cover != null && !cover.isRecycled();

        // 外圈底座
        ringPaint.setStrokeWidth(dp(2f));
        ringPaint.setShader(null);
        ringPaint.setColor(0xFF22314C);
        canvas.drawCircle(cx, cy, r, ringPaint);

        float inner = r - dp(4.5f);
        discPath.reset();
        discPath.addCircle(cx, cy, inner, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(discPath);

        // 旋转的部分
        canvas.save();
        canvas.rotate(angle, cx, cy);
        if (hasCover) {
            drawCoverBitmap(canvas, cx, cy, inner);
        } else {
            drawVinyl(canvas, cx, cy, inner);
        }
        canvas.restore();

        // 固定光泽（不随旋转）
        shinePaint.setShader(shineShader);
        canvas.drawCircle(cx, cy, inner, shinePaint);
        shinePaint.setShader(null);
        canvas.restore();

        // 边缘描边
        ringPaint.setStrokeWidth(dp(1.2f));
        ringPaint.setColor(0x33FFFFFF);
        canvas.drawCircle(cx, cy, inner, ringPaint);

        // 中心孔（唱片轴孔），不随旋转
        holePaint.setColor(0xFF05060A);
        canvas.drawCircle(cx, cy, Math.max(dp(2.4f), inner * 0.055f), holePaint);
        holePaint.setStyle(Paint.Style.STROKE);
        holePaint.setStrokeWidth(dp(1f));
        holePaint.setColor(0x66FFFFFF);
        canvas.drawCircle(cx, cy, Math.max(dp(2.4f), inner * 0.055f), holePaint);
        holePaint.setStyle(Paint.Style.FILL);
    }

    /** 圆形封面：像唱片贴纸一样随转 */
    private void drawCoverBitmap(Canvas canvas, float cx, float cy, float inner) {
        float bw = cover.getWidth();
        float bh = cover.getHeight();
        if (bw <= 0 || bh <= 0) return;
        float scale = Math.max(inner * 2f / bw, inner * 2f / bh);
        float dw = bw * scale;
        float dh = bh * scale;
        dst.set(cx - dw / 2f, cy - dh / 2f, cx + dw / 2f, cy + dh / 2f);
        canvas.drawBitmap(cover, null, dst, bmpPaint);
        // 胶片感的暗角
        ringPaint.setShader(null);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dp(10f));
        ringPaint.setColor(0x33000000);
        canvas.drawCircle(cx, cy, inner - dp(5f), ringPaint);
    }

    /** 无封面时：黑胶盘 + 细纹 + 彩色中心标签 + 音符 */
    private void drawVinyl(Canvas canvas, float cx, float cy, float inner) {
        discPaint.setShader(discShader);
        discPaint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy, inner, discPaint);
        discPaint.setShader(null);

        // 唱片纹理：一圈圈细纹
        linePaint.setShader(null);
        linePaint.setStrokeWidth(dp(0.8f));
        for (int i = 0; i < 20; i++) {
            float t = i / 20f;
            linePaint.setColor(t < 0.5f ? 0x12FFFFFF : 0x0CFFFFFF);
            canvas.drawCircle(cx, cy, inner * (0.34f + 0.63f * t), linePaint);
        }
        // 一道更亮的刻痕，让旋转肉眼可见
        linePaint.setStrokeWidth(dp(1.2f));
        linePaint.setColor(0x22FFFFFF);
        canvas.drawArc(ovalOf(cx, cy, inner * 0.72f), -20f, 40f, false, linePaint);

        // 中心标签
        float labelR = inner * 0.33f;
        labelPaint.setShader(labelShader);
        labelPaint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy, labelR, labelPaint);
        labelPaint.setShader(null);

        ringPaint.setShader(null);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dp(1f));
        ringPaint.setColor(0x40FFFFFF);
        canvas.drawCircle(cx, cy, labelR, ringPaint);

        drawNote(canvas, cx, cy, labelR * 1.5f);
    }

    private RectF ovalOf(float cx, float cy, float r) {
        oval.set(cx - r, cy - r, cx + r, cy + r);
        return oval;
    }

    private void drawNote(Canvas c, float cx, float cy, float r) {
        float s = r * 0.46f;
        notePaint.setColor(0xF2FFFFFF);

        // 两个符头
        oval.set(cx - s * 0.62f, cy + s * 0.18f, cx - s * 0.14f, cy + s * 0.50f);
        c.drawOval(oval, notePaint);
        oval.set(cx + s * 0.26f, cy + s * 0.30f, cx + s * 0.74f, cy + s * 0.62f);
        c.drawOval(oval, notePaint);

        // 两根符杆
        c.drawRoundRect(cx - s * 0.26f, cy - s * 0.60f, cx - s * 0.14f, cy + s * 0.36f,
                dp(2f), dp(2f), notePaint);
        c.drawRoundRect(cx + s * 0.62f, cy - s * 0.48f, cx + s * 0.74f, cy + s * 0.48f,
                dp(2f), dp(2f), notePaint);

        // 横梁
        c.drawRoundRect(cx - s * 0.26f, cy - s * 0.62f, cx + s * 0.74f, cy - s * 0.42f,
                dp(2f), dp(2f), notePaint);
    }
}