# Called from native code by name.
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
-dontwarn org.webrtc.**
-dontwarn org.jni_zero.**

# The QR scanner creates these by reflection. The rule shipped with the library omits the constructor, so R8 removes it.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
