# Keep Kotlinx Serialization generated serializers.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keepclasseswithmembers class com.example.nhentai.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.nhentai.**$$serializer { *; }

# ---------------------------------------------------------------------------
# Retrofit
#
# The DTO properties are read reflectively by the converter, and the interface
# methods are resolved by annotation rather than by call site -- R8 cannot see
# either edge.
# ---------------------------------------------------------------------------
-keepattributes Signature, Exceptions
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation

# The API surface is an interface with suspend functions; keep both the methods
# and the generic signatures the converter reads.
-keep interface com.example.nhentai.data.remote.NhentaiApi { *; }
-keep interface com.example.nhentai.data.remote.UpdateApi { *; }
-keep interface com.example.nhentai.data.remote.SoutubotApi { *; }

# ---------------------------------------------------------------------------
# kotlinx.serialization DTOs
#
# `@Serializable` generates a serializer that enumerates each property by name.
# Renaming a data class is fine -- the generated serializer renames with it --
# but the synthetic `Companion.serializer()` must survive so the converter can
# find it, and `@SerialName` values are string constants the compiler keeps.
# ---------------------------------------------------------------------------
-keepclassmembers,allowobfuscation class com.example.nhentai.data.remote.dto.** {
    *** Companion;
}

# ---------------------------------------------------------------------------
# Hilt / Dagger
#
# The generated factory classes are looked up by name at compile time and
# instantiated reflectively by the component. Hilt ships consumer rules that
# cover most of this; these are the edges it does not.
# ---------------------------------------------------------------------------
-keep,allowobfuscation @interface dagger.hilt.android.qualifiers.**.*
-keep @dagger.hilt.android.HiltAndroidApp class * { *; }
-keep @dagger.hilt.android.AndroidEntryPoint class * { *; }

# `@HiltWorker` classes are constructed by name from the WorkerFactory.
-keep class * extends androidx.work.ListenableWorker {
    <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ---------------------------------------------------------------------------
# WorkManager
#
# Workers are rebuilt from the database after a process death, so their class
# names are data, not code.
# ---------------------------------------------------------------------------
-keepnames class com.example.nhentai.data.download.MangaDownloadWorker

# ---------------------------------------------------------------------------
# WebView JavaScript bridge
#
# `@JavascriptInterface` methods are invoked by name from the page. R8 would
# otherwise rename them, and the Turnstile widget would call a method that no
# longer exists.
# ---------------------------------------------------------------------------
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ---------------------------------------------------------------------------
# OkHttp
#
# OkHttp warns about optional platform integrations it probes for at runtime.
# ---------------------------------------------------------------------------
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ---------------------------------------------------------------------------
# Debugging aid: keep line numbers so a release crash still has a usable stack
# trace, while the source file name is dropped.
# ---------------------------------------------------------------------------
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
