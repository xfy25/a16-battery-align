# A16 Status Icon Align

Xposed module for Android 15 AOSP ROMs (built for Nameless AOSP on OnePlus 8T).

The battery cluster in the status bar uses a text bounding box, so its optical centre sits a
few pixels below the Wi-Fi / cellular icon row. This module hooks
`com.android.systemui.battery.BatteryMeterView`'s constructors and applies a `translationY`,
leaving the layout untouched.

Measured on a 1080x2400 display: the clock and icons centre on y=68, the battery percentage
centred on y=72.5. A 1.7dp lift brings it to y=68.

The offset is applied **only while charging**. With the charging bolt in the cluster it sits a few
pixels lower than the icon row; at rest the layout is already correct, so no offset is applied.

## Tune the offsets without rebuilding

```sh
su -c 'setprop persist.xfy.battery_dy_charging 1.7'   # while charging (positive = move up)
su -c 'setprop persist.xfy.battery_dy 0'              # everything else, defaults to 0
su -c 'pkill -f com.android.systemui'
```

The charging state comes from `ACTION_BATTERY_CHANGED`, so plugging in and out takes effect
immediately without restarting SystemUI.

## Requirements

- Xposed framework with API 102 (built against `io.github.libxposed:api:102.0.0`, Vector v2.2)
- Enable the module **and** add `com.android.systemui` to its scope:

```sh
su -c '/data/adb/modules/zygisk_vector/cli modules enable com.xfy.a16battery'
su -c '/data/adb/modules/zygisk_vector/cli scope add com.xfy.a16battery com.android.systemui/0'
```

Restart SystemUI afterwards.

## Build

GitHub Actions builds on every push to `main` (`.github/workflows/build.yml`) and publishes the
APK as a release asset. No Gradle: javac -> d8 -> aapt2 -> zipalign -> apksigner.

Locally, set `ANDROID_HOME` to an SDK containing `build-tools/35.0.0` and
`platforms/android-35`, then run `bash build.sh`.

`keystore.jks` is committed on purpose — without a stable key every build would get a new
signature and refuse to install over the previous one.

## Notes

- The libxposed API is compiled from sources at `--release 17` (it uses sealed interfaces and
  records) and is only a compile-time classpath; it is **not** bundled into the APK.
- `aapt2 link` needs the compiled resources as a positional argument. `-R` is the overlay flag
  and will fail with "does not override an existing resource".
