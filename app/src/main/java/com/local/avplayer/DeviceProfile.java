package com.local.avplayer;

import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.view.WindowManager;

/**
 * 终端类型识别。界面排版本身只跟屏幕方向走（竖屏一行一栏、横屏左右两栏），
 * 这里识别出的类型只用来微调交互：遥控为主的电视/车机延长控制栏停留时间、
 * 对话框里告诉用户当前被识别成什么设备，避免"以为是平板/手机"的困惑。
 */
final class DeviceProfile {

    static final int TV = 0;
    static final int CAR = 1;
    static final int TABLET = 2;
    static final int PHONE = 3;

    private DeviceProfile() {
    }

    static int type(Context c) {
        PackageManager pm = c.getPackageManager();
        try {
            UiModeManager um = (UiModeManager) c.getSystemService(Context.UI_MODE_SERVICE);
            if (um != null) {
                int m = um.getCurrentModeType();
                if (m == Configuration.UI_MODE_TYPE_TELEVISION
                        || m == Configuration.UI_MODE_TYPE_APPLIANCE) {
                    return TV;
                }
                if (m == Configuration.UI_MODE_TYPE_CAR) {
                    return CAR;
                }
            }
        } catch (Throwable ignored) {
        }
        if (pm != null) {
            if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                    || pm.hasSystemFeature("android.hardware.type.television")) {
                return TV;
            }
            if (pm.hasSystemFeature("android.hardware.type.automotive")) {
                return CAR;
            }
        }
        int sw = c.getResources().getConfiguration().smallestScreenWidthDp;
        boolean touch = pm == null || pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
        if (sw >= 600 || !touch) {
            return TABLET;
        }
        return PHONE;
    }

    static String name(Context c) {
        switch (type(c)) {
            case TV:
                return "电视/电视盒子";
            case CAR:
                return "车机";
            case TABLET:
                return "平板/大屏";
            default:
                return "手机";
        }
    }

    /** 是否以遥控/方向盘按键为主（无触摸屏时按遥控处理） */
    static boolean remoteFirst(Context c) {
        int t = type(c);
        if (t == TV || t == CAR) {
            return true;
        }
        PackageManager pm = c.getPackageManager();
        return pm != null && !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
    }

    /** 控制栏自动隐藏延时：遥控设备给足操作时间 */
    static long hideDelay(Context c) {
        return remoteFirst(c) ? 12000L : 4500L;
    }

    /** 一行描述：设备 · 方向 · 当前分辨率 · 操作方式 */
    static String describe(Context c) {
        String dir = "竖屏";
        int w = 0;
        int h = 0;
        try {
            Configuration cf = c.getResources().getConfiguration();
            boolean land = cf.orientation == Configuration.ORIENTATION_LANDSCAPE;
            dir = land ? "横屏" : "竖屏";
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                DisplayMetrics dm = new DisplayMetrics();
                wm.getDefaultDisplay().getRealMetrics(dm);
                // 按当前方向输出：横屏 宽×高，竖屏 宽×高（取小值为宽）
                w = land ? Math.max(dm.widthPixels, dm.heightPixels) : Math.min(dm.widthPixels, dm.heightPixels);
                h = land ? Math.min(dm.widthPixels, dm.heightPixels) : Math.max(dm.widthPixels, dm.heightPixels);
            }
        } catch (Throwable ignored) {
        }
        StringBuilder sb = new StringBuilder();
        sb.append(name(c)).append(" · ").append(dir);
        if (w > 0) {
            sb.append(" · ").append(w).append("×").append(h);
        }
        sb.append(" · ").append(remoteFirst(c) ? "遥控/按键" : "触摸");
        return sb.toString();
    }
}