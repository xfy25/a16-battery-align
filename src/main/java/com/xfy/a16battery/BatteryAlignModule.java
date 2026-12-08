package com.xfy.a16battery;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Nudges the battery cluster in the status bar so it lines up with the signal / Wi-Fi icons.
 *
 * Only the charging state needs it: with the charging bolt present the cluster sits a couple of
 * pixels lower than the icon row. Two independent offsets are read from system properties so they
 * can be tuned without rebuilding:
 *
 *   setprop persist.xfy.battery_dy_charging <dp>   applied while charging (positive = move up)
 *   setprop persist.xfy.battery_dy <dp>            applied otherwise, default 0 (no change)
 *
 * Restart SystemUI after changing either value.
 *
 * The charging state comes from ACTION_BATTERY_CHANGED rather than a ROM-internal method, so the
 * module keeps working if the view's update methods get renamed.
 */
public class BatteryAlignModule extends XposedModule {

    private static final String TAG = "A16BatteryAlign";
    private static final String TARGET = "com.android.systemui.battery.BatteryMeterView";
    private static final String SYSTEM_UI = "com.android.systemui";

    private static final String PROP_CHARGING = "persist.xfy.battery_dy_charging";
    private static final String PROP_NORMAL = "persist.xfy.battery_dy";
    private static final String PROP_HIDE_NONDATA_SIM = "persist.xfy.hide_nondata_sim";
    /** <StatusIconContainer> horizontal spacing in dp; 0 keeps the ROM default */
    private static final String PROP_ICON_SPACING = "persist.xfy.icon_spacing_dp";
    /** non-zero restores the stock "hide overflowing icons behind a dot" behaviour */
    private static final String PROP_RESTRICT_ICONS = "persist.xfy.restrict_status_icons";
    /** extra gap between the Wi-Fi icon and the mobile signal icon, in dp */
    private static final String PROP_WIFI_MOBILE_GAP = "persist.xfy.wifi_mobile_gap_dp";
    /** debug: log the children of StatusIconContainer */
    private static final String PROP_DUMP_CHILDREN = "persist.xfy.dump_children";

    private static final float DEFAULT_CHARGING_DP = 1.7f;
    private static final float DEFAULT_NORMAL_DP = 0.0f;

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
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
                            view.post(() -> watchBattery(view));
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

