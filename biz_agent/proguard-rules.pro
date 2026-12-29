# Module proguard rules (aligned with consumer-rules.pro)
-keep public class com.yovo.biz_agent.YoAgentPlatform { *; }
-keep public class com.yovo.biz_agent.api.** { *; }
-keep public interface com.yovo.biz_agent.api.** { *; }
-keep public class com.yovo.biz_agent.model.** { *; }
-keep public interface com.yovo.biz_agent.model.** { *; }
-keep public class com.yovo.biz_agent.agents.** { *; }
-keep public class com.yovo.biz_agent.spi.** { *; }
-keep public interface com.yovo.biz_agent.spi.** { *; }

-keepclassmembers enum com.yovo.biz_agent.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

-keep class com.yovo.biz_agent.internal.android.service.AgentForegroundService { *; }
