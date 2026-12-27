# kotlinx.serialization membawa aturannya sendiri. sqlite-bundled memuat kelas dari JNI.
-keep class androidx.sqlite.driver.bundled.** { *; }
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
