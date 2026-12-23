# Keep sherpa-onnx JNI classes and native callbacks intact under R8
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# Keep OkHttp / Apache Commons Compress safe under R8
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.apache.commons.compress.**
