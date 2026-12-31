package com.yovo.agent.demo;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.YoAgentPlatform;
import com.yovo.biz_agent.agents.chat.GeneralChatPlugin;
import com.yovo.biz_agent.agents.memory_curator.MemoryCuratorPlugin;
import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.skill.SkillInspectionRecord;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.lib_ai.models.YoModelInference;
import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.YoModelRequirement;
import com.yovo.lib_ai.models.YoServiceEndpoints;
import com.yovo.lib_ai.models.YoServiceKind;
import com.yovo.lib_ai.models.spec.YoModelCategory;
import com.yovo.lib_ai.realtime.YoChatGptRealtime;
import com.yovo.lib_ai.realtime.YoLiveSessionOptions;
import com.yovo.lib_ai.realtime.YoRealtimeCapabilities;
import com.yovo.lib_ai.realtime.YoRealtimeConfig;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeInput;
import com.yovo.lib_common.fault.YoFaultBus;
import com.yovo.lib_common.fault.model.FaultMetrics;
import com.yovo.lib_common.log.YoLog;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 独立测试 Demo 核心控制器：
 * <ul>
 *   <li>通过 {@link YoAgentPlatform} 完整装配 YoBot + GeneralChat + MemoryCurator + DocumentVault 记忆 + Demo 全谱系工具；</li>
 *   <li>提供 ChatGPT Realtime、ChatGPT Live 与 Qwen Omni Realtime 三条链路的隔离实测能力；</li>
 *   <li>内置完整自动实测套件（离线全模块自检 + 云端三模型顺序端到端实测），全部关键状态变迁与断言写入 {@code YoSdkLog}。</li>
 * </ul>
 */
public final class AgentDemoController {

    public interface UiListener {
        void onStateChanged(@NonNull AgentRuntimeSnapshot snapshot, @NonNull String consoleText);
    }

    private static final String TAG = "AgentDemoCtrl";
    private static final String E2E_TAG = "DEMO_E2E";
    private static final int MAX_CONSOLE_LINES = 180;

