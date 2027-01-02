package com.ggec.iot.provider.biz_agent.node;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.port.AiAlbumImageSaver;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInputSchemaContract;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class LocalAlbumToolRegistrarTest {

    private static final ToolInvocationContext CTX =
            new ToolInvocationContext("trace-1", "session-1", "agent.test", "call-1", null);

    private static ToolOutcome awaitOutcome(
            ToolExecutor executor,
            ToolInvocationContext ctx,
            String argsJson) throws Exception {
        CompletableFuture<ToolOutcome> future = new CompletableFuture<>();
        executor.execute(ctx, argsJson, future::complete);
        return future.get(3, TimeUnit.SECONDS);
    }

    @Test
    public void toolSpecUsesCanonicalEnglishSchemaAndExpectedMetadata() {
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        LocalAlbumToolRegistrar registrar = new LocalAlbumToolRegistrar(
                registry,
                (bytes, caption) -> new AiAlbumImageSaver.SaveResult(true, "GGEC", "content://media/1", null));
        try {
            ToolExecutor executor = registrar.buildExecutor();
            ToolSpec spec = executor.spec();

            assertEquals(LocalAlbumToolRegistrar.TOOL_NAME, spec.name());
            assertEquals("保存图片至相册", spec.displayName());
            assertEquals(ToolCategory.PERSONAL_DATA, spec.category());
            assertEquals(ToolExecutionClass.INTERACTIVE_TURN, spec.executionClass());
            assertEquals(ToolRiskTier.TIER_1_STATE_MUTATING, spec.riskTier());
            assertFalse(spec.annotations().readOnly());
            assertFalse(spec.annotations().destructive());
            assertNotNull(spec.outputSchemaJson());

            List<String> violations = ToolInputSchemaContract.findViolations(spec.parametersJsonSchema());
            assertTrue("Input schema must pass canonical validation: " + violations, violations.isEmpty());
        } finally {
            registrar.close();
        }
    }

    @Test
    public void returnsPreconditionErrorWhenNoImageOrUnknownRefId() throws Exception {
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        LocalAlbumToolRegistrar registrar = new LocalAlbumToolRegistrar(
                registry,
                (bytes, caption) -> new AiAlbumImageSaver.SaveResult(true, "GGEC", "content://media/1", null));
        try {
            ToolExecutor executor = registrar.buildExecutor();

            ToolOutcome noImageOutcome = awaitOutcome(executor, CTX, "{}");
            assertTrue(noImageOutcome instanceof ToolOutcome.Failure);
            ToolOutcome.Failure noImage = (ToolOutcome.Failure) noImageOutcome;
            assertEquals("NO_RECENT_IMAGE", noImage.errorCode());
            assertEquals(ToolError.Category.PRECONDITION, noImage.error().category());

            registry.register(CTX.sessionId(), "img_turn_01", new byte[]{1, 2, 3}, "image/jpeg", 1000L);
            ToolOutcome notFoundOutcome = awaitOutcome(executor, CTX, "{\"image_ref_id\":\"img_missing\"}");
            ToolOutcome.Failure notFound = (ToolOutcome.Failure) notFoundOutcome;
            assertEquals("IMAGE_REF_NOT_FOUND", notFound.errorCode());
            assertEquals(ToolError.Category.PRECONDITION, notFound.error().category());

            ToolOutcome badArgsOutcome = awaitOutcome(executor, CTX, "{invalid-json");
            ToolOutcome.Failure badArgs = (ToolOutcome.Failure) badArgsOutcome;
            assertEquals("INVALID_ARGUMENTS", badArgs.errorCode());
            assertEquals(ToolError.Category.VALIDATION, badArgs.error().category());

            ToolOutcome unknownPropOutcome = awaitOutcome(executor, CTX, "{\"caption\":\"ok\",\"unknown_prop\":true}");
            ToolOutcome.Failure unknownProp = (ToolOutcome.Failure) unknownPropOutcome;
            assertEquals("INVALID_ARGUMENTS", unknownProp.errorCode());
            assertEquals(ToolError.Category.VALIDATION, unknownProp.error().category());
        } finally {
            registrar.close();
        }
    }

    @Test
    public void savesExplicitOrLatestImageAsynchronouslyOffCallerThread() throws Exception {
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        byte[] firstBytes = new byte[]{1, 2, 3};
        byte[] latestBytes = new byte[]{9, 8, 7, 6};
        registry.register(CTX.sessionId(), "img_turn_01", firstBytes, "image/jpeg", 1000L);
        registry.register(CTX.sessionId(), "img_turn_02", latestBytes, "image/jpeg", 2000L);

        String callerThreadName = Thread.currentThread().getName();
        AtomicReference<String> saverThreadName = new AtomicReference<>();
        AtomicReference<byte[]> savedBytes = new AtomicReference<>();
        AtomicReference<String> savedCaption = new AtomicReference<>();
        LocalAlbumToolRegistrar registrar = new LocalAlbumToolRegistrar(registry, (bytes, caption) -> {
            saverThreadName.set(Thread.currentThread().getName());
            savedBytes.set(bytes);
            savedCaption.set(caption);
            return new AiAlbumImageSaver.SaveResult(true, "GGEC", "content://media/external/images/media/42", null);
        });
        try {
            ToolExecutor executor = registrar.buildExecutor();

            // Explicit image_ref_id + caption
            ToolOutcome explicitOutcome = awaitOutcome(
                    executor, CTX, "{\"image_ref_id\":\"img_turn_01\",\"caption\":\"coffee_machine\"}");
            assertTrue(explicitOutcome instanceof ToolOutcome.Respond);
            ToolOutcome.Respond explicitRespond = (ToolOutcome.Respond) explicitOutcome;
            assertArrayEquals(firstBytes, savedBytes.get());
            assertEquals("coffee_machine", savedCaption.get());
            assertNotEquals("Album save must execute off the tool dispatch thread",
                    callerThreadName, saverThreadName.get());
            assertEquals("已保存至系统相册「GGEC」", explicitRespond.displaySummary());

            JSONObject explicitJson = new JSONObject(explicitRespond.resultJson());
            assertTrue(explicitJson.getBoolean("saved"));
            assertEquals("img_turn_01", explicitJson.getString("image_ref_id"));
            assertEquals("GGEC", explicitJson.getString("album_name"));
            assertEquals("content://media/external/images/media/42", explicitJson.getString("media_uri"));

            // Omitting image_ref_id saves latest()
            ToolOutcome latestOutcome = awaitOutcome(executor, CTX, "{}");
            assertTrue(latestOutcome instanceof ToolOutcome.Respond);
            ToolOutcome.Respond latestRespond = (ToolOutcome.Respond) latestOutcome;
            assertArrayEquals(latestBytes, savedBytes.get());
            JSONObject latestJson = new JSONObject(latestRespond.resultJson());
            assertEquals("img_turn_02", latestJson.getString("image_ref_id"));
        } finally {
            registrar.close();
        }
    }

    @Test
    public void returnsInternalFailureWhenAlbumSaverFails() throws Exception {
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        registry.register(CTX.sessionId(), "img_turn_01", new byte[]{1, 2}, "image/jpeg", 1000L);

        LocalAlbumToolRegistrar registrar = new LocalAlbumToolRegistrar(
                registry,
                (bytes, caption) -> new AiAlbumImageSaver.SaveResult(false, "GGEC", null, "Disk full"));
        try {
            ToolExecutor executor = registrar.buildExecutor();

            ToolOutcome outcome = awaitOutcome(executor, CTX, "{\"image_ref_id\":\"img_turn_01\"}");
            assertTrue(outcome instanceof ToolOutcome.Failure);
            ToolOutcome.Failure failure = (ToolOutcome.Failure) outcome;
            assertEquals("ALBUM_SAVE_FAILED", failure.errorCode());
            assertEquals(ToolError.Category.INTERNAL, failure.error().category());
        } finally {
            registrar.close();
        }
    }

    @Test
    public void preventsCrossSessionPhotoLeaksAndRespectsCancellationToken() throws Exception {
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        registry.register("session-other", "img_secret", new byte[]{7, 8, 9}, "image/jpeg", 1000L);

        AtomicBoolean saverInvoked = new AtomicBoolean(false);
        LocalAlbumToolRegistrar registrar = new LocalAlbumToolRegistrar(registry, (bytes, caption) -> {
            saverInvoked.set(true);
            return new AiAlbumImageSaver.SaveResult(true, "GGEC", "content://media/99", null);
        });
        try {
            ToolExecutor executor = registrar.buildExecutor();

            // Session-1 cannot see or save session-other's image via explicit ID or latest()
            ToolOutcome refOutcome = awaitOutcome(executor, CTX, "{\"image_ref_id\":\"img_secret\"}");
            assertTrue(refOutcome instanceof ToolOutcome.Failure);
            assertEquals("IMAGE_REF_NOT_FOUND", ((ToolOutcome.Failure) refOutcome).errorCode());

            ToolOutcome latestOutcome = awaitOutcome(executor, CTX, "{}");
            assertTrue(latestOutcome instanceof ToolOutcome.Failure);
            assertEquals("NO_RECENT_IMAGE", ((ToolOutcome.Failure) latestOutcome).errorCode());
            assertFalse(saverInvoked.get());

            // Cancelled token stops execution before MediaStore write even when session has an image
            registry.register(CTX.sessionId(), "img_own", new byte[]{1, 2, 3}, "image/jpeg", 2000L);
            ToolInvocationContext.CancellationToken token = new ToolInvocationContext.CancellationToken();
            token.cancel();
            ToolInvocationContext cancelledCtx = new ToolInvocationContext(
                    "trace-c", CTX.sessionId(), "agent.test", "call-c", null, 0, token);
            ToolOutcome cancelledOutcome = awaitOutcome(executor, cancelledCtx, "{\"image_ref_id\":\"img_own\"}");
            assertTrue(cancelledOutcome instanceof ToolOutcome.Failure);
            assertEquals("CANCELLED", ((ToolOutcome.Failure) cancelledOutcome).errorCode());
            assertFalse("Album saver must not be invoked after cancellation", saverInvoked.get());
        } finally {
            registrar.close();
        }
    }
}
