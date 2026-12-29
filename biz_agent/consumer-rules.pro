# Keep public biz_agent platform entry, API, SPI, built-in agent plugins, and model contracts
-keep public class com.yovo.biz_agent.YoAgentPlatform { *; }
-keep public class com.yovo.biz_agent.api.** { *; }
-keep public interface com.yovo.biz_agent.api.** { *; }
-keep public class com.yovo.biz_agent.model.** { *; }
-keep public interface com.yovo.biz_agent.model.** { *; }
-keep public class com.yovo.biz_agent.agents.** { *; }
-keep public class com.yovo.biz_agent.spi.** { *; }
-keep public interface com.yovo.biz_agent.spi.** { *; }

# Keep persisted/serialized model enums read via valueOf(String) in SQLite, JSON checkpoints, and Document Vault
-keepclassmembers enum com.yovo.biz_agent.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Android foreground service declared in biz_agent manifest
-keep class com.yovo.biz_agent.internal.android.service.AgentForegroundService { *; }
