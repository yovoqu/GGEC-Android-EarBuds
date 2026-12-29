package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.TokenCounterPort;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 动态校准 Token 计量器：
 * <ol>
 *   <li><b>中英与代码差异基础启发式</b>：区分 CJK 表意字符、ASCII 文本、JSON/代码标点与其他 Unicode，替代粗糙的 {@code len / 2.5}；</li>
 *   <li><b>EMA 动态系数校准</b>：结合每轮真实模型返回的 {@link AgentUsage#inputTokens()} 持续微调校准系数，并安全夹逼在 {@code [0.5, 2.0]}；</li>
 *   <li><b>多模态成本模型</b>：图像默认按 {@code 765 tokens} 计价，音频支持按字节或时长估算；</li>
 *   <li><b>可选精算挂接</b>：支持挂接 {@link TokenCounterPort} 进行异步/按需远端精确计数，失败自动降级本地估算。</li>
 * </ol>
 */
public final class CalibratedTokenMeter {

    public static final double MIN_CALIBRATION_FACTOR = 0.5;
    public static final double MAX_CALIBRATION_FACTOR = 2.0;
    public static final double DEFAULT_EMA_ALPHA = 0.25;
    public static final int DEFAULT_IMAGE_TOKENS = 765;
    public static final int DEFAULT_AUDIO_TOKENS_PER_SECOND = 32;
    public static final int DEFAULT_PCM16_16KHZ_BYTES_PER_SECOND = 32_000;

    private static final int MESSAGE_OVERHEAD_TOKENS = 4;
    private static final int TOOL_PART_OVERHEAD_TOKENS = 8;
    private static final int DATA_REF_OVERHEAD_TOKENS = 12;
    private static final int MIN_AUDIO_TOKENS = 16;

    private final double emaAlpha;
    private final int imageTokens;
    private final int audioTokensPerSecond;
    @Nullable
    private final TokenCounterPort tokenCounterPort;

    private double calibrationFactor = 1.0;
    private long calibrationSamples = 0L;

    public CalibratedTokenMeter() {
        this(null, DEFAULT_EMA_ALPHA, DEFAULT_IMAGE_TOKENS, DEFAULT_AUDIO_TOKENS_PER_SECOND);
    }

    public CalibratedTokenMeter(@Nullable TokenCounterPort tokenCounterPort) {
        this(tokenCounterPort, DEFAULT_EMA_ALPHA, DEFAULT_IMAGE_TOKENS, DEFAULT_AUDIO_TOKENS_PER_SECOND);
    }

    public CalibratedTokenMeter(
            @Nullable TokenCounterPort tokenCounterPort,
            double emaAlpha,
            int imageTokens,
            int audioTokensPerSecond) {
        if (Double.isNaN(emaAlpha) || emaAlpha <= 0.0 || emaAlpha > 1.0) {
            throw new IllegalArgumentException("emaAlpha must be in (0.0, 1.0]");
        }
        this.tokenCounterPort = tokenCounterPort;
        this.emaAlpha = emaAlpha;
        this.imageTokens = Math.max(1, imageTokens);
        this.audioTokensPerSecond = Math.max(1, audioTokensPerSecond);
    }

    /**
     * 使用单轮真实返回用量更新 EMA 校准系数（安全夹逼至 {@code [0.5, 2.0]}）。
     */
    public synchronized void recordActualUsage(int estimatedInputTokens, @NonNull AgentUsage actualUsage) {
        Objects.requireNonNull(actualUsage, "actualUsage");
        if (estimatedInputTokens <= 0) {
            return;
        }
        int actualInput = actualUsage.inputTokens();
        if (actualInput <= 0) {
            actualInput = actualUsage.cacheReadInputTokens() + actualUsage.cacheCreationInputTokens();
        }
        if (actualInput <= 0) {
            return;
        }
        // estimatedInputTokens 已包含当前 calibrationFactor，需还原样本有效倍率后再做 EMA 平滑
        double observedRatio = (double) actualInput / (double) estimatedInputTokens;
        double effectiveSample = clamp(calibrationFactor * observedRatio,
                MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR);
        double next = (1.0 - emaAlpha) * calibrationFactor + emaAlpha * effectiveSample;
        calibrationFactor = clamp(next, MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR);
        calibrationSamples++;
    }

    public synchronized double calibrationFactor() {
        return calibrationFactor;
    }

    public synchronized long calibrationSamples() {
        return calibrationSamples;
    }

    public synchronized void resetCalibration() {
        calibrationFactor = 1.0;
        calibrationSamples = 0L;
    }

    public int imageTokenCost() {
        return imageTokens;
    }

    public boolean hasRemoteCounter() {
        return tokenCounterPort != null;
    }

    /** 估算完整请求输入 Token（System Blocks + 对话消息 + 工具 Schema 定义），确保 EMA 校准不被系统性拉偏。 */
    public int estimateTotalTokens(
            @NonNull List<PromptBlock> systemBlocks,
            @NonNull List<AgentMessage> messages,
            @NonNull List<ToolSpec> visibleTools) {
        return estimatePromptBlocks(systemBlocks)
                + estimateMessages(messages)
                + estimateTools(visibleTools);
    }

    /** 基于中英字符差异估算单段文本 Token，并应用当前 EMA 校准系数。 */
    public int estimateText(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int base = estimateBaseTextTokens(text);
        double factor = calibrationFactor();
        return Math.max(1, (int) Math.ceil(base * factor));
    }

    /** 图像内容块固定成本估算（默认 765 tokens，不受文本 EMA 缩放影响）。 */
    public int estimateImage(@Nullable ContentPart.Image image) {
        return image == null ? 0 : imageTokens;
    }

    /** 按 PCM16 16kHz 单声道等效字节数估算音频 Token 成本。 */
    public int estimateAudioBytes(long byteSize) {
        if (byteSize <= 0L) {
            return 0;
        }
        double seconds = (double) byteSize / (double) DEFAULT_PCM16_16KHZ_BYTES_PER_SECOND;
        return Math.max(MIN_AUDIO_TOKENS, (int) Math.ceil(seconds * audioTokensPerSecond));
    }

    /** 按音频时长（毫秒）估算音频 Token 成本。 */
    public int estimateAudioDurationMs(long durationMs) {
        if (durationMs <= 0L) {
            return 0;
        }
        double seconds = durationMs / 1_000.0;
        return Math.max(MIN_AUDIO_TOKENS, (int) Math.ceil(seconds * audioTokensPerSecond));
    }

    public int estimatePart(@NonNull ContentPart part) {
        Objects.requireNonNull(part, "part");
        if (part instanceof ContentPart.Text text) {
            return estimateText(text.text());
        }
        if (part instanceof ContentPart.Reasoning reasoning) {
            return estimateText(reasoning.text());
        }
        if (part instanceof ContentPart.Image image) {
            return estimateImage(image);
        }
        if (part instanceof ContentPart.AudioTranscript transcript) {
            return estimateText(transcript.transcript());
        }
        if (part instanceof ContentPart.ToolInvocation inv) {
            return TOOL_PART_OVERHEAD_TOKENS
                    + estimateText(inv.toolName())
                    + estimateText(inv.argumentsJson());
        }
        if (part instanceof ContentPart.ToolOutput out) {
            return TOOL_PART_OVERHEAD_TOKENS
                    + estimateText(out.toolName())
                    + estimateText(out.resultJson());
        }
        if (part instanceof ContentPart.DataRef ref) {
            return DATA_REF_OVERHEAD_TOKENS
                    + estimateText(ref.uri())
                    + estimateText(ref.label());
        }
        return 0;
    }

    public int estimateMessage(@NonNull AgentMessage message) {
        Objects.requireNonNull(message, "message");
        int sum = MESSAGE_OVERHEAD_TOKENS;
        for (ContentPart part : message.parts()) {
            sum += estimatePart(part);
        }
        return sum;
    }

    public int estimateMessages(@NonNull List<AgentMessage> messages) {
        Objects.requireNonNull(messages, "messages");
        int sum = 0;
        for (AgentMessage msg : messages) {
            sum += estimateMessage(msg);
        }
        return sum;
    }

    public int estimateTurnGroup(@NonNull AtomicTurnGroup group) {
        return estimateMessages(group.messages());
    }

    public int estimatePromptBlocks(@NonNull List<PromptBlock> blocks) {
        Objects.requireNonNull(blocks, "blocks");
        int sum = 0;
        for (PromptBlock block : blocks) {
            if (!block.text().isEmpty()) {
                sum += estimateText(block.text()) + 2;
            }
        }
        return sum;
    }

    public int estimateTools(@NonNull List<ToolSpec> tools) {
        Objects.requireNonNull(tools, "tools");
        int sum = 0;
        for (ToolSpec tool : tools) {
            sum += TOOL_PART_OVERHEAD_TOKENS
                    + estimateText(tool.name())
                    + estimateText(tool.description())
                    + estimateText(tool.parametersJsonSchema());
        }
        return sum;
    }

    public int estimateChatRequest(@NonNull ModelGatewayPort.ChatRequest request) {
        Objects.requireNonNull(request, "request");
        return estimatePromptBlocks(request.systemBlocks())
                + estimateMessages(request.messages())
                + estimateTools(request.tools());
    }

    /**
     * 异步精确计数：若挂接了 {@link TokenCounterPort}，优先调用远端/精确计数器，失败时平滑降级为本地校准估算。
     */
    @NonNull
    public CompletableFuture<Integer> countTokensAsync(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ModelGatewayPort.ChatRequest request) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(request, "request");
        int localEstimate = estimateChatRequest(request);
        if (tokenCounterPort == null) {
            return CompletableFuture.completedFuture(localEstimate);
        }
        try {
            return tokenCounterPort.countTokens(endpoint, request)
                    .handle((exact, err) -> {
                        if (err != null || exact == null || exact <= 0) {
                            return localEstimate;
                        }
                        return exact;
                    });
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(localEstimate);
        }
    }

    /** 按需同步限时精算，超时或不可用时立即降级返回本地校准估算值。 */
    public int countTokensOrEstimate(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ModelGatewayPort.ChatRequest request,
            long timeoutMs) {
        int localEstimate = estimateChatRequest(request);
        if (tokenCounterPort == null || timeoutMs <= 0L) {
            return localEstimate;
        }
        try {
            Integer exact = countTokensAsync(endpoint, request).get(timeoutMs, TimeUnit.MILLISECONDS);
            return exact != null && exact > 0 ? exact : localEstimate;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return localEstimate;
        }
    }

    /**
     * 未经 EMA 缩放的基础字符差异启发式估算：
     * <ul>
     *   <li>CJK/全角字符：约 {@code 0.85 tokens/char}；</li>
     *   <li>JSON/代码结构符号：约 {@code 0.45 tokens/char}；</li>
     *   <li>ASCII 字母数字：约 {@code 0.25 tokens/char}（约 4 chars/token）；</li>
     *   <li>空白字符：约 {@code 0.20 tokens/char}；</li>
     *   <li>其他非 ASCII Unicode：约 {@code 0.70 tokens/char}。</li>
     * </ul>
     */
    public static int estimateBaseTextTokens(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double score = 0.0;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);
            if (ch <= 0x7F) {
                if (Character.isWhitespace(ch)) {
                    score += 0.20;
                } else if (isCodeOrJsonPunctuation(ch)) {
                    score += 0.45;
                } else {
                    score += 0.25;
                }
            } else if (isCjkOrFullWidth(ch)) {
                score += 0.85;
            } else {
                score += 0.70;
            }
        }
        return Math.max(1, (int) Math.ceil(score));
    }

    private static boolean isCodeOrJsonPunctuation(char ch) {
        return ch == '{' || ch == '}' || ch == '[' || ch == ']'
                || ch == '"' || ch == ':' || ch == ',' || ch == ';'
                || ch == '(' || ch == ')' || ch == '<' || ch == '>'
                || ch == '=' || ch == '/' || ch == '\\';
    }

    private static boolean isCjkOrFullWidth(char ch) {
        return (ch >= 0x2E80 && ch <= 0x9FFF)
                || (ch >= 0xAC00 && ch <= 0xD7AF)
                || (ch >= 0xF900 && ch <= 0xFAFF)
                || (ch >= 0xFF00 && ch <= 0xFFEF);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
