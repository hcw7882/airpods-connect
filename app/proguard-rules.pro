# AirPods Connect — R8 / ProGuard keep rules

# Reflected Android Bluetooth & SystemProperties hidden APIs
-keep class android.bluetooth.BluetoothSocket { *; }
-keep class android.bluetooth.BluetoothDevice { *; }
-keep class android.bluetooth.BluetoothAdapter { *; }
-keep class android.bluetooth.BluetoothA2dp { *; }
-keep class android.bluetooth.BluetoothHeadset { *; }
-keep class android.os.SystemProperties {
    public static java.lang.String get(java.lang.String);
    public static java.lang.String get(java.lang.String, java.lang.String);
}
-dontwarn android.os.SystemProperties

# HiddenApiBypass reflection helpers
-keep class org.lsposed.hiddenapibypass.** { *; }
-dontwarn org.lsposed.hiddenapibypass.**
-dontwarn sun.misc.Unsafe
-dontwarn dalvik.system.**

# App entry points, services, receivers, tiles, and Glance widgets
-keep class com.hcw7882.airpodsconnect.AirPodsApplication { *; }
-keep class com.hcw7882.airpodsconnect.MainActivity { *; }
-keep class com.hcw7882.airpodsconnect.service.** { *; }
-keep class com.hcw7882.airpodsconnect.tile.** { *; }
-keep class com.hcw7882.airpodsconnect.widget.** { *; }

# Glance ActionCallback & WorkManager reflection
-keep class * extends androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver {
    public <init>();
}

# Protocol enums serialized via .name / valueOf(String) in SharedPreferences & Intents
-keepclassmembers enum com.hcw7882.airpodsconnect.protocol.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
