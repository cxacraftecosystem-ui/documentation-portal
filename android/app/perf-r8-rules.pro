-keepclassmembers @kotlinx.serialization.Serializable class com.fieldrepository.app.** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.fieldrepository.app.**$$serializer { *; }
-keepclasseswithmembers class com.fieldrepository.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}
-keepattributes Signature,*Annotation*
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keeppackagenames com.anyascii
-keep class com.anyascii.** { *; }
-keep class ai.onnxruntime.** { *; }
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