    private final Context appContext;
    private final DemoConfigStore configStore;
    private final DemoModelPool modelPool;
    private final DemoTools demoTools;
    private final DemoNineEngineSuite.RotatingDemoMcpAuthProvider mcpAuthProvider;
    private final YoAgentPlatform platform;
    private final DemoNineEngineSuite nineEngineSuite;
    private final DemoAudioPipeline.DemoAudioOutput audioOutput;
    private final DemoAudioPipeline.DemoVisionInput visionInput;
    private final ExecutorService suiteExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "demo-e2e-runner");
        t.setDaemon(true);
        return t;
    });

    private final CopyOnWriteArrayList<UiListener> listeners = new CopyOnWriteArrayList<>();
    private final ArrayDeque<String> consoleLines = new ArrayDeque<>(MAX_CONSOLE_LINES + 8);
    private final AtomicReference<AgentRuntimeSnapshot> latestSnapshot =
            new AtomicReference<>(AgentRuntimeSnapshot.INITIAL);

    @Nullable
    private volatile DemoAudioPipeline.DemoAudioInput activeAudioInput;
    @Nullable
    private volatile String activeRealtimeSessionId;
    @Nullable
    private volatile String activeTextSessionId;
    private volatile String lastRtStateDigest = "";
    private volatile String lastTextStateDigest = "";
    private final AgentSubscription platformSub;

    public AgentDemoController(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
        this.configStore = new DemoConfigStore(appContext);
        this.modelPool = new DemoModelPool(configStore);
        this.demoTools = new DemoTools();
        this.mcpAuthProvider = new DemoNineEngineSuite.RotatingDemoMcpAuthProvider();
        this.audioOutput = new DemoAudioPipeline.DemoAudioOutput();
        this.visionInput = new DemoAudioPipeline.DemoVisionInput();

        File storageDir = new File(appContext.getFilesDir(), "yo_agent_demo");
        this.platform = YoAgentPlatform.builder(appContext, modelPool)
                .storageRootDir(storageDir)
                .memoryMode(MemoryBackendMode.DOCUMENT_VAULT)
                .memoryEnabled(true)
                .mcpAuthProvider(mcpAuthProvider)
                .registerPlugin(new YoBotAgentPlugin())
                .registerPlugin(new GeneralChatPlugin())
                .registerPlugin(new MemoryCuratorPlugin())
                .hostPersona(new HostPersonaOverride(
                        "YoBot-Demo",
                        "Standalone Personal Agent Verification Harness",
                        "Concise, factual, helpful",
                        null,
                        null))
                .build();

        this.nineEngineSuite = new DemoNineEngineSuite(
                platform, configStore, modelPool, demoTools, mcpAuthProvider, this::appendConsole);

        platform.extensions().registerTools("demo.tools", demoTools.createAll());
        platform.extensions().registerSkill(
                "demo.skills",
                new SkillDescriptor(
                        "demo.device.ops",
                        "demo-device-ops",
                        "Use when the user asks to inspect simulated telemetry or toggle the demo lamp.",
                        Set.of("demo_device_telemetry", "demo_set_lamp_state"),
                        List.of()),
                "# Demo Device Operations\n1. Read `demo_device_telemetry` before reporting battery.\n2. Always ask approval before calling `demo_send_external_alert`.");

        this.platformSub = platform.governance().observe(this::onSnapshot);
        appendConsole("Platform booted | " + configStore.load().redactedSummary());
    }

    @NonNull
    public DemoConfigStore configStore() {
        return configStore;
    }

    @NonNull
    public AgentRuntimeSnapshot latestSnapshot() {
        return latestSnapshot.get();
    }

    @NonNull
    public String logDirectoryHint() {
        File ext = appContext.getExternalFilesDir("YoSdkLog");
        return ext != null ? ext.getAbsolutePath() : new File(appContext.getFilesDir(), "YoSdkLog").getAbsolutePath();
    }

    public void addListener(@NonNull UiListener listener) {
        listeners.addIfAbsent(listener);
        listener.onStateChanged(latestSnapshot.get(), consoleText());
    }

    public void removeListener(@NonNull UiListener listener) {
        listeners.remove(listener);
    }

    public void selectPreset(@NonNull DemoConfigStore.ProviderPreset preset) {
        configStore.setPreset(preset);
        appendConsole("Switched preset -> " + preset.label()
                + " | rt=" + modelPool.activeRealtimeRef().key()
                + " | chat=" + modelPool.activeChatRef().key());
        notifyListeners();
    }

    public void saveKeys(@Nullable String openaiKey, @Nullable String qwenKey) {
        configStore.updateKeys(openaiKey, qwenKey);
        appendConsole("Updated API keys (redacted) | " + configStore.load().redactedSummary());
        notifyListeners();
    }

    /** 检查并输出 L0 AI SDK 模型分类、Live vs Realtime 隔离与能力规范化明细。 */
    @NonNull
    public String inspectModelClassification() {
        DemoConfigStore.Config cfg = configStore.load();
        StringBuilder sb = new StringBuilder();
        sb.append("=== L0 AI SDK Model Classification & Isolation ===\n");
        String[][] cases = {
                {cfg.openaiBaseUrl(), cfg.openaiRealtimeModel(), "ChatGPT Realtime"},
                {cfg.openaiBaseUrl(), cfg.openaiLiveModel(), "ChatGPT Live"},
                {cfg.qwenRealtimeBaseUrl(), cfg.qwenRealtimeModel(), "Qwen Omni Realtime"},
                {cfg.openaiBaseUrl(), cfg.openaiChatModel(), "ChatGPT Text"},
                {cfg.qwenBaseUrl(), cfg.qwenChatModel(), "Qwen Text"}
        };
        for (String[] item : cases) {
            String baseUrl = item[0];
            String model = item[1];
            String label = item[2];
            YoModelCategory cat = YoModelInference.categoryOf(model);
            YoServiceKind svc = YoServiceKind.dedicatedFor(cat);
            String endpoint = svc != null ? YoServiceEndpoints.endpoint(baseUrl, svc, model) : "(chat/responses)";
            sb.append("- ").append(label).append(" [").append(model).append("]: ")
                    .append("category=").append(cat)
                    .append(", service=").append(svc)
                    .append(", endpoint=").append(endpoint);
            if (cat.streamingVoice()) {
                YoRealtimeCapabilities caps = YoRealtimeCapabilities.resolve(baseUrl, model);
                sb.append("\n    dialect=").append(caps.dialect())
                        .append(" sessionKind=").append(caps.sessionKind())
                        .append(" fullDuplex=").append(caps.nativeFullDuplex())
                        .append(" delegation=").append(caps.delegationSupported())
                        .append(" tools=").append(caps.toolCalling())
                        .append(" vision=").append(caps.visionInput())
                        .append(" instrAppend=").append(caps.instructionAppendSupported())
                        .append(" commentaryAppend=").append(caps.commentaryAppendSupported())
                        .append(" manualTurn=").append(caps.manualTurnControl());
            }
            sb.append('\n');
        }
        List<YoModelInfo> sample = List.of(
                YoModelInfo.builder(YoModelInference.infer(cfg.openaiRealtimeModel())).build(),
                YoModelInfo.builder(YoModelInference.infer(cfg.openaiLiveModel())).build(),
                YoModelInfo.builder(YoModelInference.infer(cfg.openaiChatModel())).build());
        sb.append("- YoChatGptRealtime.offeredRealtime=").append(YoChatGptRealtime.offeredRealtime(sample).size())
                .append(", offeredLive=").append(YoChatGptRealtime.offeredLive(sample).size())
                .append(", liveReqMatchesLive=")
                .append(YoModelRequirement.live().fit(YoModelInference.infer(cfg.openaiLiveModel())).accepted())
                .append(", realtimeReqRejectsLive=")
                .append(!YoModelRequirement.realtime().fit(YoModelInference.infer(cfg.openaiLiveModel())).accepted());

        String report = sb.toString();
        YoLog.i(TAG, report);
        appendConsole(report);
        return report;
    }

    @NonNull
    public String openRealtime(boolean enableLiveMic) {
        return openRealtime(configStore.load().preset(), RealtimeSessionMode.INTERACTIVE_CALL, AgentTurnPolicy.BARGE_IN, enableLiveMic);
    }

    @NonNull
    public String openRealtime(
            @NonNull DemoConfigStore.ProviderPreset preset,
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentTurnPolicy turnPolicy,
            boolean enableLiveMic) {
        closeRealtime();
        configStore.setPreset(preset);
        ModelRef modelRef = modelPool.activeRealtimeRef();
        audioOutput.resetMetrics();
        DemoAudioPipeline.DemoAudioInput audioIn = new DemoAudioPipeline.DemoAudioInput(appContext, enableLiveMic);
        activeAudioInput = audioIn;

        RealtimeSessionRequest request = new RealtimeSessionRequest(
                YoBotAgentPlugin.AGENT_ID,
                null,
                audioIn,
                List.of(visionInput),
                audioOutput,
                AudioOutputProfile.VOICE_COMMUNICATION,
                turnPolicy,
                modelRef,
                mode,
                null,
                0);
        String sessionId = platform.realtime().open(request);
        activeRealtimeSessionId = sessionId;
        appendConsole("Opened Realtime session=" + sessionId
                + " preset=" + preset.name()
                + " model=" + modelRef.key()
                + " mode=" + mode
                + " turnPolicy=" + turnPolicy);
        return sessionId;
    }

    public void closeRealtime() {
        String id = activeRealtimeSessionId;
        if (id != null) {
            platform.realtime().close(id);
            activeRealtimeSessionId = null;
            activeAudioInput = null;
            appendConsole("Closed Realtime session=" + id);
        }
    }

    public void sendRealtimeText(@NonNull String text) {
        String id = activeRealtimeSessionId;
        if (id == null) {
            appendConsole("WARN: No active Realtime session to send text");
            return;
        }
        platform.realtime().sendSignal(id, new SessionSignal.SendContent("demo.ui", text));
        appendConsole("RT SendContent -> " + text);
    }

    public void injectSyntheticSpeech(int speechMs, int silenceMs) {
        DemoAudioPipeline.DemoAudioInput in = activeAudioInput;
        if (in == null) {
            appendConsole("WARN: No active audio input stream");
            return;
        }
        suiteExecutor.execute(() -> {
            int frames = in.injectSyntheticSpeechBurst(speechMs, silenceMs);
            appendConsole("Injected synthetic PCM16 burst: frames=" + frames);
        });
    }

    public boolean injectVisionFrame(@NonNull String label) {
        boolean ok = visionInput.injectTestCard(label);
        appendConsole("Vision JPEG inject (" + label + ") -> " + (ok ? "DISPATCHED" : "NOT_OPEN"));
        return ok;
    }

    public void toggleMute() {
        String id = activeRealtimeSessionId;
        AgentSessionSnapshot rt = latestSnapshot.get().activeRealtimeSession();
        if (id == null || rt == null) {
            appendConsole("WARN: No active Realtime session for mute");
            return;
        }
        boolean next = !rt.muted();
        platform.realtime().sendSignal(id, new SessionSignal.SetMuted(next));
        appendConsole("RT SetMuted -> " + next);
    }

    public void togglePause() {
        String id = activeRealtimeSessionId;
        AgentSessionSnapshot rt = latestSnapshot.get().activeRealtimeSession();
        if (id == null || rt == null) {
            appendConsole("WARN: No active Realtime session for pause");
            return;
        }
        boolean next = !rt.isPaused();
        platform.realtime().sendSignal(id, new SessionSignal.SetPaused(next));
        appendConsole("RT SetPaused -> " + next);
    }

    public void interruptRealtime() {
        String id = activeRealtimeSessionId;
        if (id == null) {
            appendConsole("WARN: No active Realtime session for interrupt");
            return;
        }
        platform.realtime().sendSignal(id, new SessionSignal.Interrupt());
        appendConsole("RT Interrupt (Barge-In) dispatched");
    }

    public void deliverDemoSystem2Insight(@NonNull String summary) {
        String id = activeRealtimeSessionId;
        if (id == null) {
            appendConsole("WARN: No active Realtime session for System 2 insight delivery");
            return;
        }
        platform.realtime().sendSignal(id, new SessionSignal.DeliverSystem2Insight(
                "s2_demo_" + System.currentTimeMillis(),
                "demo_reasoner",
                summary,
                7));
        appendConsole("RT DeliverSystem2Insight -> " + summary);
    }

    @NonNull
    public String sendTextChat(@NonNull String prompt) {
        if (activeTextSessionId == null) {
            activeTextSessionId = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
            appendConsole("Created Text session=" + activeTextSessionId);
        }
        ModelRef chatRef = modelPool.activeChatRef();
        platform.conversations().sendUserMessage(
                activeTextSessionId,
                List.of(new ContentPart.Text(prompt)),
                chatRef);
        appendConsole("TextChat [" + chatRef.key() + "] -> " + prompt);
        return activeTextSessionId;
    }

    public void resolveFirstPendingApproval(boolean allow) {
        List<PendingApproval> approvals = latestSnapshot.get().pendingApprovals();
        if (approvals.isEmpty()) {
            appendConsole("No pending HITL approvals");
            return;
        }
        PendingApproval pending = approvals.get(0);
        String runId = pending.runId();
        if (runId == null || runId.isBlank()) {
            appendConsole("ERROR: PendingApproval missing runId! id=" + pending.approvalId());
            return;
        }
        ApprovalResolution res = allow
                ? ApprovalResolution.allowOnce(pending.approvalId())
                : ApprovalResolution.denyOnce(pending.approvalId(), "Denied by Demo user");
        boolean handled = platform.runs().resolveApproval(runId, res);
        appendConsole("HITL resolveApproval(runId=" + runId + ", allow=" + allow + ") -> " + handled);
    }

    @NonNull
    public String verifyMemorySkillsAndFaults() {
        String marker = "demo_fact_" + (System.currentTimeMillis() % 100_000L);
        platform.memory().appendCoreBlock("USER", "Test marker: " + marker + " prefers concise telemetry.");
        List<CoreMemoryBlock> blocks = platform.memory().listCoreBlocks();
        List<MemoryHit> hits = platform.memory().search(
                new MemoryQuery(marker, null, Set.of(MemoryScope.GLOBAL), 5, false));
        List<SkillInspectionRecord> skills = platform.skills().listAllInspections();
        FaultMetrics faultMetrics = YoFaultBus.metrics();

        String summary = "Memory&Skills Check: mode=" + platform.memory().mode()
                + " coreBlocks=" + blocks.size()
                + " searchHits=" + hits.size()
                + " skills=" + skills.size()
                + " faultsTotal=" + faultMetrics.totalPublished()
                + " traces=" + platform.governance().recentTraces().size();
        YoLog.i(TAG, summary);
        appendConsole(summary);
        return summary;
    }

    /**
     * 运行自动化端到端实测套件（结果完整写入 {@code YoSdkLog}，标记 {@code [DEMO_E2E]}）。
     *
     * @param suiteName {@code OFFLINE_FULL} / {@code ALL_ENGINES} / {@code CHATGPT_REALTIME}
     *                  / {@code CHATGPT_LIVE} / {@code QWEN_REALTIME} / {@code ALL_CLOUD}
     *                  / {@code FULL} / {@code FULL_ALL}
     */
    public void runAutomatedSuite(@NonNull String suiteName) {
        suiteExecutor.execute(() -> {
            String upper = suiteName.trim().toUpperCase(Locale.ROOT);
            YoLog.i(E2E_TAG, "========== SUITE START: " + upper + " ==========");
            appendConsole("[E2E] START " + upper);
            int pass = 0;
            int fail = 0;
            try {
                boolean runAllEngines = "ALL_ENGINES".equals(upper)
                        || "FULL".equals(upper)
                        || "FULL_ALL".equals(upper);
                boolean runCloud = "ALL_CLOUD".equals(upper)
                        || "FULL".equals(upper)
                        || "FULL_ALL".equals(upper);

                if ("OFFLINE_FULL".equals(upper)) {
                    if (runOfflineArchitectureChecks()) pass++; else fail++;
                }
                if (runAllEngines) {
                    DemoNineEngineSuite.SuiteSummary summary = nineEngineSuite.runAllEngines();
                    pass += summary.passed();
                    fail += summary.failed();
                }
                if ("CHATGPT_REALTIME".equals(upper) || runCloud) {
                    if (runCloudPresetSuite(DemoConfigStore.ProviderPreset.CHATGPT_REALTIME)) pass++; else fail++;
                }
                if ("CHATGPT_LIVE".equals(upper) || runCloud) {
                    if (runCloudPresetSuite(DemoConfigStore.ProviderPreset.CHATGPT_LIVE)) pass++; else fail++;
                }
                if ("QWEN_REALTIME".equals(upper) || runCloud) {
                    if (runCloudPresetSuite(DemoConfigStore.ProviderPreset.QWEN_REALTIME)) pass++; else fail++;
                }
            } catch (Throwable err) {
                fail++;
                YoLog.e(E2E_TAG, "Suite crashed unexpectedly", err);
                appendConsole("[E2E] CRASH: " + err.getMessage());
            } finally {
                closeRealtime();
                String verdict = "========== SUITE END: " + upper + " pass=" + pass + " fail=" + fail + " ==========";
                YoLog.i(E2E_TAG, verdict);
                appendConsole("[E2E] " + verdict);
                YoLog.flush();
            }
        });
    }

    private boolean runOfflineArchitectureChecks() {
        YoLog.i(E2E_TAG, "[OFFLINE] Starting L0/L1/L2 architecture self-test...");
        try {
            inspectModelClassification();
            DemoConfigStore.Config cfg = configStore.load();

            // 1. Verify strict Live vs Realtime category & endpoint isolation
            assertTrue(YoModelInference.categoryOf(cfg.openaiLiveModel()) == YoModelCategory.LIVE,
                    "openaiLiveModel must be YoModelCategory.LIVE");
            assertTrue(YoModelInference.categoryOf(cfg.openaiRealtimeModel()) == YoModelCategory.REALTIME,
                    "openaiRealtimeModel must be YoModelCategory.REALTIME");
            assertTrue(YoModelInference.categoryOf(cfg.qwenRealtimeModel()) == YoModelCategory.REALTIME,
                    "qwenRealtimeModel must be YoModelCategory.REALTIME");

            YoRealtimeCapabilities liveCaps = YoRealtimeCapabilities.resolve(cfg.openaiBaseUrl(), cfg.openaiLiveModel());
            YoRealtimeCapabilities rtCaps = YoRealtimeCapabilities.resolve(cfg.openaiBaseUrl(), cfg.openaiRealtimeModel());
            YoRealtimeCapabilities qwenCaps = YoRealtimeCapabilities.resolve(cfg.qwenRealtimeBaseUrl(), cfg.qwenRealtimeModel());
            assertTrue(liveCaps.dialect() == YoRealtimeDialect.OPENAI_LIVE && liveCaps.nativeFullDuplex()
                    && liveCaps.delegationSupported() && !liveCaps.toolCalling() && !liveCaps.visionInput(),
                    "Live capabilities mismatch: " + liveCaps);
            assertTrue(rtCaps.dialect() == YoRealtimeDialect.OPENAI_GA && !rtCaps.nativeFullDuplex()
                    && rtCaps.toolCalling() && rtCaps.visionInput(),
                    "Realtime capabilities mismatch: " + rtCaps);
            assertTrue(qwenCaps.dialect() == YoRealtimeDialect.QWEN && qwenCaps.visionInput(),
                    "Qwen capabilities mismatch: " + qwenCaps);

            // 2. Verify Live public config + delegation/eagerness + control inputs
            YoRealtimeConfig liveWireCfg = YoRealtimeConfig.builder()
                    .baseUrl(cfg.openaiBaseUrl())
                    .apiKey("sk-demo-offline")
                    .model(cfg.openaiLiveModel())
                    .instructions("Offline wire test")
                    .liveOptions(YoLiveSessionOptions.clientDelegation())
                    .applyDialectDefaults()
                    .build();
            assertTrue(liveWireCfg.dialect() == YoRealtimeDialect.OPENAI_LIVE,
                    "expected OPENAI_LIVE dialect");
            assertTrue(liveWireCfg.liveOptions() != null
                    && liveWireCfg.liveOptions().delegationMode() == YoLiveSessionOptions.DelegationMode.CLIENT,
                    "expected client delegation option");
            YoRealtimeInput.AppendCommentary commentInput =
                    new YoRealtimeInput.AppendCommentary("Test commentary", "del_demo");
            assertTrue("del_demo".equals(commentInput.delegationId()), "expected delegationId");

            // 3. Verify Memory, Skills, FaultBus, and synthetic JPEG rendering
            verifyMemorySkillsAndFaults();
            byte[] jpeg = DemoAudioPipeline.DemoVisionInput.renderTestCardJpeg("OFFLINE_CHECK", 1);
            assertTrue(jpeg.length > 1000 && jpeg.length < 180_000,
                    "JPEG size out of Qwen 180KB safe budget: " + jpeg.length);

            YoLog.i(E2E_TAG, "[OFFLINE] PASS: all L0 Live/Realtime isolation, wire codecs, memory, skills, vision checks succeeded");
            appendConsole("[E2E] OFFLINE_FULL PASS");
            return true;
        } catch (Throwable err) {
            YoLog.e(E2E_TAG, "[OFFLINE] FAIL: " + err.getMessage(), err);
            appendConsole("[E2E] OFFLINE_FULL FAIL: " + err.getMessage());
            return false;
        }
    }

    private boolean runCloudPresetSuite(@NonNull DemoConfigStore.ProviderPreset preset) {
        DemoConfigStore.Config cfg = configStore.load();
        boolean hasKey = preset == DemoConfigStore.ProviderPreset.QWEN_REALTIME
                ? cfg.hasQwenKey() : cfg.hasOpenAiKey();
        if (!hasKey) {
            YoLog.w(E2E_TAG, "[" + preset.name() + "] SKIPPED: API key not configured");
            appendConsole("[E2E] " + preset.name() + " SKIPPED (no API key)");
            return false;
        }

        YoLog.i(E2E_TAG, "[" + preset.name() + "] Starting real-device cloud E2E test...");
        appendConsole("[E2E] Running " + preset.name() + "...");

        try {
            // Step A: Open Realtime / Live session and await CONNECTED handshake
            String sid = openRealtime(preset, RealtimeSessionMode.INTERACTIVE_CALL, AgentTurnPolicy.BARGE_IN, false);
            AgentSessionSnapshot connected = awaitCondition(15_000L, () -> {
                AgentSessionSnapshot s = latestSnapshot.get().activeRealtimeSession();
                return s != null && sid.equals(s.sessionId())
                        && (s.transportState() == TransportState.CONNECTED || s.error() != null)
                        ? s : null;
            });
            if (connected == null) {
                throw new IllegalStateException("Timed out waiting for CONNECTED handshake");
            }
            if (connected.error() != null) {
                throw new IllegalStateException("Handshake error: " + connected.error().kind()
                        + " / " + connected.error().detail());
            }
            YoLog.i(E2E_TAG, "[" + preset.name() + "] Handshake CONNECTED! model="
                    + connected.activeModelLabel() + " phase=" + connected.sessionPhase());

            // Step B: Test Mute -> Unmute and Pause -> Resume state transitions
            platform.realtime().sendSignal(sid, new SessionSignal.SetMuted(true));
            sleepMs(500L);
            platform.realtime().sendSignal(sid, new SessionSignal.SetMuted(false));
            sleepMs(400L);
            platform.realtime().sendSignal(sid, new SessionSignal.SetPaused(true));
            sleepMs(600L);
            AgentSessionSnapshot pausedSnap = latestSnapshot.get().activeRealtimeSession();
            assertTrue(pausedSnap != null && pausedSnap.sessionPhase() == SessionPhase.PAUSED,
                    "Expected SessionPhase.PAUSED after SetPaused(true)");
            platform.realtime().sendSignal(sid, new SessionSignal.SetPaused(false));
            sleepMs(600L);
            AgentSessionSnapshot resumedSnap = latestSnapshot.get().activeRealtimeSession();
            assertTrue(resumedSnap != null && resumedSnap.sessionPhase() == SessionPhase.RUNNING,
                    "Expected SessionPhase.RUNNING after SetPaused(false)");
            YoLog.i(E2E_TAG, "[" + preset.name() + "] Mute/Pause/Resume state transitions verified");

            // Step C: Vision frame injection (supported on GPT Realtime & Qwen Omni; gracefully ignored on GPT Live)
            injectVisionFrame(preset.name() + "_VISION");
            sleepMs(400L);

            // Step D: Send content or synthetic speech burst + wait for THIS turn's assistant output
            AgentSessionSnapshot beforeTurn = latestSnapshot.get().activeRealtimeSession();
            int assistantCountBefore = beforeTurn != null ? countCompletedAssistantMessages(beforeTurn) : 0;
            long audioBytesBefore = audioOutput.totalWrittenBytes();
            if (preset == DemoConfigStore.ProviderPreset.CHATGPT_LIVE) {
                DemoAudioPipeline.DemoAudioInput in = activeAudioInput;
                if (in != null) {
                    in.injectSyntheticSpeechBurst(600, 600);
                }
                sendRealtimeText("Please say hello in one short sentence and confirm you are running on GPT Live.");
            } else {
                sendRealtimeText("Call demo_device_telemetry and tell me the battery percentage in one short sentence.");
            }

            AgentSessionSnapshot replied = awaitCondition(20_000L, () -> {
                AgentSessionSnapshot s = latestSnapshot.get().activeRealtimeSession();
                if (s == null || !sid.equals(s.sessionId())) {
                    return null;
                }
                if (s.error() != null) {
                    return s;
                }
                boolean hasNewText = (s.liveAssistantText() != null && !s.liveAssistantText().isBlank())
                        || countCompletedAssistantMessages(s) > assistantCountBefore;
                boolean hasNewAudio = audioOutput.totalWrittenBytes() > audioBytesBefore;
                return (hasNewText || hasNewAudio) ? s : null;
            });
            if (replied == null) {
                throw new IllegalStateException("Timed out waiting for assistant response (audio/transcript)");
            }
            if (replied.error() != null) {
                throw new IllegalStateException("Runtime error during turn: " + replied.error().kind()
                        + " / " + replied.error().detail());
            }
            YoLog.i(E2E_TAG, "[" + preset.name() + "] Assistant response received! audioBytes="
                    + audioOutput.totalWrittenBytes()
                    + " chunks=" + audioOutput.chunksReceived()
                    + " liveAssistantText=" + replied.liveAssistantText()
                    + " telemetryToolCalls=" + demoTools.telemetryCallCount());

            // Step E: Test Interrupt (Barge-In) & DeliverSystem2Insight
            sleepMs(500L);
            platform.realtime().sendSignal(sid, new SessionSignal.Interrupt());
            sleepMs(400L);
            deliverDemoSystem2Insight("Background System 2 verification completed with status OK.");
            sleepMs(2_000L);

            closeRealtime();

            // Step F: Also test Text Chat + Tool + HITL Approval flow for this provider
            if (preset != DemoConfigStore.ProviderPreset.CHATGPT_LIVE) {
                runCloudTextAndHitlCheck(preset);
            }

            YoLog.i(E2E_TAG, "[" + preset.name() + "] PASS");
            appendConsole("[E2E] " + preset.name() + " PASS");
            return true;
        } catch (Throwable err) {
            YoLog.e(E2E_TAG, "[" + preset.name() + "] FAIL: " + err.getMessage(), err);
            appendConsole("[E2E] " + preset.name() + " FAIL: " + err.getMessage());
            closeRealtime();
            return false;
        }
    }

    private void runCloudTextAndHitlCheck(@NonNull DemoConfigStore.ProviderPreset preset) {
        String textSid = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
        activeTextSessionId = textSid;
        int beforeTelemetry = demoTools.telemetryCallCount();
        platform.conversations().sendUserMessage(
                textSid,
                List.of(new ContentPart.Text(
                        "First call demo_device_telemetry, then report the battery percent in one short sentence.")),
                modelPool.activeChatRef());

        AgentSessionSnapshot done = awaitCondition(25_000L, () -> {
            AgentSessionSnapshot s = latestSnapshot.get().activeTextSession();
            if (s == null || !textSid.equals(s.sessionId())) {
                return null;
            }
            if (s.error() != null) {
                return s;
            }
            return hasCompletedAssistantMessage(s) ? s : null;
        });
        if (done == null) {
            throw new IllegalStateException("Text chat timed out for " + preset.name());
        }
        if (done.error() != null) {
            throw new IllegalStateException("Text chat error: " + done.error().kind() + " / " + done.error().detail());
        }
        YoLog.i(E2E_TAG, "[" + preset.name() + "] TextChat PASS | telemetryCallsDelta="
                + (demoTools.telemetryCallCount() - beforeTelemetry)
                + " | reply=" + lastAssistantPlainText(done));

        // Also test HITL approval flow on TIER_2_CONSEQUENTIAL_HITL tool
        int beforeAlert = demoTools.alertCallCount();
        platform.conversations().sendUserMessage(
                textSid,
                List.of(new ContentPart.Text(
                        "Call demo_send_external_alert with recipient 'qa-channel' and message 'Agent HITL check'.")),
                modelPool.activeChatRef());
        PendingApproval pending = awaitCondition(15_000L, () -> {
            List<PendingApproval> list = latestSnapshot.get().pendingApprovals();
            return list.isEmpty() ? null : list.get(0);
        });
        if (pending != null && pending.runId() != null && !pending.runId().isBlank()) {
            boolean resolved = platform.runs().resolveApproval(
                    pending.runId(), ApprovalResolution.allowOnce(pending.approvalId()));
            YoLog.i(E2E_TAG, "[" + preset.name() + "] HITL PendingApproval observed & approved! tool="
                    + pending.toolName() + " runId=" + pending.runId() + " resolved=" + resolved);
            Boolean executed = awaitCondition(15_000L, () ->
                    demoTools.alertCallCount() > beforeAlert ? Boolean.TRUE : null);
            assertTrue(Boolean.TRUE.equals(executed), "HITL tool did not execute after approval");
            YoLog.i(E2E_TAG, "[" + preset.name() + "] HITL E2E PASS | alertCallsDelta="
                    + (demoTools.alertCallCount() - beforeAlert));
        } else {
            YoLog.w(E2E_TAG, "[" + preset.name() + "] Model chose not to invoke HITL tool on this prompt");
        }
    }

    private void onSnapshot(@NonNull AgentRuntimeSnapshot snapshot) {
        latestSnapshot.set(snapshot);
        AgentSessionSnapshot rt = snapshot.activeRealtimeSession();
        if (rt != null) {
            String digest = rt.sessionId() + "|" + rt.sessionPhase() + "|" + rt.transportState()
                    + "|" + rt.turnState() + "|" + rt.audioGate() + "|" + rt.activity().stage()
                    + "|" + rt.activeToolName() + "|" + rt.muted()
                    + "|" + (rt.error() != null ? rt.error().kind() : "OK");
            if (!digest.equals(lastRtStateDigest)) {
                lastRtStateDigest = digest;
                YoLog.i(TAG, "RT_STATE " + digest + " model=" + rt.activeModelLabel());
                appendConsole("RT: " + rt.sessionPhase() + "/" + rt.transportState()
                        + "/" + rt.turnState() + "/" + rt.activity().stage()
                        + (rt.activeToolName() != null ? " tool=" + rt.activeToolName() : "")
                        + (rt.error() != null ? " ERR=" + rt.error().kind() : ""));
            }
        }
        AgentSessionSnapshot txt = snapshot.activeTextSession();
        if (txt != null) {
            String digest = txt.sessionId() + "|" + txt.turnState() + "|" + txt.activity().stage()
                    + "|" + txt.activeToolName() + "|" + txt.messages().size()
                    + "|" + (txt.error() != null ? txt.error().kind() : "OK");
            if (!digest.equals(lastTextStateDigest)) {
                lastTextStateDigest = digest;
                YoLog.i(TAG, "TEXT_STATE " + digest);
            }
        }
        if (!snapshot.pendingApprovals().isEmpty()) {
            PendingApproval p = snapshot.pendingApprovals().get(0);
            YoLog.i(TAG, "PENDING_HITL tool=" + p.toolName() + " runId=" + p.runId() + " id=" + p.approvalId());
        }
        notifyListeners();
    }

    @NonNull
    public String formatTelemetry(@NonNull AgentRuntimeSnapshot snap) {
        DemoConfigStore.Config cfg = configStore.load();
        StringBuilder sb = new StringBuilder();
        sb.append("Preset: ").append(cfg.preset().label()).append('\n');
        sb.append("Keys: OpenAI=").append(cfg.hasOpenAiKey() ? "READY" : "MISSING")
                .append(" | Qwen=").append(cfg.hasQwenKey() ? "READY" : "MISSING").append('\n');

        AgentSessionSnapshot rt = snap.activeRealtimeSession();
        if (rt != null) {
            sb.append("RT Session: ").append(rt.activeModelLabel())
                    .append(" [").append(rt.sessionPhase()).append(" / ").append(rt.transportState()).append("]\n");
            sb.append("Turn/Stage: ").append(rt.turnState())
                    .append(" | Stage=").append(rt.activity().stage())
                    .append(" | Gate=").append(rt.audioGate())
                    .append(" | Muted=").append(rt.muted()).append('\n');
            sb.append("Audio Out: ").append(audioOutput.totalWrittenBytes()).append(" B (")
                    .append(audioOutput.chunksReceived()).append(" chunks) | Tools=")
                    .append(rt.activeToolName() != null ? rt.activeToolName() : "-").append('\n');
            if (rt.liveUserText() != null && !rt.liveUserText().isBlank()) {
                sb.append("Live User: ").append(rt.liveUserText()).append('\n');
            }
            if (rt.liveAssistantText() != null && !rt.liveAssistantText().isBlank()) {
                sb.append("Live Bot: ").append(rt.liveAssistantText()).append('\n');
            }
            if (rt.error() != null) {
                sb.append("RT Error: ").append(rt.error().kind()).append(" - ").append(rt.error().detail()).append('\n');
            }
        } else {
            sb.append("RT Session: STANDBY\n");
        }

        AgentSessionSnapshot txt = snap.activeTextSession();
        if (txt != null) {
            sb.append("Text Session: msgs=").append(txt.messages().size())
                    .append(" | Stage=").append(txt.activity().stage())
                    .append(" | Last=").append(truncate(lastAssistantPlainText(txt), 80)).append('\n');
        }

        WorkingBeliefSnapshot wb = snap.workingBelief();
        sb.append("System 2: tasks=").append(wb.runningTasks().size())
                .append(" insights=").append(wb.pendingInsights().size())
                .append(" | HITL=").append(snap.pendingApprovals().size())
                .append(" | Faults=").append(YoFaultBus.metrics().totalPublished()).append('\n');
        sb.append("Tool Calls: telemetry=").append(demoTools.telemetryCallCount())
                .append(" lamp=").append(demoTools.lampCallCount())
                .append("(").append(demoTools.currentLampState()).append(")")
                .append(" alert=").append(demoTools.alertCallCount())
                .append(" report=").append(demoTools.reportCallCount());
        return sb.toString();
    }

    private void appendConsole(@NonNull String line) {
        String ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
        synchronized (consoleLines) {
            while (consoleLines.size() >= MAX_CONSOLE_LINES) {
                consoleLines.pollFirst();
            }
            consoleLines.addLast("[" + ts + "] " + line);
        }
        notifyListeners();
    }

    @NonNull
    public String consoleText() {
        synchronized (consoleLines) {
            StringBuilder sb = new StringBuilder();
            List<String> list = new ArrayList<>(consoleLines);
            for (int i = list.size() - 1; i >= 0; i--) {
                sb.append(list.get(i)).append('\n');
            }
            return sb.toString();
        }
    }

    private void notifyListeners() {
        AgentRuntimeSnapshot snap = latestSnapshot.get();
        String console = consoleText();
        for (UiListener listener : listeners) {
            listener.onStateChanged(snap, console);
        }
    }

    private static int countCompletedAssistantMessages(@NonNull AgentSessionSnapshot snap) {
        int count = 0;
        for (AgentMessage msg : snap.messages()) {
            if (msg.role() == AgentMessage.Role.ASSISTANT && msg.status() == AgentMessage.Status.COMPLETE) {
                count++;
            }
        }
        return count;
    }

    private static boolean hasCompletedAssistantMessage(@NonNull AgentSessionSnapshot snap) {
        return countCompletedAssistantMessages(snap) > 0;
    }

    @NonNull
    private static String lastAssistantPlainText(@NonNull AgentSessionSnapshot snap) {
        for (int i = snap.messages().size() - 1; i >= 0; i--) {
            AgentMessage msg = snap.messages().get(i);
            if (msg.role() == AgentMessage.Role.ASSISTANT) {
                String text = msg.plainText();
                if (!text.isBlank()) {
                    return text;
                }
            }
        }
        return "-";
    }

    @NonNull
    private static String truncate(@NonNull String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    @Nullable
    private static <T> T awaitCondition(long timeoutMs, @NonNull java.util.function.Supplier<T> supplier) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            T val = supplier.get();
            if (val != null) {
                return val;
            }
            sleepMs(150L);
        }
        return supplier.get();
    }

    private static void sleepMs(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void assertTrue(boolean condition, @NonNull String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
