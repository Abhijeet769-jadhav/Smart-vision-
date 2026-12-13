# Keep LiteRT / TensorFlow Lite / GPU delegates and SmartVision domain/data models
-keepattributes Signature, *Annotation*, InnerClasses, EnclosingMethod
-keep class org.tensorflow.lite.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn org.tensorflow.lite.**
-dontwarn com.google.ai.edge.litert.**
-keep class com.smartvision.app.domain.models.** { *; }
-keep class com.smartvision.app.data.** { *; }
-dontwarn javax.annotation.**
