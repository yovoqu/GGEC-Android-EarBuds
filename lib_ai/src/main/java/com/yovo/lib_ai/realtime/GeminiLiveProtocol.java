package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.api.YoAiDiagnostics;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.models.YoServiceEndpoints;
import com.yovo.lib_ai.schema.YoJsonSchema;
import com.yovo.lib_ai.schema.YoSchemaDialect;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Google Gemini Live 双向实时协议（{@code BidiGenerateContent} WebSocket）。
 *
 * <p>核心契约：
 * <ul>
 *   <li>端点：{@code wss://{host}/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=...}
 *       并同时携带 {@code x-goog-api-key} 握手头；</li>
 *   <li>建连首发 {@code setup} 帧（含 {@code model}、{@code systemInstruction}、{@code generationConfig}、
 *       {@code tools}、{@code sessionResumption}），收到 {@code setupComplete} 后放行缓存音频；</li>
 *   <li>上行编码 {@code realtimeInput}（PCM16 音频、JPEG 图像帧、{@code activityEnd}）、
 *       {@code clientContent}（文本轮次）、{@code toolResponse}；</li>
 *   <li>下行解码 {@code setupComplete}、{@code serverContent}（{@code modelTurn} 文本/PCM16 音频、
 *       {@code inputTranscription}、{@code outputTranscription}、{@code generationComplete}、
 *       {@code interrupted}、{@code turnComplete}）、{@code toolCall}、{@code toolCallCancellation}、
 *       {@code sessionResumptionUpdate}、{@code goAway}。</li>
 * </ul>
 */
final class GeminiLiveProtocol implements RealtimeWireProtocol {

    private static final String HEADER_API_KEY = "x-goog-api-key";
    private static final String AUDIO_FRAME_PREFIX = "{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=";
    private static final String AUDIO_FRAME_MID = "\",\"data\":\"";
    private static final String AUDIO_FRAME_SUFFIX = "\"}}}";
    private final Map<String, String> toolCallNames = new ConcurrentHashMap<>();
    private final AtomicBoolean responseActive = new AtomicBoolean();
    private final AtomicBoolean manualActivityActive = new AtomicBoolean();
    private final Object inputTranscriptLock = new Object();
    private final StringBuilder pendingInputTranscript = new StringBuilder();

    GeminiLiveProtocol() {
    }

    @Override
    public void reset() {
        toolCallNames.clear();
        responseActive.set(false);
        manualActivityActive.set(false);
        synchronized (inputTranscriptLock) {
            pendingInputTranscript.setLength(0);
        }
    }

    @NonNull
    @Override
    public String webSocketUrl(@NonNull YoRealtimeConfig config) {
        return YoServiceEndpoints.geminiLive(config.baseUrl(), config.apiKey());
    }

    @NonNull
    @Override
    public Map<String, String> handshakeHeaders(@NonNull YoRealtimeConfig config) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(HEADER_API_KEY, config.apiKey());
        return headers;
    }

    @NonNull
    @Override
    public List<JSONObject> onTransportOpen(@NonNull YoRealtimeConfig config) throws JSONException {
        return List.of(encodeSetup(config));
    }

    @NonNull
    JSONObject encodeSetup(@NonNull YoRealtimeConfig config) throws JSONException {
        JSONObject setup = new JSONObject();
        String model = config.model().trim();
        setup.put("model", model.startsWith("models/") ? model : "models/" + model);

        JSONObject generationConfig = new JSONObject();
        JSONArray modalities = new JSONArray();
        List<YoRealtimeOutputModality> configuredModalities = config.outputModalities();
        if (configuredModalities == null || configuredModalities.isEmpty()) {
            modalities.put("AUDIO");
        } else {
            for (YoRealtimeOutputModality modality : configuredModalities) {
                modalities.put(modality.wireName().toUpperCase(Locale.ROOT));
            }
        }
        generationConfig.put("responseModalities", modalities);
        if (config.voice() != null) {
            generationConfig.put("speechConfig", new JSONObject().put(
                    "voiceConfig", new JSONObject().put(
                            "prebuiltVoiceConfig", new JSONObject().put("voiceName", config.voice()))));
        }
        setup.put("generationConfig", generationConfig);

        if (config.instructions() != null) {
            setup.put("systemInstruction", new JSONObject().put(
                    "parts", new JSONArray().put(new JSONObject().put("text", config.instructions()))));
        }

        if (!config.tools().isEmpty()) {
            JSONArray declarations = new JSONArray();
            for (YoRealtimeTool tool : config.tools()) {
                JSONObject decl = new JSONObject().put("name", tool.name());
                RealtimeWireCodec.putIfPresent(decl, "description", tool.description());
                JSONObject params = YoJsonSchema.compileToolParameters(
                        tool.parameters(), YoSchemaDialect.GEMINI_SCHEMA, false);
                if (params.length() > 0) {
                    decl.put("parameters", params);
                }
                declarations.put(decl);
            }
            setup.put("tools", new JSONArray().put(
                    new JSONObject().put("functionDeclarations", declarations)));
        }

        setup.put("inputAudioTranscription", new JSONObject());
        setup.put("outputAudioTranscription", new JSONObject());

        JSONObject resumption = new JSONObject();
        if (config.resumptionHandle() != null) {
            resumption.put("handle", config.resumptionHandle());
        }
        setup.put("sessionResumption", resumption);
        setup.put("contextWindowCompression", new JSONObject()
                .put("slidingWindow", new JSONObject()));

        if (config.turnDetection() instanceof YoRealtimeTurnDetection.Disabled) {
            setup.put("realtimeInputConfig", new JSONObject().put(
                    "automaticActivityDetection", new JSONObject().put("disabled", true)));
        }

        return new JSONObject().put("setup", setup);
    }

    @NonNull
    @Override
    public InboundAction onBinaryFrame(@NonNull byte[] payload, @NonNull YoRealtimeConfig config)
            throws YoAiProtocolException {
        if (payload.length == 0) {
            return InboundAction.Ignore.INSTANCE;
        }
        return onTextFrame(new String(payload, StandardCharsets.UTF_8), config);
    }

    @Nullable
    @Override
    public String encodeAudioFrame(@NonNull byte[] pcm16, @NonNull YoRealtimeConfig config) {
        if (config.turnDetection() instanceof YoRealtimeTurnDetection.Disabled
                && !manualActivityActive.get()) {
            return null;
        }
        int inputSampleRate = config.inputWireFormat().sampleRateHz();
        String rateStr = Integer.toString(inputSampleRate);
        int b64Len = ((pcm16.length + 2) / 3) * 4;
        StringBuilder out = new StringBuilder(
                AUDIO_FRAME_PREFIX.length() + rateStr.length()
                        + AUDIO_FRAME_MID.length() + b64Len + AUDIO_FRAME_SUFFIX.length());
        out.append(AUDIO_FRAME_PREFIX)
                .append(rateStr)
                .append(AUDIO_FRAME_MID);
        RealtimeWireCodec.encodeInto(pcm16, out);
        out.append(AUDIO_FRAME_SUFFIX);
        return out.toString();
    }

    @NonNull
    @Override
    public InboundAction onTextFrame(@NonNull String text, @NonNull YoRealtimeConfig config)
            throws YoAiProtocolException {
        JSONObject frame = RealtimeWireCodec.objectOf(text);
        if (frame.has("setupComplete")) {
            YoAiDiagnostics.i("YoRealtime", "gemini live setupComplete");
            return new InboundAction.Handshake(List.of(), true, true);
        }

        List<InboundAction.Emit> emits = new ArrayList<>();

        if (frame.has("error")) {
            YoRealtimeOutput.Failed failed = RealtimeWireCodec.errorOf(frame, false);
            if (failed != null) {
                emits.add(new InboundAction.Emit(failed));
            }
        }

        JSONObject resumption = frame.optJSONObject("sessionResumptionUpdate");
        if (resumption != null) {
            String handle = resumption.optString("newHandle", "");
            if (handle.isEmpty()) {
                handle = resumption.optString("handle", "");
            }
            boolean resumable = resumption.optBoolean("resumable", true);
            if (!handle.isEmpty()) {
                emits.add(new InboundAction.Emit(
                        new YoRealtimeOutput.ResumptionHandleUpdated(handle, resumable)));
            }
        }

        JSONObject goAway = frame.optJSONObject("goAway");
        if (goAway != null) {
            long timeLeftMs = RealtimeWireCodec.parseDurationMillis(goAway.opt("timeLeft"));
            String reason = goAway.optString("reason", "");
            emits.add(new InboundAction.Emit(
                    new YoRealtimeOutput.GoAway(timeLeftMs, reason.isEmpty() ? null : reason)));
        }

        JSONObject toolCallCancellation = frame.optJSONObject("toolCallCancellation");
        if (toolCallCancellation != null) {
            JSONArray ids = toolCallCancellation.optJSONArray("ids");
            if (ids != null) {
                for (int i = 0; i < ids.length(); i++) {
                    String cancelledId = ids.optString(i, "");
                    if (!cancelledId.isEmpty()) {
                        toolCallNames.remove(cancelledId);
                    }
                }
            }
        }

        JSONObject toolCall = frame.optJSONObject("toolCall");
        if (toolCall != null) {
            JSONArray functionCalls = toolCall.optJSONArray("functionCalls");
            if (functionCalls != null) {
                List<InboundAction.Emit> toolEmits = new ArrayList<>();
                for (int i = 0; i < functionCalls.length(); i++) {
                    JSONObject call = functionCalls.optJSONObject(i);
                    if (call == null) {
                        continue;
                    }
                    String name = call.optString("name", "");
                    if (name.isEmpty()) {
                        continue;
                    }
                    String id = call.optString("id", "");
                    if (id.isEmpty()) {
                        id = name;
                    }
                    JSONObject args = call.optJSONObject("args");
                    String argsJson = args == null ? "{}" : args.toString();
                    toolCallNames.put(id, name);
                    toolEmits.add(new InboundAction.Emit(new YoRealtimeOutput.ToolCall(id, name, argsJson)));
                }
                if (!toolEmits.isEmpty()) {
                    flushPendingInputTranscript(emits);
                    emitResponseCreatedIfNeeded(emits);
                    emits.addAll(toolEmits);
                }
            }
        }

        JSONObject serverContent = frame.optJSONObject("serverContent");
        if (serverContent != null) {
            decodeServerContent(serverContent, frame.optJSONObject("usageMetadata"), emits);
        }

        if (emits.isEmpty()) {
            return InboundAction.Ignore.INSTANCE;
        }
        if (emits.size() == 1) {
            return emits.get(0);
        }
        return new InboundAction.EmitAll(emits);
    }

    private void emitResponseCreatedIfNeeded(@NonNull List<InboundAction.Emit> emits) {
        if (responseActive.compareAndSet(false, true)) {
            emits.add(new InboundAction.Emit(new YoRealtimeOutput.ResponseCreated(null)));
        }
    }

    private void flushPendingInputTranscript(@NonNull List<InboundAction.Emit> emits) {
        String finalized;
        synchronized (inputTranscriptLock) {
            if (pendingInputTranscript.length() == 0) {
                return;
            }
            finalized = pendingInputTranscript.toString();
            pendingInputTranscript.setLength(0);
        }
        emits.add(new InboundAction.Emit(new YoRealtimeOutput.UserTranscript(finalized, null)));
    }

    private void decodeServerContent(
            @NonNull JSONObject serverContent,
            @Nullable JSONObject usageMetadata,
            @NonNull List<InboundAction.Emit> emits) throws YoAiProtocolException {
        JSONObject inputTranscription = serverContent.optJSONObject("inputTranscription");
        if (inputTranscription != null) {
            String transcript = inputTranscription.optString("text", "");
            boolean explicitlyFinished = inputTranscription.has("finished")
                    && !inputTranscription.isNull("finished")
                    && inputTranscription.optBoolean("finished", false);
            if (explicitlyFinished) {
                String finalized = null;
                synchronized (inputTranscriptLock) {
                    if (!transcript.isEmpty()) {
                        pendingInputTranscript.append(transcript);
                    }
                    if (pendingInputTranscript.length() > 0) {
                        finalized = pendingInputTranscript.toString();
                        pendingInputTranscript.setLength(0);
                    }
                }
                if (finalized != null) {
                    emits.add(new InboundAction.Emit(new YoRealtimeOutput.UserTranscript(finalized, null)));
                }
            } else if (!transcript.isEmpty()) {
                synchronized (inputTranscriptLock) {
                    pendingInputTranscript.append(transcript);
                }
                emits.add(new InboundAction.Emit(new YoRealtimeOutput.UserTranscriptDelta(transcript, null)));
            }
        }

        JSONObject modelTurn = serverContent.optJSONObject("modelTurn");
        if (modelTurn != null) {
            JSONArray parts = modelTurn.optJSONArray("parts");
            if (parts != null) {
                List<InboundAction.Emit> turnEmits = new ArrayList<>();
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject part = parts.optJSONObject(i);
                    if (part == null) {
                        continue;
                    }
                    JSONObject inlineData = part.optJSONObject("inlineData");
                    if (inlineData != null) {
                        String mime = inlineData.optString("mimeType", "").toLowerCase(Locale.ROOT);
                        String data = inlineData.optString("data", "");
                        if (mime.startsWith("audio/") && !data.isEmpty()) {
                            byte[] pcm = RealtimeWireCodec.unbase64(data);
                            turnEmits.add(new InboundAction.Emit(
                                    new YoRealtimeOutput.AssistantAudio(pcm, null, i, null)));
                        }
                    }
                    if (!part.optBoolean("thought", false)) {
                        String textPart = part.optString("text", "");
                        if (!textPart.isEmpty()) {
                            turnEmits.add(new InboundAction.Emit(
                                    new YoRealtimeOutput.AssistantText(textPart, null),
                                    InboundAction.TextChannel.TEXT));
                        }
                    }
                }
                if (!turnEmits.isEmpty()) {
                    flushPendingInputTranscript(emits);
                    emitResponseCreatedIfNeeded(emits);
                    emits.addAll(turnEmits);
                }
            }
        }

        JSONObject outputTranscription = serverContent.optJSONObject("outputTranscription");
        if (outputTranscription != null) {
            String transcript = outputTranscription.optString("text", "");
            if (!transcript.isEmpty()) {
                flushPendingInputTranscript(emits);
                emitResponseCreatedIfNeeded(emits);
                emits.add(new InboundAction.Emit(
                        new YoRealtimeOutput.AssistantText(transcript, null),
                        InboundAction.TextChannel.AUDIO_TRANSCRIPT));
            }
        }

        if (serverContent.optBoolean("generationComplete", false)) {
            flushPendingInputTranscript(emits);
        }

        boolean interrupted = serverContent.optBoolean("interrupted", false);
        boolean turnComplete = serverContent.optBoolean("turnComplete", false);
        if (interrupted) {
            flushPendingInputTranscript(emits);
            responseActive.set(false);
            manualActivityActive.set(false);
            YoRealtimeUsage usage = RealtimeWireCodec.readUsage(usageMetadata);
            emits.add(new InboundAction.Emit(new YoRealtimeOutput.SpeechStarted()));
            emits.add(new InboundAction.Emit(new YoRealtimeOutput.ResponseDone("cancelled", usage, null)));
        } else if (turnComplete) {
            flushPendingInputTranscript(emits);
            responseActive.set(false);
            YoRealtimeUsage usage = RealtimeWireCodec.readUsage(usageMetadata);
            emits.add(new InboundAction.Emit(new YoRealtimeOutput.ResponseDone("completed", usage, null)));
        }
    }

    @NonNull
    @Override
    public List<JSONObject> encodeInputs(
            @NonNull YoRealtimeInput input,
            @Nullable YoRealtimeConfig config) throws JSONException {
        JSONObject frame = encodeInput(input, config);
        if (frame == null) {
            return List.of();
        }
        if (input instanceof YoRealtimeInput.Audio
                && config != null
                && config.turnDetection() instanceof YoRealtimeTurnDetection.Disabled
                && manualActivityActive.compareAndSet(false, true)) {
            JSONObject activityStart = new JSONObject().put(
                    "realtimeInput", new JSONObject().put("activityStart", new JSONObject()));
            return List.of(activityStart, frame);
        }
        return List.of(frame);
    }

    @Nullable
    @Override
    public JSONObject encodeInput(@NonNull YoRealtimeInput input) throws JSONException {
        return encodeInput(input, null);
    }

    @Nullable
    @Override
    public JSONObject encodeInput(
            @NonNull YoRealtimeInput input,
            @Nullable YoRealtimeConfig config) throws JSONException {
        int inputSampleRate = config != null
                ? config.inputWireFormat().sampleRateHz()
                : YoRealtimeConfig.DEFAULT_GEMINI_INPUT_SAMPLE_RATE_HZ;
        return switch (input) {
            case YoRealtimeInput.Audio audio -> new JSONObject().put(
                    "realtimeInput", new JSONObject().put(
                            "audio", new JSONObject()
                                    .put("mimeType", "audio/pcm;rate=" + inputSampleRate)
                                    .put("data", RealtimeWireCodec.base64(audio.pcm16()))));
            case YoRealtimeInput.Image image -> new JSONObject().put(
                    "realtimeInput", new JSONObject().put(
                            "video", new JSONObject()
                                    .put("mimeType", image.mimeType())
                                    .put("data", RealtimeWireCodec.base64(image.data()))));
            case YoRealtimeInput.TextMessage message -> {
                String role = "assistant".equalsIgnoreCase(message.role())
                        || "model".equalsIgnoreCase(message.role())
                        ? "model" : "user";
                JSONObject turn = new JSONObject()
                        .put("role", role)
                        .put("parts", new JSONArray().put(new JSONObject().put("text", message.text())));
                yield new JSONObject().put(
                        "clientContent", new JSONObject()
                                .put("turns", new JSONArray().put(turn))
                                .put("turnComplete", true));
            }
            case YoRealtimeInput.ToolOutput tool -> {
                String resolvedName = toolCallNames.remove(tool.callId());
                if (resolvedName == null || resolvedName.isBlank()) {
                    resolvedName = tool.callId();
                }
                JSONObject responsePayload = parseToolOutputJson(tool.output());
                JSONObject functionResponse = new JSONObject()
                        .put("id", tool.callId())
                        .put("name", resolvedName)
                        .put("response", responsePayload);
                yield new JSONObject().put(
                        "toolResponse", new JSONObject().put(
                                "functionResponses", new JSONArray().put(functionResponse)));
            }
            case YoRealtimeInput.Commit ignored -> {
                manualActivityActive.set(false);
                yield new JSONObject().put(
                        "realtimeInput", new JSONObject().put("activityEnd", new JSONObject()));
            }
            case YoRealtimeInput.CreateResponse create -> {
                JSONObject clientContent = new JSONObject().put("turnComplete", true);
                if (create.instructions() != null && !create.instructions().isBlank()) {
                    JSONObject turn = new JSONObject()
                            .put("role", "user")
                            .put("parts", new JSONArray().put(
                                    new JSONObject().put("text", create.instructions().trim())));
                    clientContent.put("turns", new JSONArray().put(turn));
                }
                yield new JSONObject().put("clientContent", clientContent);
            }
            case YoRealtimeInput.Cancel ignored -> {
                manualActivityActive.set(false);
                yield null;
            }
            case YoRealtimeInput.Truncate ignored -> null;
            case YoRealtimeInput.Clear ignored -> {
                manualActivityActive.set(false);
                yield null;
            }
            case YoRealtimeInput.DeleteItem ignored -> null;
            case YoRealtimeInput.MuteInput ignored -> null;
            case YoRealtimeInput.AppendInstructions append -> encodeInput(
                    new YoRealtimeInput.TextMessage("user", append.content()), config);
            case YoRealtimeInput.AppendCommentary append -> encodeInput(
                    new YoRealtimeInput.TextMessage("user", append.content()), config);
            case YoRealtimeInput.AppendThinking ignored -> null;
            case YoRealtimeInput.UpdateSession ignored -> null;
        };
    }

    @Nullable
    @Override
    public JSONObject encodeGracefulClose() {
        return null;
    }

    @NonNull
    private static JSONObject parseToolOutputJson(@NonNull String output) throws JSONException {
        String trimmed = output.trim();
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                return new JSONObject(trimmed);
            } catch (JSONException ignored) {
                // Fall back to wrapping string result.
            }
        }
        return new JSONObject().put("result", output);
    }
}
