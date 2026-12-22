# R8 / ProGuard rules.
#
# CRITICAL: libv2ray is a gomobile binding. Its classes are reached from native code
# through JNI by their exact names, which R8 cannot see. Without these keeps, the
# release build compiles fine and then dies at runtime with NoSuchMethodError or
# ClassNotFoundException the moment you press Connect. Debug builds never show it,
# because minification is off there.
-keep class libv2ray.** { *; }
-keep class go.** { *; }
-keepclassmembers class libv2ray.** { *; }

# Our callback handler is implemented in Kotlin but only ever invoked from Go.
-keep class * implements libv2ray.CoreCallbackHandler { *; }
-keep class * implements libv2ray.ProcessFinder { *; }

# Keep the VpnService subclass: the framework instantiates it by name from the manifest.
-keep class com.oabsh.xrayclient.XrayVpnService { *; }

# org.json is part of the Android platform; no rules needed. Kotlin metadata is
# handled by the default AGP rules.

# Don't strip line numbers - crash reports from users are unreadable otherwise.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
