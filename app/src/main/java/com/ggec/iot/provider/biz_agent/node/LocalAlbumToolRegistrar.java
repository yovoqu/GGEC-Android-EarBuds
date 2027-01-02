package com.ggec.iot.provider.biz_agent.node;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AiAlbumImageSaver;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ExtensionApi;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * 宿主本机相册工具注册器（{@code host.local_media} / {@code save_image_to_album}）：
 * <p>严格与视觉采集工具 {@code get_camera_image} 正交解耦：仅在用户明确要求保存/拍照留念时由 Agent 调用，
 * 通过 {@link SessionImageRefRegistry} 按 {@code image_ref_id} 零 Base64 取出原始图像，并经注入的
 * {@link AiAlbumImageSaver} 落盘至系统相册。</p>
 */
public final class LocalAlbumToolRegistrar {

    public static final String OWNER_ID = "host.local_media";
    public static final String TOOL_NAME = "save_image_to_album";
    public static final String DISPLAY_NAME = "保存图片至相册";
    private static final long TIMEOUT_MS = 10_000L;

    public static final String DESCRIPTION =
            "Save an image already acquired in the current session to the user's phone photo album. "
                    + "Call this ONLY when the user explicitly asks to take/save/keep a photo. "
                    + "If no recent camera frame exists yet, call get_camera_image first, "
                    + "then call save_image_to_album with its image_ref_id.";

    public static final String INPUT_SCHEMA_JSON = """
            {
              "type": "object",
              "properties": {
                "image_ref_id": {
                  "type": "string",
                  "description": "The image_ref_id returned by a prior get_camera_image call in this session. Omit to save the most recently acquired camera image."
                },
                "caption": {
                  "type": "string",
                  "description": "Optional short English label used in metadata or filename suffix."
                }
              },
              "additionalProperties": false
            }""";

    public static final String OUTPUT_SCHEMA_JSON = """
            {
              "type": "object",
              "properties": {
                "saved": { "type": "boolean" },
                "image_ref_id": { "type": "string" },
                "album_name": { "type": "string" },
                "media_uri": { "type": "string" }
              },
              "required": ["saved", "image_ref_id", "album_name"],
              "additionalProperties": false
            }""";

    private final SessionImageRefRegistry imageRefRegistry;
    private final AiAlbumImageSaver albumSaver;
    private final Executor ioExecutor;
    @Nullable
    private final ExecutorService ownedExecutor;

    public LocalAlbumToolRegistrar(
            @NonNull SessionImageRefRegistry imageRefRegistry,
            @NonNull AiAlbumImageSaver albumSaver) {
        this(imageRefRegistry, albumSaver, createDefaultIoExecutor(), true);
    }

    LocalAlbumToolRegistrar(
            @NonNull SessionImageRefRegistry imageRefRegistry,
            @NonNull AiAlbumImageSaver albumSaver,
            @NonNull Executor ioExecutor) {
        this(imageRefRegistry, albumSaver, ioExecutor, false);
    }

    private LocalAlbumToolRegistrar(
            @NonNull SessionImageRefRegistry imageRefRegistry,
            @NonNull AiAlbumImageSaver albumSaver,
            @NonNull Executor ioExecutor,
            boolean ownsExecutor) {
        this.imageRefRegistry = Objects.requireNonNull(imageRefRegistry, "imageRefRegistry");
        this.albumSaver = Objects.requireNonNull(albumSaver, "albumSaver");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.ownedExecutor = (ownsExecutor && ioExecutor instanceof ExecutorService svc) ? svc : null;
    }

