# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# ---------------------------------------------------------------------------
# KeySync release hardening
# ---------------------------------------------------------------------------

# Keep line numbers so a release stack trace is actionable. Without this every
# crash report is a bare "SourceFile" with no line number.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Strip verbose/debug logging from release builds. The input hot path logs on
# every key event and every pointer-down; building those strings is pure cost in
# a shipped APK. Warnings and errors are deliberately kept.
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
}

# ---------------------------------------------------------------------------
# Shizuku 用户服务
# ---------------------------------------------------------------------------
# KeytapUserService 不继承 Service，而是由 Shizuku 服务端按下面的方式实例化：
#
#   loadClass(className)
#   getConstructor(Context.class) -> newInstance(context) -> (IBinder)
#
# 也就是**只能通过反射使用**。R8 看不到任何代码调用它，会把 (Context) 构造器
# 裁掉并给类改名，运行期就变成
#   InstantiationException: java.lang.Class<f2.h1> cannot be instantiated
# 因此这里必须同时保留类名与构造器。
-keep class com.devoid.keysync.service.KeytapUserService {
    public <init>(android.content.Context);
}