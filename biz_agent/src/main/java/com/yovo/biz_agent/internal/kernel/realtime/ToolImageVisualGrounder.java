package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Pure-Java asynchronous visual grounder for tool-returned images.
 *
 * <p>Guarantees a strict Single Source of Truth whenever the active realtime wire protocol
 * cannot attach mid-turn images directly to {@code function_call_output} (or when the active
 * realtime model lacks native vision input): inspects the exact {@link ContentPart.Image}
 * bytes returned by the tool via {@link ModelCapabilitySlot#DEFAULT_FAST_UTILITY} with
 * {@code ReasoningConfig.DISABLED} and returns structured factual description + verbatim
 * visible text (OCR) to embed inside {@code function_call_output}.</p>
 */
final class ToolImageVisualGrounder {

    private static final String TAG = "ToolImageVisualGrounder";
    private static final long DEFAULT_TIMEOUT_MS = 8_000L;

    static final ModelRequirement GROUNDING_REQUIREMENT = new ModelRequirement(
            ModelCapabilitySlot.DEFAULT_FAST_UTILITY,
            Set.of(ModelCapability.TEXT_STREAM, ModelCapability.VISION_IMAGE),
            Set.of(),
            ModelTier.FAST,
            0);

    private static final String SYSTEM_PROMPT =
            "You are a strict factual visual grounding module inspecting an exact image returned by a tool call.\n"
                    + "Rules:\n"
                    + "1. Report ONLY what is literally visible in the attached image pixels. Never guess, extrapolate, or invent numbers/names.\n"
                    + "2. Transcribe ALL visible text, numbers, prices, gate/flight/seat codes, allergen warnings, signs, and labels VERBATIM into \"visible_text\".\n"
                    + "3. Keep \"scene\" concise and factual in English (1-2 sentences) and \"key_details\" focused on details relevant to the user's request.\n"
                    + "4. Return ONLY valid JSON (no markdown fences, no commentary):\n"
                    + "{\n"
                    + "  \"scene\": \"Concise factual English description of the image.\",\n"
                    + "  \"visible_text\": [\"exact verbatim text lines visible in the image\"],\n"
                    + "  \"key_details\": \"Concise factual highlights directly answering what is shown.\"\n"
                    + "}";

    record GroundingResult(
            boolean grounded,
            @NonNull String scene,
            @NonNull List<String> visibleText,
            @NonNull String keyDetails,
            @Nullable String failureReason) {

        @NonNull
        static GroundingResult unavailable(@NonNull String reason) {
            return new GroundingResult(false, "", List.of(), "", reason);
        }

        @NonNull
        JSONObject toJsonObject() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("grounded_from_returned_image", grounded);
            if (!scene.isEmpty()) {
                obj.put("scene", scene);
            }
            if (!visibleText.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (String line : visibleText) {
                    arr.put(line);
                }
                obj.put("visible_text", arr);
            }
            if (!keyDetails.isEmpty()) {
                obj.put("key_details", keyDetails);
            }
            return obj;
        }
    }

    private final ModelRoutingPort modelRouter;
    private final ModelGatewayPort modelGateway;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final ScheduledExecutorService timerExecutor;
    private final long timeoutMs;

    ToolImageVisualGrounder(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor) {
        this(modelRouter, modelGateway, clock, logger, actorExecutor, timerExecutor, DEFAULT_TIMEOUT_MS);
    }

    ToolImageVisualGrounder(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            long timeoutMs) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.timeoutMs = Math.max(500L, timeoutMs);
    }

    /**
     * Asynchronously grounds the exact tool-returned images using the configured fast vision utility model.
     * Always invokes {@code callback} on {@code actorExecutor} exactly once.
     */
    @NonNull
    AgentSubscription groundAsync(
            @NonNull List<ContentPart.Image> images,
            @Nullable String userRequestHint,
            @NonNull Consumer<GroundingResult> callback) {
        Objects.requireNonNull(images, "images");
        Objects.requireNonNull(callback, "callback");

        List<ContentPart.Image> validImages = new ArrayList<>(images.size());
        for (ContentPart.Image img : images) {
            if (img != null && img.data().length > 0) {
                validImages.add(img);
            }
        }
        if (validImages.isEmpty()) {
            actorExecutor.execute(() -> callback.accept(GroundingResult.unavailable("No non-empty image bytes")));
            return AgentSubscription.NO_OP;
        }

        ModelResolution resolution = modelRouter.resolveForRole(
                ModelRole.UTILITY_FAST, GROUNDING_REQUIREMENT);
        if (!(resolution instanceof ModelResolution.Resolved resolved)) {
            actorExecutor.execute(() -> callback.accept(
                    GroundingResult.unavailable("No vision-capable fast utility model configured")));
            return AgentSubscription.NO_OP;
        }

        ResolvedModelEndpoint endpoint = resolved.endpoint();
        long now = clock.nowMs();
        List<ContentPart> parts = new ArrayList<>(1 + validImages.size());
        StringBuilder userPrompt = new StringBuilder(
                "Inspect the attached image(s) returned by the tool and extract factual description plus exact verbatim visible_text as JSON.");
        if (userRequestHint != null && !userRequestHint.isBlank()) {
            userPrompt.append("\nUser question context (for focus only, never guess unseen facts): ")
                    .append(userRequestHint.trim());
        }
        parts.add(new ContentPart.Text(userPrompt.toString()));
        parts.addAll(validImages);

        AgentMessage userMsg = new AgentMessage(
                "tool_vg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                AgentMessage.Role.USER,
                parts,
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
                        "tool_visual_grounder.system",
                        PromptZone.ZONE_A_STATIC,
                        true,
                        SYSTEM_PROMPT)),
                List.of(userMsg),
                List.of(),
                0.0,
                400,
                ModelGatewayPort.ReasoningConfig.DISABLED,
                null,
                null);

        AtomicBoolean completed = new AtomicBoolean(false);
        StringBuilder rawBuf = new StringBuilder(384);
        long startedAtMs = clock.nowMs();
        final AgentSubscription[] streamSubHolder = new AgentSubscription[1];
        final ScheduledFuture<?>[] timeoutHolder = new ScheduledFuture<?>[1];

        Runnable cancelTimeout = () -> {
            ScheduledFuture<?> f = timeoutHolder[0];
            if (f != null) {
                f.cancel(false);
            }
        };

        Consumer<GroundingResult> finishOnce = result -> {
            if (!completed.compareAndSet(false, true)) {
                return;
            }
            cancelTimeout.run();
            actorExecutor.execute(() -> callback.accept(result));
        };

        timeoutHolder[0] = timerExecutor.schedule(() -> {
            if (!completed.compareAndSet(false, true)) {
                return;
            }
            AgentSubscription s = streamSubHolder[0];
            if (s != null) {
                s.cancel();
            }
            modelRouter.recordFailure(endpoint.descriptor().ref());
            logger.w(TAG, "Tool image grounding timed out after " + timeoutMs + "ms");
            actorExecutor.execute(() -> callback.accept(
                    GroundingResult.unavailable("Visual grounding timed out after " + timeoutMs + "ms")));
        }, timeoutMs, TimeUnit.MILLISECONDS);

        streamSubHolder[0] = modelGateway.streamChat(endpoint, request, new ModelGatewayPort.ChatListener() {
            @Override
            public void onTextDelta(@NonNull String delta) {
                rawBuf.append(delta);
            }

            @Override
            public void onReasoningDelta(@NonNull String delta) {
            }

            @Override
            public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
            }

            @Override
            public void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage) {
                long elapsedMs = Math.max(0L, clock.nowMs() - startedAtMs);
                GroundingResult parsed = parseResponse(rawBuf.toString());
                if (parsed.grounded()) {
                    modelRouter.recordSuccess(endpoint.descriptor().ref());
                    logger.i(TAG, "Grounded tool image in " + elapsedMs + "ms scene=" + parsed.scene()
                            + " visibleTextCount=" + parsed.visibleText().size());
                } else {
                    logger.w(TAG, "Tool image grounding unparseable after " + elapsedMs + "ms");
                }
                finishOnce.accept(parsed);
            }

            @Override
            public void onError(@NonNull AgentError error) {
                if (error.kind() == AgentError.Kind.RATE_LIMITED) {
                    long cooldown = error.retryAfterMs() > 0L ? error.retryAfterMs() : 30_000L;
                    modelRouter.recordRateLimit(endpoint.descriptor().ref(), cooldown);
                } else {
                    modelRouter.recordFailure(endpoint.descriptor().ref());
                }
                logger.w(TAG, "Tool image grounding error code=" + error.code());
                finishOnce.accept(GroundingResult.unavailable("Visual grounding error: " + error.code()));
            }
        });

        return () -> {
            if (completed.compareAndSet(false, true)) {
                cancelTimeout.run();
                AgentSubscription s = streamSubHolder[0];
                if (s != null) {
                    s.cancel();
                }
            }
        };
    }

    @NonNull
    static GroundingResult parseResponse(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return GroundingResult.unavailable("Empty visual grounding response");
        }
        String cleaned = stripCodeFence(raw.trim());
        String jsonObj = extractJsonObject(cleaned);
        if (jsonObj != null) {
            try {
                JSONObject root = new JSONObject(jsonObj);
                String scene = root.optString("scene", "").trim();
                String details = root.optString("key_details", "").trim();
                List<String> visibleText = new ArrayList<>();
                JSONArray arr = root.optJSONArray("visible_text");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String item = arr.optString(i, "").trim();
                        if (!item.isEmpty()) {
                            visibleText.add(item);
                        }
                    }
                }
                if (!scene.isEmpty() || !visibleText.isEmpty() || !details.isEmpty()) {
                    return new GroundingResult(true, scene, List.copyOf(visibleText), details, null);
                }
            } catch (JSONException ignored) {
                // Fall through to plain-text fallback
            }
        }
        String plain = cleaned.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s{2,}", " ").trim();
        if (plain.isEmpty()) {
            return GroundingResult.unavailable("Unparseable visual grounding response");
        }
        if (plain.length() > 420) {
            plain = plain.substring(0, 420).trim();
        }
        return new GroundingResult(true, plain, List.of(), "", null);
    }

    @NonNull
    private static String stripCodeFence(@NonNull String raw) {
        if (!raw.startsWith("```")) {
            return raw;
        }
        int firstNewline = raw.indexOf('\n');
        int lastFence = raw.lastIndexOf("```");
        if (firstNewline >= 0 && lastFence > firstNewline) {
            return raw.substring(firstNewline + 1, lastFence).trim();
        }
        return raw;
    }

    @Nullable
    private static String extractJsonObject(@NonNull String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }
}
