# R8 rules of the Android test lane (run-android-tests.sh --r8), next to the consumer rules of the AAR
# (android/proguard.txt), which are the rules under test. JUnit finds tests by reflection; the test
# classes themselves are in net.sf.sevenzipjbinding.junit and kept by the consumer rules.
-keep class org.junit.** { *; }
-keep class junit.** { *; }
-keep class org.hamcrest.** { *; }
-keepattributes *Annotation*
-dontwarn java.lang.management.**
-dontwarn java.nio.file.**
-dontwarn javax.**
-dontwarn java.beans.**
