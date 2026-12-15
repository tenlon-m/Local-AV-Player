package com.local.avplayer;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * 全屏手势层：
 * 屏幕中间左右滑动 -> 调整进度；
 * 左侧纵向滑动 -> 亮度；右侧纵向滑动 -> 音量；
 * 按住不动 -> 2 倍速临时播放；轻点 -> 显示/隐藏控制栏。
 */
public class GestureLayer extends View {

    public interface Listener {
        void onSeekBegin();

        void onSeekDelta(float ratio);

        void onSeekEnd();

        void onBrightnessDelta(float delta);

        void onVolumeDelta(float delta);

        void onHoldBegin();

        void onHoldEnd();

        void onTap(float x, float y);

        void onLongPressEmpty();
    }

    private static final int MODE_NONE = 0;
    private static final int MODE_SEEK = 1;
    private static final int MODE_BRIGHT = 2;
    private static final int MODE_VOLUME = 3;

    private Listener listener;
    private final int touchSlop;

    private float downX;
    private float downY;
    private float lastX;
    private float lastY;
    private long downTime;
    private int mode = MODE_NONE;
    private boolean moved;
    private boolean holdFired;

    private final Runnable holdRunnable = new Runnable() {
        @Override
        public void run() {
            if (mode != MODE_NONE || moved) return;
            holdFired = true;
            if (listener != null) listener.onHoldBegin();
        }
    };

    public GestureLayer(Context context) {
        super(context);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClickable(true);
    }

    public GestureLayer(Context context, AttributeSet attrs) {
        super(context, attrs);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClickable(true);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int w = Math.max(1, getWidth());
        int h = Math.max(1, getHeight());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                downTime = System.currentTimeMillis();
                mode = MODE_NONE;
                moved = false;
                holdFired = false;
                removeCallbacks(holdRunnable);
                postDelayed(holdRunnable, 420);
                return true;

            case MotionEvent.ACTION_MOVE: {
                float x = e.getX();
                float y = e.getY();
                if (holdFired) {
                    lastX = x;
                    lastY = y;
                    return true;
                }
                float totalX = x - downX;
                float totalY = y - downY;
                if (!moved && (Math.abs(totalX) > touchSlop || Math.abs(totalY) > touchSlop)) {
                    moved = true;
                    removeCallbacks(holdRunnable);
                    if (Math.abs(totalX) >= Math.abs(totalY)) {
                        float frac = downX / (float) w;
                        if (frac > 0.20f && frac < 0.80f) {
                            mode = MODE_SEEK;
                            if (listener != null) listener.onSeekBegin();
                        } else {
                            mode = MODE_NONE;
                            moved = false;
                            downX = x;
                            downY = y;
                        }
                    } else {
                        mode = downX < w / 2f ? MODE_BRIGHT : MODE_VOLUME;
                    }
                    lastX = x;
                    lastY = y;
                    return true;
                }
                if (mode != MODE_NONE) {
                    float dx = x - lastX;
                    float dy = y - lastY;
                    lastX = x;
                    lastY = y;
                    if (listener != null) {
                        if (mode == MODE_SEEK) {
                            listener.onSeekDelta(dx / (float) w * 1.45f);
                        } else if (mode == MODE_BRIGHT) {
                            listener.onBrightnessDelta(-dy / (float) h * 1.35f);
                        } else {
                            listener.onVolumeDelta(-dy / (float) h * 1.35f);
                        }
                    }
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                removeCallbacks(holdRunnable);
                boolean wasHold = holdFired;
                int m = mode;
                long dt = System.currentTimeMillis() - downTime;
                float moveDist = Math.abs(e.getX() - downX) + Math.abs(e.getY() - downY);
                mode = MODE_NONE;
                if (wasHold) {
                    holdFired = false;
                    if (listener != null) listener.onHoldEnd();
                }
                if (m == MODE_SEEK && listener != null) listener.onSeekEnd();
                if (!wasHold && !moved && moveDist < touchSlop * 2 && dt < 320 && listener != null) {
                    listener.onTap(e.getX(), e.getY());
                }
                if (!wasHold && moved && moveDist >= touchSlop * 2 && m == MODE_NONE
                        && listener != null) {
                    listener.onLongPressEmpty();
                }
                return true;
            }

            default:
                return super.onTouchEvent(e);
        }
    }
}