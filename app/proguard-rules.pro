# Service aksesibilitas dan activity dipanggil sistem lewat manifest.
-keep class id.sentika.app.TapService { *; }
-keep class id.sentika.app.MainActivity { *; }

# TikTokLiveJava + protobuf: refleksi dan kelas hasil generate.
-keep class io.github.jwdeveloper.tiktok.** { *; }
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.protobuf.**
-dontwarn sun.misc.**
# sherpa-onnx JNI.
-keep class com.k2fsa.sherpa.onnx.** { *; }
# Shim pengganti java.net.http untuk jar yang di-patch.
-keep class id.sentika.httpcompat.** { *; }
-keep class id.sentika.app.LiveReaderService { *; }
-keep class io.github.jwdeveloper.dependance.** { *; }
