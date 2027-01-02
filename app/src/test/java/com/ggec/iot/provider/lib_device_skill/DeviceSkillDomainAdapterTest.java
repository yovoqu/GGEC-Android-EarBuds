package com.ggec.iot.provider.lib_device_skill;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiToolError;
import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;
import com.yovo.lib_device_skill.DeviceSkill;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillError;
import com.yovo.lib_device_skill.DeviceSkillMediaAttachment;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class DeviceSkillDomainAdapterTest {

    @Test
    public void forwardsOperationMetadataAttachmentsGuidanceAndStructuredErrors() {
        DeviceSkillOperation photoOp = DeviceSkillOperation.mediaCapture(
                "pendant_take_photo",
                "拍摄照片",
                "Take a photo",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                "{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}}}",
                "Call when user asks what is in front of them.",
                true,
                12_000L);
        DeviceSkillOperation infoOp = DeviceSkillOperation.readOnly(
                "pendant_get_device_info",
                "查询吊坠状态",
                "Get pendant status",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                "{\"type\":\"object\",\"properties\":{\"battery\":{\"type\":\"integer\"}}}",
                "Read battery and shutter state.");

        DeviceSkillDescriptor descriptor = new DeviceSkillDescriptor(
                "skill.pendant", "wearable", "AI 吊坠", "p1",
                "Wearable AI pendant", List.of("Camera"), List.of("Use take photo"),
                List.of(photoOp, infoOp));

        byte[] jpeg = new byte[]{1, 2, 3, 4};
        DeviceSkill rawSkill = new DeviceSkill() {
            @Override
            public DeviceSkillDescriptor describe() {
                return descriptor;
            }

            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public void execute(String operationName, String argumentsJson, Consumer<DeviceSkillResult> callback) {
                if ("pendant_take_photo".equals(operationName)) {
                    callback.accept(DeviceSkillResult.okWithAttachments(
                            "{\"ok\":true}",
                            List.of(new DeviceSkillMediaAttachment(
                                    "image/jpeg", jpeg, 1234L, true, "front view", "ref_pendant_01")),
                            "Answer based only on this image.",
                            "已拍摄照片"));
                } else {
                    callback.accept(DeviceSkillResult.error(DeviceSkillError.precondition(
                            "CAMERA_COVERED",
                            "Camera shutter is closed.",
                            "Tell the user to slide open the shutter.")));
                }
            }
        };

        DomainDeviceSkill adapted = DeviceSkillDomainAdapter.adapt(rawSkill);
        DomainDeviceSkill.Snapshot snapshot = adapted.describe();

        assertEquals(2, snapshot.operations().size());
        AiToolSpec adaptedPhoto = snapshot.operations().get(0);
        assertEquals("拍摄照片", adaptedPhoto.displayName());
        assertEquals("{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}}}",
                adaptedPhoto.outputSchemaJson());
        assertFalse(adaptedPhoto.retryableOnTransient());

        AiToolSpec adaptedInfo = snapshot.operations().get(1);
        assertEquals("查询吊坠状态", adaptedInfo.displayName());
        assertTrue(adaptedInfo.retryableOnTransient());

        AtomicReference<AiToolResult> okRef = new AtomicReference<>();
        adapted.execute("pendant_take_photo", "{}", okRef::set);
        AiToolResult okResult = okRef.get();
        assertNotNull(okResult);
        assertTrue(okResult.ok());
        assertEquals("Answer based only on this image.", okResult.modelGuidance());
        assertEquals("已拍摄照片", okResult.displaySummary());
        assertEquals(1, okResult.mediaAttachments().size());
        assertArrayEquals(jpeg, okResult.mediaAttachments().get(0).bytes());
        assertTrue(okResult.mediaAttachments().get(0).persisted());
        assertEquals("front view", okResult.mediaAttachments().get(0).caption());
        assertEquals("ref_pendant_01", okResult.mediaAttachments().get(0).mediaRefId());

        AtomicReference<AiToolResult> errRef = new AtomicReference<>();
        adapted.execute("pendant_get_device_info", "{}", errRef::set);
        AiToolResult errResult = errRef.get();
        assertNotNull(errResult);
        assertFalse(errResult.ok());
        assertNotNull(errResult.error());
        assertEquals("CAMERA_COVERED", errResult.error().code());
        assertEquals(AiToolError.Category.PRECONDITION, errResult.error().category());
        assertFalse(errResult.error().retryable());
        assertEquals("Tell the user to slide open the shutter.", errResult.error().recoveryGuidance());
    }
}
