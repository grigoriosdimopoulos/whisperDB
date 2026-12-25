# C++ finds these by name.
-keepclasseswithmembers,includedescriptorclasses class com.whisperlm.app.ml.** {
    native <methods>;
}
-keep interface com.whisperlm.app.ml.llm.LlamaNative$* { *; }
-keep interface com.whisperlm.app.ml.whisper.WhisperNative$* { *; }
-keepclassmembers class * implements com.whisperlm.app.ml.llm.LlamaNative$LoadListener { public *; }
-keepclassmembers class * implements com.whisperlm.app.ml.llm.LlamaNative$GenerateListener { public *; }
-keepclassmembers class * implements com.whisperlm.app.ml.whisper.WhisperNative$Listener { public *; }

# The C++ half of ONNX Runtime looks up its Java classes by name.
-keep class ai.onnxruntime.** { *; }

# Readable stack traces when something goes wrong.
-keepattributes SourceFile,LineNumberTable
