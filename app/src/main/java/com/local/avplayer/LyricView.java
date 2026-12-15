package com.local.avplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

/**
 * 歌词视图：当前行居中高亮，上下行按距离渐隐并平滑滚动；
 * 点击某一行可让播放进度跳到该行。没有歌词时显示提示文字。
 */
public class LyricView extends View {

    public interface OnLineSeek {
        void onSeekTo(long ms);
    }

    private final Paint normal = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint current = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Lyrics lyrics = new Lyrics(new long[0], new String[0], "");
    private int curIndex = -1;
    private float smoothIndex = -0.0f;
    private float lineHeight;
    private long position;
    private OnLineSeek seekListener;

    public LyricView(Context context) {
        super(context);
        init();
    }

    public LyricView(Context context, android.util.AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public LyricView(Context context, android.util.AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        float den = getResources().getDisplayMetrics().density;
        lineHeight = 30 * den;
        normal.setTextSize(16 * den);
        normal.setTextAlign(Paint.Align.CENTER);
        normal.setColor(0xFF8FA6C6);
        current.setTextSize(20 * den);
        current.setTextAlign(Paint.Align.CENTER);
        current.setColor(0xFFFFFFFF);
        current.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        hint.setTextSize(15 * den);
        hint.setTextAlign(Paint.Align.CENTER);
        hint.setColor(0xFF5F7595);
        // 触摸事件由上层手势层统一处理，这里不参与点击/焦点，避免遥控焦点框遮挡歌词
        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
    }

    public void setOnLineSeek(OnLineSeek l) {
        seekListener = l;
    }

    public void setLyrics(Lyrics l) {
        lyrics = l == null ? new Lyrics(new long[0], new String[0], "") : l;
        curIndex = -1;
        smoothIndex = -0.5f;
        invalidate();
    }

    public boolean hasLyrics() {
        return !lyrics.isEmpty();
    }

    public void setPosition(long ms) {
        position = ms;
        int idx = lyrics.indexAt(ms);
        if (idx != curIndex) {
            curIndex = idx;
        }
        // 平滑滚动：目标为 curIndex，逐帧逼近
        float target = curIndex < 0 ? -0.5f : curIndex;
        if (Math.abs(smoothIndex - target) > 0.01f) {
            smoothIndex += (target - smoothIndex) * 0.22f;
            invalidate();
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (lyrics.isEmpty()) {
            canvas.drawText(getContext().getString(R.string.lyric_none),
                    w / 2f, h / 2f, hint);
            canvas.drawText(getContext().getString(R.string.lyric_tap_back),
                    w / 2f, h / 2f + lineHeight, hint);
            return;
        }

        float centerY = h / 2f;
        canvas.save();
        canvas.clipRect(0, 0, w, h);

        int n = lyrics.size();
        // 可见范围：以当前滚动位置为中心
        int from = Math.max(0, (int) Math.floor(smoothIndex) - 6);
        int to = Math.min(n - 1, (int) Math.ceil(smoothIndex) + 7);

        for (int i = from; i <= to; i++) {
            float y = centerY + (i - smoothIndex) * lineHeight + lineHeight * 0.35f;
            if (y < -lineHeight || y > h + lineHeight) continue;
            float dist = Math.abs(i - smoothIndex);
            String text = lyrics.lines[i];
            if (i == curIndex) {
                current.setAlpha(255);
                canvas.drawText(text, w / 2f, y, current);
            } else {
                int alpha = (int) (200 - dist * 46);
                if (alpha < 24) alpha = 24;
                normal.setAlpha(alpha);
                canvas.drawText(text, w / 2f, y, normal);
            }
        }
        canvas.restore();
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    /** 点击歌词行：跳到对应时间 */
    public void handleTap(float y) {
        if (lyrics.isEmpty() || seekListener == null) return;
        float centerY = getHeight() / 2f;
        float delta = (y - centerY - lineHeight * 0.35f) / lineHeight;
        int idx = Math.round(smoothIndex + delta);
        if (idx < 0) idx = 0;
        if (idx >= lyrics.size()) idx = lyrics.size() - 1;
        seekListener.onSeekTo(lyrics.times[idx]);
    }
}