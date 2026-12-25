# LibVLC JNI 保活：libvlcjni.so 在 JNI_OnLoad 中通过 FindClass/GetMethodID/GetFieldID
# 反向查找 org.videolan.libvlc.** 下的类、内部类与原生回调方法，整包保留以避免 Release 混淆/裁剪后崩溃。
-keep class org.videolan.libvlc.** { *; }
-keep interface org.videolan.libvlc.** { *; }

# biz_ggec_record 对外公开门面与契约（与 biz_ggec_hs / biz_ggec_wy 一致）
-keep class com.yovo.biz_ggec_record.YoRecordSdk { public *; }
-keep class com.yovo.biz_ggec_record.api.** { public *; }
-keep interface com.yovo.biz_ggec_record.api.** { *; }
-keep class com.yovo.biz_ggec_record.model.** { public *; }
-keep class com.yovo.biz_ggec_record.assembly.** { public *; }