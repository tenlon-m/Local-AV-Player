package com.local.avplayer;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 真正的音频频谱分析（不依赖 Visualizer / RECORD_AUDIO）。
 *
 * 原理：用 MediaExtractor + MediaCodec 把正在播放的音频文件解码成 PCM，
 * 按当前播放进度对齐，取 1024 点做 FFT，换算成 64 段对数频带交给 SpectrumView。
 *
 * 用途：部分定制系统（鸿蒙的安卓兼容层、部分车机/电视固件）没有实现
 * android.media.audiofx.Visualizer，此时退回本类，频谱仍然跟随音乐跳动。
 */
public final class AudioFftAnalyzer {

    private static final String TAG = "AudioFft";

    private static final int FFT_N = 1024;       // FFT 点数
    private static final int HOP = FFT_N / 2;    // 帧移
    private static final int BANDS = 64;         // 输出频带数
    private static final float FMIN = 45f;
    private static final float FMAX = 15000f;

    public interface Callback {
        /** 当前播放进度（毫秒） */
        long positionMs();

        /** 是否正在播放 */
        boolean isPlaying();

        /** 分析出的一帧频带，0..1 */
        void onBands(float[] bands);
    }

    private final Callback cb;
    private final float[] window = new float[FFT_N];
    private final float[] re = new float[FFT_N];
    private final float[] im = new float[FFT_N];
    private final int[] rev = new int[FFT_N];
    private final float[] bands = new float[BANDS];
    private final float[] smooth = new float[BANDS];

    private volatile boolean running;
    private Thread worker;

