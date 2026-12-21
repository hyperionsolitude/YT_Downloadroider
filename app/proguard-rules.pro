# Keep Rhino classes used by NewPipeExtractor for signature deciphering.
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**

# NewPipeExtractor uses reflection and service loading.
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-dontwarn org.schabi.newpipe.extractor.**

# OkHttp platform integrations (optional).
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# App classes need no keep rules: manifest components are kept automatically
# and the app parses JSON manually (no reflection on its own models).

# Rhino optional JDK dynalink (Java 9+), not present on Android.
-dontwarn jdk.dynalink.**
-dontwarn java.lang.invoke.MethodHandle$Lookup

# Rhino optional Java SE APIs not present on Android.
-dontwarn java.beans.**
-dontwarn javax.script.**
