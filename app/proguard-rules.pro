# ONNX Runtime uses JNI and reflection from native code.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Room entities/DAOs are generated; keep the generated implementations.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class com.anotir.stemlab.data.db.** { *; }

# WorkManager instantiates workers reflectively.
-keep class * extends androidx.work.ListenableWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }
