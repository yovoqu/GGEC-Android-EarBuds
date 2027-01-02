package com.yovo.biz_agent.internal.kernel.perception;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.perception.RollingSceneSnapshot;
import com.yovo.biz_agent.model.perception.SceneObservation;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;
import com.yovo.biz_agent.spi.VisualUnderstandingStrategy;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Default {@link VisualUnderstandingStrategy} backed by {@link ModelRoutingPort} + {@link ModelGatewayPort}
 * using the {@link ModelCapabilitySlot#DEFAULT_FAST_UTILITY} slot with {@link ModelCapability#VISION_IMAGE}.
 *
 * <p>Degrades safely to a no-op when no vision-capable utility model is configured or reachable.</p>
 */
public final class AsyncVlmVisualStrategy implements VisualUnderstandingStrategy {

    private static final String TAG = "AsyncVlmVisualStrategy";
    private static final long DEFAULT_TIMEOUT_MS = 15_000L;

    public static final ModelRequirement VISION_UTILITY_REQUIREMENT = new ModelRequirement(
            ModelCapabilitySlot.DEFAULT_FAST_UTILITY,
            Set.of(ModelCapability.TEXT_STREAM, ModelCapability.VISION_IMAGE),
            Set.of(ModelCapability.JSON_SCHEMA),
            ModelTier.FAST,
            0);

    private final ModelRoutingPort modelRouter;
    private final ModelGatewayPort modelGateway;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Mode mode;
    private final long timeoutMs;
    private final AtomicBoolean missingModelLogged = new AtomicBoolean(false);

    public AsyncVlmVisualStrategy(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this(modelRouter, modelGateway, clock, logger, Mode.HYBRID_DUAL_TRACK, DEFAULT_TIMEOUT_MS);
    }

    public AsyncVlmVisualStrategy(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Mode mode,
            long timeoutMs) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.timeoutMs = Math.max(1_000L, timeoutMs);
    }

    @NonNull
    @Override
    public Mode mode() {
        return mode;
    }

    @Override
    public void onCandidateFrame(
            @NonNull PerceivedMediaFrame frame,
            float deltaScore,
            @NonNull RollingSceneSnapshot sceneContext,
            @NonNull CompanionPreferences preferences,
            @NonNull Consumer<SceneObservation> sink) {
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(sceneContext, "sceneContext");
        Objects.requireNonNull(preferences, "preferences");
        Objects.requireNonNull(sink, "sink");

        byte[] payload = frame.payload();
        if (payload.length == 0) {
            return;
        }

        ModelResolution resolution = modelRouter.resolveForRole(
                ModelRole.UTILITY_FAST, VISION_UTILITY_REQUIREMENT);
        if (!(resolution instanceof ModelResolution.Resolved resolved)) {
            if (missingModelLogged.compareAndSet(false, true)) {
                logger.i(TAG, "No vision-capable fast utility model configured; skipping continuous visual VLM call");
            }
            return;
        }
        missingModelLogged.set(false);
        ResolvedModelEndpoint endpoint = resolved.endpoint();

        long now = clock.nowMs();
        long observedAtMs = frame.capturedAtMs() > 0L ? frame.capturedAtMs() : now;
        String userPrompt = VisualObserverPrompt.buildUserPrompt(sceneContext, preferences, deltaScore);

        AgentMessage userMessage = new AgentMessage(
                "vis_obs_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                AgentMessage.Role.USER,
                List.of(
                        new ContentPart.Text(userPrompt),
                        new ContentPart.Image(payload, frame.mimeType(), observedAtMs)),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                now,
                now);

        ModelGatewayPort.ChatRequest request = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock(
                        "visual_observer.system",
                        PromptZone.ZONE_A_STATIC,
                        true,
                        VisualObserverPrompt.systemPrompt())),
                List.of(userMessage),
                List.of(),
                0.1,
                512,
                ModelGatewayPort.ReasoningConfig.DISABLED,
                null,
                null);

        CountDownLatch latch = new CountDownLatch(1);
        StringBuilder output = new StringBuilder(512);
        AtomicReference<AgentError> errorRef = new AtomicReference<>();

        AgentSubscription sub = modelGateway.streamChat(endpoint, request, new ModelGatewayPort.ChatListener() {
            @Override
            public void onTextDelta(@NonNull String delta) {
                output.append(delta);
            }

            @Override
            public void onReasoningDelta(@NonNull String delta) {
            }

            @Override
            public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
            }

            @Override
            public void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage) {
                latch.countDown();
            }

            @Override
            public void onError(@NonNull AgentError error) {
                errorRef.set(error);
                latch.countDown();
            }
        });

        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                sub.cancel();
                modelRouter.recordFailure(endpoint.descriptor().ref());
                logger.w(TAG, "Visual observer VLM request timed out after " + timeoutMs + "ms");
                return;
            }
        } catch (InterruptedException ex) {
            sub.cancel();
            Thread.currentThread().interrupt();
            return;
        }

        AgentError err = errorRef.get();
        if (err != null) {
            if (err.kind() == AgentError.Kind.RATE_LIMITED) {
                long cooldown = err.retryAfterMs() > 0L ? err.retryAfterMs() : 30_000L;
                modelRouter.recordRateLimit(endpoint.descriptor().ref(), cooldown);
            } else {
                modelRouter.recordFailure(endpoint.descriptor().ref());
            }
            logger.w(TAG, "Visual observer VLM error: " + err.code()
                    + (err.detail() != null ? " - " + err.detail() : ""));
            return;
        }

        modelRouter.recordSuccess(endpoint.descriptor().ref());
        SceneObservation observation = VisualObserverPrompt.parseObservation(output.toString(), observedAtMs);
        if (observation != null) {
            sink.accept(observation);
        } else {
            logger.w(TAG, "Visual observer VLM returned unparseable JSON; ignoring frame");
        }
    }
}
