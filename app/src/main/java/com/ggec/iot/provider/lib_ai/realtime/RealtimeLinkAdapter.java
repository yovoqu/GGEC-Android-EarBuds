package com.ggec.iot.provider.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.ai.policy.VoiceInstructionPolicy;
import com.ggec.iot.domain.ai.port.AiRealtimeInput;
import com.ggec.iot.domain.ai.port.AiRealtimeLink;
import com.ggec.iot.domain.ai.port.AiRealtimeOutput;
import com.ggec.iot.provider.lib_ai.platform.LibAiFailures;
import com.yovo.lib_ai.realtime.YoChatGptRealtime;
import com.yovo.lib_ai.realtime.YoRealtime;
import com.yovo.lib_ai.realtime.YoRealtimeConfig;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeInput;
import com.yovo.lib_ai.realtime.YoRealtimeOutput;
import com.yovo.lib_ai.realtime.YoRealtimeTool;
import com.yovo.lib_ai.realtime.YoRealtimeTurnDetection;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 把 {@link YoRealtime} 的输入输出适配成领域端口 {@link AiRealtimeLink}。
 *
 * <p>所有配置与方言默认线速率均由 {@link YoRealtimeConfig} 统一解析并在握手完成时通过
 * {@link AiRealtimeOutput.Opened} 向上游公布；音频、取消、截断与清空统一走 {@link #send} 单入口。</p>
 */
public final class RealtimeLinkAdapter implements AiRealtimeLink {

    @Nullable
    private volatile YoRealtime.Connection current;
    @Nullable
    private volatile YoRealtimeDialect activeDialect;
    private volatile boolean activeSemanticVad = true;
    private volatile int outputSampleRateHz = YoRealtimeConfig.DEFAULT_WIRE_SAMPLE_RATE_HZ;
    private volatile boolean closed;
    private volatile boolean failureReported;

    public RealtimeLinkAdapter() {
    }

    @Override
    public void open(@NonNull Config config, @NonNull Listener listener) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(listener, "listener");

        YoRealtime.Connection stale = current;
        if (stale != null) {
            bestEffort(stale::close);
            current = null;
        }
        closed = false;
        failureReported = false;
        outputSampleRateHz = YoRealtimeConfig.DEFAULT_WIRE_SAMPLE_RATE_HZ;

        YoRealtimeConfig realtime;
        try {
            realtime = toSdkConfig(config);
        } catch (IllegalArgumentException unusable) {
            failureReported = true;
            emit(listener, new AiRealtimeOutput.Failed(new AiFailure(AiFailureKind.BAD_REQUEST,
                    LibAiFailures.redact(unusable.getMessage(), config.apiKey()), unusable)));
            return;
        }

        activeDialect = realtime.dialect();
        activeSemanticVad = config.semanticVad();
        try {
            current = YoRealtime.open(realtime, output -> deliver(output, listener, config.apiKey()));
        } catch (RuntimeException broken) {
            failOnce(listener, new AiFailure(AiFailureKind.UNKNOWN,
                    LibAiFailures.redact(broken.getMessage(), config.apiKey()), broken));
        }
    }

    @Override
    public void send(@NonNull AiRealtimeInput input) {
        Objects.requireNonNull(input, "input");
        YoRealtime.Connection link = current;
        if (closed || link == null) {
            return;
        }
        try {
            YoRealtimeInput sdkInput = toSdk(input, activeDialect, activeSemanticVad);
            if (sdkInput != null) {
                link.send(sdkInput);
            }
        } catch (RuntimeException lost) {
            // 上行失败由 SDK 的 Failed 输出上报。
        }
    }

    @Override
    public void close() {
        closed = true;
        activeDialect = null;
        YoRealtime.Connection link = current;
        current = null;
        if (link != null) {
            bestEffort(link::close);
        }
    }

    @NonNull
    static YoRealtimeConfig toSdkConfig(@NonNull Config config) {
        String effectiveModel = YoChatGptRealtime.resolveModelForCapabilities(
                config.baseUrl(), config.model(), !config.tools().isEmpty());
        YoRealtimeDialect dialect = YoRealtimeDialect.infer(config.baseUrl(), effectiveModel);
        String instructions = VoiceInstructionPolicy.resolveInstructions(config.instructions());
        YoRealtimeTurnDetection turnDetection = config.semanticVad()
                ? YoRealtimeTurnDetection.semanticVadFor(dialect, config.allowBargeIn())
                : YoRealtimeTurnDetection.serverVadFor(dialect, config.allowBargeIn());
        YoRealtimeConfig.Builder builder = YoRealtimeConfig.builder()
                .baseUrl(config.baseUrl())
                .apiKey(config.apiKey())
                .model(effectiveModel)
                .dialect(dialect)
                .turnDetection(turnDetection)
                .instructions(instructions);
        if (config.voice() != null && !config.voice().isBlank()) {
            builder.voice(config.voice().trim());
        }
        if (!config.tools().isEmpty()) {
            List<YoRealtimeTool> sdkTools = new ArrayList<>(config.tools().size());
            for (AiToolSpec spec : config.tools()) {
                JSONObject params;
                try {
                    params = new JSONObject(spec.parametersJson());
                } catch (JSONException ignored) {
                    params = new JSONObject();
                }
                sdkTools.add(YoRealtimeTool.function(spec.name(), spec.description(), params));
            }
            builder.tools(sdkTools);
        }
        return builder.applyDialectDefaults().build();
    }

    @Nullable
    private static YoRealtimeInput toSdk(
            @NonNull AiRealtimeInput input,
            @Nullable YoRealtimeDialect dialect,
            boolean semanticVad) {
        return switch (input) {
            case AiRealtimeInput.Audio audio -> new YoRealtimeInput.Audio(audio.pcm16());
            case AiRealtimeInput.Cancel ignored -> new YoRealtimeInput.Cancel();
            case AiRealtimeInput.Truncate truncate -> new YoRealtimeInput.Truncate(
                    truncate.itemId(), truncate.contentIndex(), truncate.audioEndMs());
            case AiRealtimeInput.Clear ignored -> new YoRealtimeInput.Clear();
            case AiRealtimeInput.Commit ignored -> new YoRealtimeInput.Commit();
            case AiRealtimeInput.MuteInput mute -> new YoRealtimeInput.MuteInput(mute.muted());
            case AiRealtimeInput.UpdateTurnDetection update -> {
                if (dialect == null || !dialect.supportsDynamicSessionUpdate()) {
                    yield null;
                }
                YoRealtimeTurnDetection next = update.manualTurnControl()
                        ? new YoRealtimeTurnDetection.Disabled()
                        : (semanticVad
                                ? YoRealtimeTurnDetection.semanticVadFor(dialect, update.allowBargeIn())
                                : YoRealtimeTurnDetection.serverVadFor(dialect, update.allowBargeIn()));
                yield YoRealtimeInput.UpdateSession.turnDetection(next);
            }
            case AiRealtimeInput.TextMessage message -> {
                if (dialect != null && !dialect.supportsTextInjection()) {
                    yield null;
                }
                yield new YoRealtimeInput.TextMessage(
                        message.assistant() ? "assistant" : "user", message.text());
            }
            case AiRealtimeInput.ToolOutput tool ->
                    new YoRealtimeInput.ToolOutput(tool.callId(), tool.output());
            case AiRealtimeInput.CreateResponse ignored -> new YoRealtimeInput.CreateResponse();
            case AiRealtimeInput.Image image ->
                    new YoRealtimeInput.Image(image.data(), image.mimeType());
        };
    }

    private void deliver(@NonNull YoRealtimeOutput output, Listener listener, String apiKey) {
        if (closed) {
            return;
        }
        switch (output) {
            case YoRealtimeOutput.Opened opened -> {
                outputSampleRateHz = opened.outputSampleRateHz();
                emit(listener, new AiRealtimeOutput.Opened(
                        opened.inputSampleRateHz(),
                        opened.outputSampleRateHz(),
                        opened.nativeFullDuplex()));
            }
            case YoRealtimeOutput.SpeechStarted ignored ->
                    emit(listener, new AiRealtimeOutput.UserSpeechStarted());
            case YoRealtimeOutput.SpeechStopped ignored ->
                    emit(listener, new AiRealtimeOutput.UserSpeechStopped());
            case YoRealtimeOutput.InputCommitted committed ->
                    emit(listener, new AiRealtimeOutput.InputCommitted(committed.itemId()));
            case YoRealtimeOutput.ResponseCreated created ->
                    emit(listener, new AiRealtimeOutput.ResponseCreated(created.responseId()));
            case YoRealtimeOutput.AssistantText text -> {
                if (!text.delta().isEmpty()) {
                    emit(listener, new AiRealtimeOutput.AssistantText(text.delta(), text.responseId()));
                }
            }
            case YoRealtimeOutput.AssistantAudio audio -> {
                if (audio.pcm16().length > 0) {
                    emit(listener, new AiRealtimeOutput.AssistantAudio(
                            audio.pcm16(), outputSampleRateHz,
                            audio.itemId(), audio.contentIndex(), audio.responseId()));
                }
            }
            case YoRealtimeOutput.ResponseDone done ->
                    emit(listener, new AiRealtimeOutput.ResponseDone(done.responseId()));
            case YoRealtimeOutput.UserTranscript user -> {
                if (!user.transcript().isBlank()) {
                    emit(listener, new AiRealtimeOutput.UserTranscript(
                            user.transcript(), user.itemId()));
                }
            }
            case YoRealtimeOutput.UserTranscriptDelta delta -> {
                if (!delta.delta().isEmpty()) {
                    emit(listener, new AiRealtimeOutput.UserTranscriptDelta(
                            delta.delta(), delta.itemId()));
                }
            }
            case YoRealtimeOutput.ToolCall toolCall ->
                    emit(listener, new AiRealtimeOutput.ToolCall(
                            toolCall.callId(), toolCall.name(), toolCall.arguments()));
            case YoRealtimeOutput.TranslationDelta ignored -> {
            }
            case YoRealtimeOutput.Failed failed -> failOnce(listener, new AiFailure(
                    LibAiFailures.kind(failed.kind()),
                    LibAiFailures.redact(failed.message(), apiKey)));
            case YoRealtimeOutput.Closed ignored -> failOnce(listener,
                    new AiFailure(AiFailureKind.NETWORK, null));
        }
    }

    private void failOnce(Listener listener, AiFailure failure) {
        if (closed || failureReported) {
            return;
        }
        failureReported = true;
        emit(listener, new AiRealtimeOutput.Failed(failure));
    }

    private void emit(Listener listener, AiRealtimeOutput output) {
        if (closed) {
            return;
        }
        listener.onOutput(output);
    }

    private static void bestEffort(Runnable step) {
        try {
            step.run();
        } catch (RuntimeException alreadyClosing) {
        }
    }
}