        hookMobileVisibility(cl);
        hookStatusIconContainer(cl);
    }

    /**
     * StatusIconContainer decides whether the right-hand icons are allowed to be hidden behind an
     * overflow dot. mShouldRestrictIcons comes from a layout attribute, so it can only be changed
     * here; mIconSpacing normally comes from status_bar_system_icon_spacing, which is now driven by
     * a property so the spacing can be tuned without rebuilding anything.
     */
    private void hookStatusIconContainer(ClassLoader cl) {
        final String cls = "com.android.systemui.statusbar.phone.StatusIconContainer";
        try {
            Class<?> c = Class.forName(cls, false, cl);
            int hooked = 0;
            for (Method m : c.getDeclaredMethods()) {
                String name = m.getName();
                // onFinishInflate only fires on the root view of an inflated layout, and this view
                // is a child inside system_icons.xml, so onLayout is the reliable anchor.
                if (!"onLayout".equals(name)
                        && !"onFinishInflate".equals(name)
                        && !name.startsWith("reloadDimens")) {
                    continue;
                }
                hook(m).intercept(chain -> {
                    Object result = chain.proceed();
                    Object self = chain.getThisObject();
                    applyIconContainer(self);
                    return result;
                });
                hooked++;
            }
            log(4, TAG, "hooked " + hooked + " method(s) of " + cls);
        } catch (Throwable t) {
            log(6, TAG, "failed to hook " + cls, t);
        }
    }

    private void applyIconContainer(Object self) {
        try {
            Class<?> c = self.getClass();
            View container = (View) self;
            float density = container.getResources().getDisplayMetrics().density;

            boolean restrict = readDp(PROP_RESTRICT_ICONS, 0f) > 0f;
            java.lang.reflect.Field fRestrict = c.getDeclaredField("mShouldRestrictIcons");
            if (fRestrict.getBoolean(self) != restrict) {
                fRestrict.setBoolean(self, restrict);
                container.requestLayout();
            }

            float spacingDp = readDp(PROP_ICON_SPACING, 0f);
            int spacingPx = Math.round(spacingDp * density);
            java.lang.reflect.Field fSpacing = c.getDeclaredField("mIconSpacing");
            if (fSpacing.getInt(self) != spacingPx) {
                fSpacing.setInt(self, spacingPx);
                container.requestLayout();
            }

            boolean dump = readDp(PROP_DUMP_CHILDREN, 0f) > 0f;
            applyWifiMobileGap(container, Math.round(readDp(PROP_WIFI_MOBILE_GAP, 0f) * density), dump);
        } catch (Throwable t) {
            log(6, TAG, "applyIconContainer failed", t);
        }
    }

    /**
     * Adds horizontal space between the Wi-Fi icon and the mobile signal icon only, leaving every
     * other gap at the ROM default.
     *
     * Children of StatusIconContainer, as dumped from this ROM: the Wi-Fi icon is a
     * SingleBindableStatusBarIconView and the mobile signal is a ModernStatusBarMobileView. Only the
     * latter has a stable class name, so the gap is produced by its start margin.
     */
    private void applyWifiMobileGap(View container, int gapPx, boolean dump) {
        if (!(container instanceof ViewGroup)) {
            return;
        }
        ViewGroup group = (ViewGroup) container;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            String name = child.getClass().getName();
            if (dump) {
                log(4, TAG, "child " + i + " " + name
                        + " id=0x" + Integer.toHexString(child.getId())
                        + " vis=" + child.getVisibility());
            }
            if (!name.contains("ModernStatusBarMobileView")) {
                continue;
            }
            ViewGroup.LayoutParams lp = child.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                if (mlp.getMarginStart() != gapPx) {
                    mlp.setMarginStart(gapPx);
                    child.setLayoutParams(mlp);
                    child.requestLayout();
                    log(4, TAG, "mobile start margin -> " + gapPx + "px");
                }
            } else {
                log(6, TAG, "mobile child layout params are not margins: " + lp);
            }
        }
    }

    /**
     * A SIM that is not the active data subscription keeps its signal icon hidden. MobileState
     * carries defaultDataOff (set by MobileSignalController.checkDefaultData) and ConnectivityState
     * has the enabled flag the status bar uses to decide whether to draw the icon.
     */
    private void hookMobileVisibility(ClassLoader cl) {
        if (readDp(PROP_HIDE_NONDATA_SIM, 1.0f) <= 0f) {
            log(4, TAG, "hiding non-data SIM is disabled");
            return;
        }
        final String controller = "com.android.systemui.statusbar.connectivity.MobileSignalController";
        try {
            Class<?> cls = Class.forName(controller, false, cl);
            Method target = null;
            for (Method m : cls.getDeclaredMethods()) {
                if ("notifyListeners".equals(m.getName()) && m.getParameterCount() == 1) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                log(6, TAG, "notifyListeners not found on " + controller);
                return;
            }
            final Field fState = cls.getField("mCurrentState");
            final Method m = target;
            hook(m).intercept(chain -> {
                try {
                    Object controllerObj = chain.getThisObject();
                    Object state = fState.get(controllerObj);
                    if (state != null) {
                        Class<?> stateCls = state.getClass();
                        boolean dataOff = stateCls.getField("defaultDataOff").getBoolean(state);
                        stateCls.getField("enabled").setBoolean(state, !dataOff);
                    }
                } catch (Throwable t) {
                    log(6, TAG, "mobile visibility hook failed", t);
                }
                return chain.proceed();
            });
            log(4, TAG, "hooked " + controller + "#" + m.getName());
        } catch (Throwable t) {
            log(6, TAG, "failed to hook " + controller, t);
        }
    }

    private void watchBattery(final View view) {
        try {
            final Context ctx = view.getContext();
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    apply(view, isCharging(intent));
                }
            };
            // the sticky broadcast is delivered immediately, so the first state is covered too
            ctx.registerReceiver(receiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            log(4, TAG, "watching battery state");
        } catch (Throwable t) {
            log(6, TAG, "watchBattery failed", t);
        }
    }

    private static boolean isCharging(Intent intent) {
        if (intent == null) {
            return false;
        }
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        if (status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL) {
            return true;
        }
        return intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    private void apply(View view, boolean charging) {
        try {
            float dp = charging
                    ? readDp(PROP_CHARGING, DEFAULT_CHARGING_DP)
                    : readDp(PROP_NORMAL, DEFAULT_NORMAL_DP);
            float px = dp * view.getResources().getDisplayMetrics().density;
            view.setTranslationY(-px);
            log(4, TAG, (charging ? "charging" : "normal") + " offset " + dp + "dp (" + px + "px)");
        } catch (Throwable t) {
            log(6, TAG, "apply failed", t);
        }
    }

    private float readDp(String key, float fallback) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object value = sp.getMethod("get", String.class, String.class)
                    .invoke(null, key, String.valueOf(fallback));
            if (value instanceof String) {
                String raw = ((String) value).trim();
                if (!raw.isEmpty()) {
                    return Float.parseFloat(raw);
                }
            }
        } catch (Throwable ignored) {
            // fall through to the default
        }
        return fallback;
    }
}
