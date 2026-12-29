# Keep public lib_ai SDK APIs, models, protocols, and realtime/live contracts
-keep class com.yovo.lib_ai.api.** { public *; }
-keep class com.yovo.lib_ai.error.** { public *; }
-keep class com.yovo.lib_ai.chat.** { public *; }
-keep class com.yovo.lib_ai.responses.** { public *; }
-keep class com.yovo.lib_ai.messages.** { public *; }
-keep class com.yovo.lib_ai.gemini.** { public *; }
-keep class com.yovo.lib_ai.platform.** { public *; }
-keep class com.yovo.lib_ai.catalog.** { public *; }
-keep class com.yovo.lib_ai.models.** { public *; }
-keep class com.yovo.lib_ai.completion.** { public *; }
-keep class com.yovo.lib_ai.probe.** { public *; }
-keep class com.yovo.lib_ai.realtime.** { public *; }
-keep class com.yovo.lib_ai.speech.** { public *; }
-keep class com.yovo.lib_ai.media.** { public *; }
-keep class com.yovo.lib_ai.params.** { public *; }
-keep class com.yovo.lib_ai.retrieval.** { public *; }
-keep class com.yovo.lib_ai.usage.** { public *; }
-keep class com.yovo.lib_ai.wiring.** { public *; }

# Keep enum values()/valueOf(String) across all public lib_ai contracts
-keepclassmembers enum com.yovo.lib_ai.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
