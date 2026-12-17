# FrameRelay baseline R8 / ProGuard rules

# Keep Room entities, DAOs, and TypeConverters
-keep class com.camflow.core.data.db.** { *; }

# Keep Kotlin coroutines and DataStore metadata
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**

# Keep OkHttp / Retrofit / Ktor reflection-free warnings quiet
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
