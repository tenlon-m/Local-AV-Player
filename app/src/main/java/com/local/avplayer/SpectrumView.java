package com.local.avplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import java.util.Random;

/**
 * 动态频谱：有音频可视化数据时使用真实 FFT，数据不可用时使用平滑的模拟波形，
 * 保证任何机型上都有美观的动态效果。
 */
public class SpectrumView extends View {

    private static final int MAX_BARS = 72;

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint peakPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mirrorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private final float[] level = new float[MAX_BARS];
    private final float[] peak = new float[MAX_BARS];
    private final float[] target = new float[MAX_BARS];

    private int bars = 48;
    private Shader grad;
    private long lastFrame;
    private boolean running = true;
    private boolean playing = true;
    private boolean simulated = true;
    private volatile byte[] pendingFft;
    private volatile float[] pendingBands;
    private final Random random = new Random();

    public SpectrumView(Context context) {
        super(context);
        init();
    }

    public SpectrumView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public SpectrumView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        peakPaint.setColor(0xFFCFE6FF);
    }

    /** 由 Visualizer 回调传入原始 FFT 数据 */
    public void feedFft(byte[] fft) {
        if (fft == null || fft.length < 8) return;
        pendingFft = fft;
    }

    /** 由本地解码分析（AudioFftAnalyzer）传入 64 段频带能量，0..1 */
    public void feedBands(float[] b) {
        if (b == null || b.length < 4) return;
        pendingBands = b;
    }

    public void setSimulated(boolean sim) {
        simulated = sim;
        if (sim) {
            pendingFft = null;
            pendingBands = null;
        }
    }

    public void setPlaying(boolean p) {
        playing = p;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        lastFrame = 0;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float barStep = dp(10f);
        int nb = (int) Math.max(20, Math.min(MAX_BARS, w / Math.max(1f, barStep)));
        if (nb != bars) {
            bars = nb;
            java.util.Arrays.fill(level, 0.006f);
            java.util.Arrays.fill(peak, 0f);
        }
        grad = new LinearGradient(0, h, 0, 0,
                new int[]{0xFF1D4ED8, 0xFF2AC5FF, 0xFF7C6BFF, 0xFFFF7BD6},
                new float[]{0f, 0.42f, 0.75f, 1f}, Shader.TileMode.CLAMP);
        barPaint.setShader(grad);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private void updateTargets(long now) {
        float[] bands = pendingBands;
        if (bands != null) {
            pendingBands = null;
            applyBands(bands);
            simulated = false;
            return;
        }
        byte[] fft = pendingFft;
        if (fft != null) {
            pendingFft = null;
            computeFromFft(fft);
            simulated = false;
            return;
        }
        if (simulated) {
            simulate(now);
            return;
        }
        // 有真实数据源但没有新帧：平滑衰减，等下一帧
        for (int i = 0; i < bars; i++) {
            target[i] *= playing ? 0.86f : 0.6f;
        }
    }

    /** 把 64 段频带映射到当前柱子数量（线性插值） */
    private void applyBands(float[] b) {
        int src = b.length;
        for (int i = 0; i < bars; i++) {
            float pos = i * (src - 1) / (float) Math.max(1, bars - 1);
            int i0 = (int) Math.floor(pos);
            int i1 = Math.min(src - 1, i0 + 1);
            float f = pos - i0;
            float v = b[i0] * (1 - f) + b[i1] * f;
            if (!playing) v *= 0.2f;
            target[i] = Math.max(0.02f, Math.min(1f, v));
        }
    }

    private void simulate(long now) {
        double t = now * 0.001;
        for (int i = 0; i < bars; i++) {
            double base = 0.5 + 0.5 * Math.sin(t * 2.4 + i * 0.42);
            double base2 = 0.5 + 0.5 * Math.sin(t * 1.15 - i * 0.28 + 1.7);
            double beat = Math.pow(0.5 + 0.5 * Math.sin(t * 3.1), 3) * 0.35;
            double noise = random.nextDouble() * 0.14;
            double v = base * 0.40 + base2 * 0.28 + beat + noise;
            v *= 1.0 - 0.42 * (i / (double) Math.max(1, bars));
            v = 0.16 + v * 0.95;
            if (!playing) v *= 0.22;
            target[i] = (float) Math.max(0.03, Math.min(1.0, v));
        }
    }

    private void computeFromFft(byte[] fft) {
        int half = fft.length / 2;
        if (half < 2) return;
        int n = Math.min(half, 512);
        float max = 1f;
        float[] mag = new float[n];
        for (int i = 1; i < n; i++) {
            int re = fft[2 * i];
            int im = fft[2 * i + 1];
            mag[i] = (float) Math.sqrt(re * re + im * im);
            if (mag[i] > max) max = mag[i];
        }
        double logMax = Math.log(n - 1);
        for (int i = 0; i < bars; i++) {
            double f0 = Math.exp(logMax * i / (double) bars);
            double f1 = Math.exp(logMax * (i + 1) / (double) bars);
            int s = Math.max(1, (int) f0);
            int e = Math.max(s + 1, (int) f1);
            if (e > n) e = n;
            float sum = 0f;
            int c = 0;
            for (int k = s; k < e; k++) {
                sum += mag[k];
                c++;
            }
            float v = c > 0 ? sum / c : 0f;
            float norm = (float) (Math.log10(1 + v) / Math.log10(1 + max * 1.2f));
            if (!playing) norm *= 0.20f;
            target[i] = Math.max(0.02f, Math.min(1f, norm));
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 16f : Math.min(50f, now - lastFrame);
        lastFrame = now;

        updateTargets(now);

        float up = Math.min(0.6f, dt / 70f);
        float down = Math.min(0.4f, dt / 190f);
        for (int i = 0; i < bars; i++) {
            float t = target[i];
            if (t > level[i]) {
                level[i] += (t - level[i]) * up;
            } else {
                level[i] += (t - level[i]) * down;
            }
            if (level[i] < 0.006f) level[i] = 0.006f;
            float decay = dt * 0.00095f;
            peak[i] = Math.max(level[i], peak[i] - decay);
        }

        if (grad == null) {
            grad = new LinearGradient(0, h, 0, 0,
                    new int[]{0xFF1D4ED8, 0xFF2AC5FF, 0xFF7C6BFF, 0xFFFF7BD6},
                    new float[]{0f, 0.42f, 0.75f, 1f}, Shader.TileMode.CLAMP);
            barPaint.setShader(grad);
        }

        float baseY = h * 0.94f;
        float maxH = h * 0.86f;
        float step = w / (float) bars;
        float bw = Math.max(dp(2.5f), step * 0.54f);
        float radius = bw * 0.5f;
        mirrorPaint.setShader(null);
        mirrorPaint.setColor(0x22A8D8FF);

        for (int i = 0; i < bars; i++) {
            float x = i * step + (step - bw) / 2f;
            float bh = level[i] * maxH;
            float top = baseY - bh;
            rect.set(x, top, x + bw, baseY);
            canvas.drawRoundRect(rect, radius, radius, barPaint);

            // 倒影
            float mh = bh * 0.30f;
            if (mh > dp(1f)) {
                rect.set(x, baseY + dp(1f), x + bw, baseY + dp(1f) + mh);
                canvas.drawRoundRect(rect, radius, radius, mirrorPaint);
            }

            // 峰值点
            float py = baseY - peak[i] * maxH;
            if (peak[i] > 0.03f) {
                float pr = Math.max(dp(1f), bw * 0.45f);
                rect.set(x + (bw - pr) / 2f, py - pr, x + (bw + pr) / 2f, py + pr);
                canvas.drawRoundRect(rect, pr / 2f, pr / 2f, peakPaint);
            }
        }

        if (running) postInvalidateOnAnimation();
    }
}