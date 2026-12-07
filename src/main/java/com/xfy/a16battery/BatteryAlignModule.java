package com.xfy.a16battery;

import android.content.res.Resources;
import android.view.View;

import java.lang.reflect.Constructor;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Nudges the battery cluster in the status bar so it lines up with the signal / Wi-Fi icons.
 *
 * The percentage text sits a few pixels lower than the icon row because it is laid out from a
 * text bounding box. Translating the whole BatteryMeterView is enough and leaves the layout alone.
 *
 * The offset is read from a system property so it can be tuned without rebuilding:
 *   setprop persist.xfy.battery_dy <dp>   (positive moves the battery up)
 * followed by a SystemUI restart.
 */
public class BatteryAlignModule extends XposedModule {

    private static final String TAG = "A16BatteryAlign";
    private static final String TARGET = "com.android.systemui.battery.BatteryMeterView";
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String PROP = "persist.xfy.battery_dy";
    private static final float DEFAULT_DP = 1.7f;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        log(4, TAG, "module loaded in process " + param.getProcessName()
                + " (systemServer=" + param.isSystemServer() + ")");
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        log(4, TAG, "package loaded: " + param.getPackageName());
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        log(4, TAG, "package ready: " + param.getPackageName());
        if (!SYSTEM_UI.equals(param.getPackageName())) {
            return;
        }
        ClassLoader cl = param.getClassLoader();
        try {
            Class<?> cls = Class.forName(TARGET, false, cl);
            int hooked = 0;
            for (final Constructor<?> ctor : cls.getDeclaredConstructors()) {
                try {
                    hook(ctor).intercept(chain -> {
                        Object result = chain.proceed();
                        Object self = chain.getThisObject();
                        if (self instanceof View) {
                            final View view = (View) self;
                            // attach after inflation so the parent layout is ready
                            view.post(() -> applyOffset(view));
                        }
                        return result;
                    });
                    hooked++;
                } catch (Throwable ignored) {
                    // a constructor we cannot hook is not fatal, others may work
                }
            }
            log(4, TAG, "hooked " + hooked + " constructor(s) of " + TARGET);
        } catch (Throwable t) {
            log(6, TAG, "failed to hook " + TARGET, t);
        }
    }

    private void applyOffset(View view) {
        try {
            float dp = readOffsetDp();
            Resources res = view.getResources();
            float px = dp * res.getDisplayMetrics().density;
            view.setTranslationY(-px);
            log(4, TAG, "battery offset " + dp + "dp (" + px + "px)");
        } catch (Throwable t) {
            log(6, TAG, "applyOffset failed", t);
        }
    }

    private float readOffsetDp() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object value = sp.getMethod("get", String.class, String.class)
                    .invoke(null, PROP, String.valueOf(DEFAULT_DP));
            if (value instanceof String) {
                String raw = ((String) value).trim();
                if (!raw.isEmpty()) {
                    return Float.parseFloat(raw);
                }
            }
        } catch (Throwable ignored) {
            // fall through to the default
        }
        return DEFAULT_DP;
    }
}