    public AudioFftAnalyzer(Callback cb) {
        this.cb = cb;
        for (int i = 0; i < FFT_N; i++) {
            // Hann 窗
            window[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (FFT_N - 1)));
        }
        int bits = Integer.numberOfTrailingZeros(FFT_N);
        for (int i = 0; i < FFT_N; i++) {
            rev[i] = Integer.reverse(i) >>> (32 - bits);
        }
    }

    public boolean isRunning() {
        return running && worker != null && worker.isAlive();
    }

    public void start(final String path) {
        stop();
        if (path == null) return;
        if (!new File(path).isFile()) return;
        running = true;
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    loop(path);
                } catch (Throwable t) {
                    Log.w(TAG, "analyzer stopped", t);
                }
            }
        }, "audio-fft");
        worker.setDaemon(true);
        worker.start();
    }

    public void stop() {
        running = false;
        Thread t = worker;
        worker = null;
        if (t != null) {
            try {
                t.join(500);
            } catch (InterruptedException ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ 解码主循环

    private void loop(String path) throws Exception {
        MediaExtractor ex = null;
        MediaCodec codec = null;
        try {
            ex = new MediaExtractor();
            ex.setDataSource(path);
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (fmt == null) return;
            ex.selectTrack(track);

            int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int ch = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            if (rate <= 0) rate = 44100;
            if (ch <= 0) ch = 2;
            int pcmEncoding = fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    ? fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2; // 2 = 16bit
            boolean isFloat = pcmEncoding == 4;                          // 4 = float

            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            float[] fifo = new float[FFT_N * 24];  // 待拼帧的样本（约 0.55 秒）
            int fifoLen = 0;
            long lastPos = cb.positionMs();
            boolean inputDone = false;
            boolean outputDone = false;
            // fifo[0] 对应的绝对样本序号（用于和播放进度对齐）
            long fifoStartSample = cb.positionMs() * rate / 1000L;

            while (running && !outputDone) {
                long pos = Math.max(0, cb.positionMs());
                if (!cb.isPlaying()) {
                    lastPos = pos;
                    sleep(80);
                    continue;
                }
                // 进度跳变（拖动/切歌）→ 重新定位
                if (Math.abs(pos - lastPos) > 1200) {
                    lastPos = pos;
                    ex.seekTo(pos * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    try {
                        codec.flush();
                    } catch (Throwable ignored) {
                    }
                    fifoLen = 0;
                    fifoStartSample = pos * rate / 1000L;
                    inputDone = false;
                    continue;
                }
                lastPos = pos;

                long bufEndMs = (fifoStartSample + fifoLen) * 1000L / rate;
                boolean didWork = false;

                // 只有缓冲没有领先太多时才继续解码（跟住播放进度，不会把整首歌一次解完）
                if (!outputDone && bufEndMs < pos + 320) {
                    didWork = true;
                    // 取输出
                    int outIndex = codec.dequeueOutputBuffer(info, 0);
                    if (outIndex >= 0) {
                        if (info.size > 0) {
                            ByteBuffer buf = codec.getOutputBuffer(outIndex);
                            if (buf != null) {
                                buf.position(info.offset);
                                buf.limit(info.offset + info.size);
                                fifoLen = appendPcm(buf, fifo, fifoLen, ch, isFloat);
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                    } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat of = codec.getOutputFormat();
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            int r2 = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                            if (r2 > 0) rate = r2;
                        }
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            int c2 = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                            if (c2 > 0) ch = c2;
                        }
                    }

                    // 喂输入
                    if (!inputDone) {
                        int inIndex = codec.dequeueInputBuffer(0);
                        if (inIndex >= 0) {
                            ByteBuffer ib = codec.getInputBuffer(inIndex);
                            int sz = ib == null ? -1 : ex.readSampleData(ib, 0);
                            if (sz < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                codec.queueInputBuffer(inIndex, 0, sz, ex.getSampleTime(), 0);
                                ex.advance();
                            }
                        }
                    }
                }

                // 按播放进度对齐出帧：太旧的直接丢掉，太新的等一等
                boolean emitted = false;
                while (fifoLen >= FFT_N && !emitted) {
                    long frameMs = fifoStartSample * 1000L / rate;
                    if (frameMs < pos - 500) {
                        System.arraycopy(fifo, HOP, fifo, 0, fifoLen - HOP);
                        fifoLen -= HOP;
                        fifoStartSample += HOP;
                        didWork = true;
                        continue;
                    }
                    if (frameMs > pos + 300) break;
                    computeAndEmit(fifo, rate);
                    System.arraycopy(fifo, HOP, fifo, 0, fifoLen - HOP);
                    fifoLen -= HOP;
                    fifoStartSample += HOP;
                    emitted = true;
                    didWork = true;
                }

                if (!didWork) sleep(20);
            }
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
            if (ex != null) {
                try {
                    ex.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 把 PCM 追加进 fifo（下混成单声道），返回新的长度 */
    private int appendPcm(ByteBuffer buf, float[] fifo, int fifoLen, int ch, boolean isFloat) {
        int frameSize = (isFloat ? 4 : 2) * ch;
        if (frameSize <= 0) return fifoLen;
        int frames = (buf.limit() - buf.position()) / frameSize;
        if (isFloat) {
            buf.order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < frames; i++) {
                float sum = 0f;
                for (int c = 0; c < ch; c++) sum += buf.getFloat();
                if (fifoLen < fifo.length) fifo[fifoLen++] = sum / ch;
            }
        } else {
            buf.order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < frames; i++) {
                float sum = 0f;
                for (int c = 0; c < ch; c++) sum += buf.getShort() / 32768f;
                if (fifoLen < fifo.length) fifo[fifoLen++] = sum / ch;
            }
        }
        return fifoLen;
    }

    private void computeAndEmit(float[] fifo, int rate) {
        for (int i = 0; i < FFT_N; i++) {
            re[rev[i]] = fifo[i] * window[i];
            im[rev[i]] = 0f;
        }
        fft(re, im);

        // 频带能量（对数分布）
        float nyquist = rate * 0.5f;
        float maxMag = 1e-6f;
        int half = FFT_N / 2;
        double logMin = Math.log(FMIN);
        double logMax = Math.log(Math.min(FMAX, nyquist * 0.95f));
        for (int b = 0; b < BANDS; b++) {
            double f0 = Math.exp(logMin + (logMax - logMin) * b / BANDS);
            double f1 = Math.exp(logMin + (logMax - logMin) * (b + 1) / BANDS);
            int k0 = Math.max(1, (int) (f0 * FFT_N / rate));
            int k1 = Math.max(k0 + 1, (int) (f1 * FFT_N / rate));
            if (k1 > half) k1 = half;
            float sum = 0f;
            int c = 0;
            for (int k = k0; k < k1; k++) {
                sum += (float) Math.sqrt(re[k] * re[k] + im[k] * im[k]);
                c++;
            }
            float v = c > 0 ? sum / c : 0f;
            if (v > maxMag) maxMag = v;
            bands[b] = v;
        }
        float denom = (float) Math.log10(1f + maxMag * 1.15f);
        for (int b = 0; b < BANDS; b++) {
            float norm = (float) (Math.log10(1f + bands[b]) / denom);
            // 低频略微抬升，视觉上更饱满
            norm *= 1.06f - 0.18f * (b / (float) BANDS);
            if (norm < 0f) norm = 0f;
            if (norm > 1f) norm = 1f;
            // 时间平滑：上升快、回落慢
            smooth[b] = norm > smooth[b] ? smooth[b] + (norm - smooth[b]) * 0.55f
                    : smooth[b] * 0.82f + norm * 0.18f;
        }
        float[] out = new float[BANDS];
        System.arraycopy(smooth, 0, out, 0, BANDS);
        cb.onBands(out);
    }

    /** 原地 radix-2 FFT */
    private void fft(float[] r, float[] im) {
        int n = FFT_N;
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            float wRe = (float) Math.cos(ang);
            float wIm = (float) Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                float curRe = 1f, curIm = 0f;
                for (int j = 0; j < len / 2; j++) {
                    int a = i + j;
                    int b = i + j + len / 2;
                    float uRe = r[a], uIm = im[a];
                    float vRe = r[b] * curRe - im[b] * curIm;
                    float vIm = r[b] * curIm + im[b] * curRe;
                    r[a] = uRe + vRe;
                    im[a] = uIm + vIm;
                    r[b] = uRe - vRe;
                    im[b] = uIm - vIm;
                    float nRe = curRe * wRe - curIm * wIm;
                    curIm = curRe * wIm + curIm * wRe;
                    curRe = nRe;
                }
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}