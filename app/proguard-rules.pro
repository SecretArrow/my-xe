# My XE release rules (R8 full mode)
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# OkHttp / Okio (Kotlin metadata + platform warnings)
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.*

# Bouncy Castle lightweight API (Ed25519 + Blake2b) - keep class names used via reflection-free API
-keep class org.bouncycastle.crypto.engines.** { *; }
-keep class org.bouncycastle.crypto.generators.** { *; }
-keep class org.bouncycastle.crypto.params.** { *; }
-keep class org.bouncycastle.crypto.signers.** { *; }
-keep class org.bouncycastle.crypto.digests.** { *; }
-dontwarn javax.naming.**
