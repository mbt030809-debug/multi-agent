-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class com.mbta.app.model.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
# 수식 라이브러리는 설정 파일에 적힌 이름으로 클래스·메서드를 찾음
-keep class org.scilab.forge.jlatexmath.** { *; }
-keep class ru.noties.jlatexmath.** { *; }
# 내장 터미널 JNI(libtermux.so) 및 뷰 클래스 보존
-keep class com.termux.terminal.** { *; }
-keep class com.termux.view.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
