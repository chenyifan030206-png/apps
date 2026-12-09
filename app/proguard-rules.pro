# The native library resolves class, method and constructor names using JNI.
-keep class studio.qingying.raw.NativeRaw { native <methods>; }
-keep class studio.qingying.raw.Proxy { <init>(...); }

# MediaPipe model options and Java bridge are also used by its native library.
-keep class com.google.mediapipe.** { *; }

# Optional graph diagnostics/template APIs are absent from tasks-vision and unused here.
-dontwarn com.google.auto.value.extension.memoized.Memoized
-dontwarn com.google.mediapipe.proto.CalculatorProfileProto$CalculatorProfile
-dontwarn com.google.mediapipe.proto.GraphTemplateProto$CalculatorGraphTemplate

-keep class studio.qingying.raw.ExportWatermark { public android.graphics.Bitmap build(int,int); public float[] packet(); }
