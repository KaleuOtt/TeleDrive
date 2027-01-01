-keep class org.drinkless.tdlib.** { *; }
-dontwarn org.drinkless.tdlib.**

# WorkManager & Android components
-keep class * extends androidx.work.CoroutineWorker {
    <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.ListenableWorker {
    <init>(android.content.Context, androidx.work.WorkerParameters);
}

# PDFBox-Android / FontBox / BouncyCastle (desencadeia carga via reflection de handlers e recursos)
-keep class com.tom_roush.pdfbox.pdmodel.encryption.SecurityHandlerFactory { *; }
-keep class * extends com.tom_roush.pdfbox.pdmodel.encryption.SecurityHandler { *; }
-dontwarn java.awt.**
-dontwarn javax.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.naming.**
-dontwarn javax.xml.**
-dontwarn com.sun.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.commons.logging.**
-dontwarn org.apache.commons.compress.**
-dontwarn com.github.junrar.**
-dontwarn org.tukaani.xz.**
-dontwarn com.gemalto.jp2.JP2Decoder
-dontwarn org.slf4j.**
