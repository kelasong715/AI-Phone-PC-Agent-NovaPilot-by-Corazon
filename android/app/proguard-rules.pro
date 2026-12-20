# Keep accessibility service and app entry points intact even if minify is enabled later.
-keep class com.novapilot.agent.accessibility.NovaAccessibilityService { *; }
-keep class com.novapilot.agent.service.AgentForegroundService { *; }
-keep class com.novapilot.agent.service.KeepAliveJobService { *; }
-keep class com.novapilot.agent.service.BootReceiver { *; }
-keep class org.json.** { *; }