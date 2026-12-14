# Don't obfuscate code
-dontobfuscate

# Our code
-keep class com.limelight.binding.input.evdev.* {*;}

# Moonlight common
-keep class com.limelight.nvstream.jni.* {*;}

# The manual VPN and application-level direct runtimes have separate JNI names.
-keep class com.easytier.jni.EasyTierJNI { *; }
-keep class com.easytier.jni.StrictEasyTierJNI { *; }

# Okio
-keep class sun.misc.Unsafe {*;}
-dontwarn java.nio.file.*
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn okio.**

# BouncyCastle
-keep class org.bouncycastle.jcajce.provider.asymmetric.* {*;}
-keep class org.bouncycastle.jcajce.provider.asymmetric.util.* {*;}
-keep class org.bouncycastle.jcajce.provider.asymmetric.rsa.* {*;}
-keep class org.bouncycastle.jcajce.provider.digest.** {*;}
-keep class org.bouncycastle.jcajce.provider.symmetric.** {*;}
-keep class org.bouncycastle.jcajce.spec.* {*;}
-keep class org.bouncycastle.jce.** {*;}
-dontwarn javax.naming.**

# jMDNS
-dontwarn javax.jmdns.impl.DNSCache
-dontwarn org.slf4j.**

# Shizuku starts this service by class name in another process.
-keep class com.limelight.services.ShellService { *; }
-keep class com.limelight.services.IKeyboardAccessibilityShell { *; }
-keep class com.limelight.services.IKeyboardAccessibilityShell$Stub { *; }
-keep class com.limelight.services.IKeyboardAccessibilityShell$Stub$Proxy { *; }

# JavaMail loads transports, stores and MIME handlers by name from META-INF resources.
-keep class com.sun.mail.imap.IMAPSSLStore { public <init>(...); }
-keep class com.sun.mail.smtp.SMTPSSLTransport { public <init>(...); }
-keep class com.sun.mail.handlers.** { *; }