    @NonNull
    private static ExecutorService createDefaultIoExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "LocalAlbumSaveIO");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void close() {
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
    }

    @NonNull
    public AgentSubscription register(@NonNull ExtensionApi extensions) {
        Objects.requireNonNull(extensions, "extensions");
        return extensions.registerTools(OWNER_ID, List.of(buildExecutor()));
    }

    @NonNull
    public ToolExecutor buildExecutor() {
        ToolSpec spec = new ToolSpec(
                TOOL_NAME,
                DESCRIPTION,
                INPUT_SCHEMA_JSON,
                ToolCategory.PERSONAL_DATA,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                TIMEOUT_MS,
                Set.of(ModelCapability.TOOL_CALLING),
                DISPLAY_NAME,
                OUTPUT_SCHEMA_JSON,
                false);
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                executeAsync(context, argumentsJson, callback);
            }
        };
    }

    private void executeAsync(
            @NonNull ToolInvocationContext context,
            @Nullable String argumentsJson,
            @NonNull Consumer<ToolOutcome> callback) {
        if (context.isCancelled()) {
            callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                    "CANCELLED",
                    "Tool execution was cancelled before saving image.")));
            return;
        }
        String requestedRefId = null;
        String caption = null;
        if (argumentsJson != null && !argumentsJson.isBlank()) {
            try {
                JSONObject args = new JSONObject(argumentsJson);
                Iterator<String> keys = args.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (!"image_ref_id".equals(key) && !"caption".equals(key)) {
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS",
                                "Unknown argument '" + key + "'. Allowed properties: image_ref_id, caption.")));
                        return;
                    }
                }
                if (args.has("image_ref_id") && !args.isNull("image_ref_id")) {
                    Object rawRef = args.opt("image_ref_id");
                    if (!(rawRef instanceof String refStr)) {
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS",
                                "Parameter 'image_ref_id' must be a string.")));
                        return;
                    }
                    if (!refStr.isBlank()) {
                        requestedRefId = refStr.trim();
                    }
                }
                if (args.has("caption") && !args.isNull("caption")) {
                    Object rawCaption = args.opt("caption");
                    if (!(rawCaption instanceof String captionStr)) {
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS",
                                "Parameter 'caption' must be a string.")));
                        return;
                    }
                    if (!captionStr.isBlank()) {
                        caption = captionStr.trim();
                    }
                }
            } catch (JSONException ex) {
                callback.accept(new ToolOutcome.Failure(ToolError.validation(
                        "INVALID_ARGUMENTS",
                        "Tool arguments must be a valid JSON object: " + ex.getMessage())));
                return;
            }
        }

        String sessionId = context.sessionId();
        SessionImageRefRegistry.Entry entry;
        if (requestedRefId != null) {
            entry = imageRefRegistry.get(sessionId, requestedRefId);
            if (entry == null) {
                callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                        "IMAGE_REF_NOT_FOUND",
                        "No acquired image found in this session for image_ref_id '" + requestedRefId + "'.",
                        "Call get_camera_image first to acquire a fresh frame, then call save_image_to_album with its image_ref_id.")));
                return;
            }
        } else {
            entry = imageRefRegistry.latest(sessionId);
            if (entry == null) {
                callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                        "NO_RECENT_IMAGE",
                        "No camera image has been acquired in this session yet.",
                        "Call get_camera_image first to acquire a camera frame, then call save_image_to_album.")));
                return;
            }
        }

        if (context.isCancelled()) {
            callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                    "CANCELLED",
                    "Tool execution was cancelled before writing to phone album.")));
            return;
        }

        final String finalCaption = caption;
        final SessionImageRefRegistry.Entry targetEntry = entry;
        try {
            ioExecutor.execute(() -> callback.accept(saveEntryToAlbum(context, targetEntry, finalCaption)));
        } catch (RejectedExecutionException ex) {
            callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                    "CANCELLED",
                    "Local album IO executor is closed.")));
        }
    }

    @NonNull
    private ToolOutcome saveEntryToAlbum(
            @NonNull ToolInvocationContext context,
            @NonNull SessionImageRefRegistry.Entry entry,
            @Nullable String caption) {
        if (context.isCancelled()) {
            return new ToolOutcome.Failure(ToolError.precondition(
                    "CANCELLED",
                    "Tool execution was cancelled before writing to phone album."));
        }

        AiAlbumImageSaver.SaveResult saveResult;
        try {
            saveResult = albumSaver.saveJpeg(entry.bytes(), caption);
        } catch (RuntimeException ex) {
            String reason = ex.getMessage() != null && !ex.getMessage().isBlank()
                    ? ex.getMessage()
                    : ex.getClass().getSimpleName();
            return new ToolOutcome.Failure(ToolError.internal(
                    "ALBUM_SAVE_FAILED",
                    "Failed to save image to phone album: " + reason,
                    "Inform the user concisely that saving the photo failed."));
        }

        if (!saveResult.saved()) {
            String reason = saveResult.errorReason() != null && !saveResult.errorReason().isBlank()
                    ? saveResult.errorReason()
                    : "Unknown album storage error";
            return new ToolOutcome.Failure(ToolError.internal(
                    "ALBUM_SAVE_FAILED",
                    "Failed to save image to phone album: " + reason,
                    "Inform the user concisely that saving the photo to the album failed."));
        }

        JSONObject output = new JSONObject();
        try {
            output.put("saved", true);
            output.put("image_ref_id", entry.imageRefId());
            output.put("album_name", saveResult.albumName());
            if (saveResult.mediaUri() != null && !saveResult.mediaUri().isBlank()) {
                output.put("media_uri", saveResult.mediaUri());
            }
        } catch (JSONException impossible) {
            throw new IllegalStateException("Failed to encode save_image_to_album output", impossible);
        }

        String displaySummary = "已保存至系统相册「" + saveResult.albumName() + "」";
        String modelGuidance = "Image saved to the user's phone album (" + saveResult.albumName()
                + "). Confirm briefly in the user's language.";
        return new ToolOutcome.Respond(output.toString(), List.of(), modelGuidance, displaySummary);
    }
}
