# Project-specific R8 / ProGuard rules for Huangguo Drama (com.huangguo.app)

-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

-keep class com.huangguo.app.HuangguoApplication { *; }
-keep class com.huangguo.app.MainActivity { *; }
-keep class com.huangguo.app.player.** { *; }

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.huangguo.app.**$$serializer { *; }
-keepclassmembers class com.huangguo.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.huangguo.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Coroutines
-dontwarn kotlinx.coroutines.**

# Room
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# AndroidX Media3 (ExoPlayer 1.5.1, HLS, OkHttp DataSource, UI, Download, SimpleCache)
-keep class androidx.media3.common.** { *; }
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.datasource.** { *; }
-keep class androidx.media3.database.** { *; }
-keep class androidx.media3.ui.** { *; }
-keepclassmembers class * implements androidx.media3.common.Player$Listener { *; }
-keepclassmembers class * implements androidx.media3.exoplayer.offline.DownloadManager$Listener { *; }

# OkHttp / Okio / Coil
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn coil3.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
