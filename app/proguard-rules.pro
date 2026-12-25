# App 业务模块混淆规则

# 四大组件
-keep class com.ggec.iot.** extends android.app.Activity { *; }
-keep class com.ggec.iot.** extends android.app.Service { *; }
-keep class com.ggec.iot.** extends android.content.BroadcastReceiver { *; }
-keep class com.ggec.iot.** extends android.app.Application { *; }
-keep class com.ggec.iot.** extends android.content.ContentProvider { *; }

# Fragment / DialogFragment
-keep class com.ggec.iot.** extends androidx.fragment.app.Fragment { *; }
-keep class com.ggec.iot.** extends androidx.fragment.app.DialogFragment { *; }

# ViewModel & Factory
-keep class * implements androidx.lifecycle.ViewModelProvider$Factory {
    public androidx.lifecycle.ViewModel create(java.lang.Class);
    public androidx.lifecycle.ViewModel create(java.lang.Class, androidx.lifecycle.viewmodel.CreationExtras);
}
-keepclassmembers class com.ggec.iot.** extends androidx.lifecycle.ViewModel {
    public <init>(...);
}
-keepclassmembers class com.ggec.iot.** extends androidx.lifecycle.AndroidViewModel {
    public <init>(...);
}

# 持久化到 JSON 的领域枚举（按名称读写）
-keepclassmembers enum com.ggec.iot.domain.ai.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# 自定义 View（XML 反射构造）
-keep class com.ggec.iot.** extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
    public <init>(android.content.Context, android.util.AttributeSet, int, int);
    public *;
}

# JNI native 方法保活
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# 保留行号与常见元数据（显式声明，不隐式依赖第三方库附带）
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions
