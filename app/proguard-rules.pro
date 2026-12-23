# Keep sherpa-onnx JNI classes and native callbacks intact under R8
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# Keep OkHttp / Apache Commons Compress / JSON safe under R8
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.apache.commons.compress.**
-dontwarn java.lang.management.**
-dontwarn javax.naming.**
-dontwarn org.slf4j.**
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*

# Keep app data models and service classes safe
-keep class com.aivoicekeyboard.app.overlay.FloatingVoiceService { *; }
-keep class com.aivoicekeyboard.app.overlay.FloatingWaveOrbView { *; }
-keep class com.aivoicekeyboard.app.settings.** { *; }
