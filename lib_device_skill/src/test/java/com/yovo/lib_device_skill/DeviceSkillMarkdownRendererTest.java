package com.yovo.lib_device_skill;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertTrue;

public final class DeviceSkillMarkdownRendererTest {

    @Test
    public void rendersValidSkillMarkdownAndCompactSummaryWithHintsAndSchemas() {
        DeviceSkillDescriptor descriptor = new DeviceSkillDescriptor(
                "device-test-pendant",
                "wearable_pendant",
                "AI 吊坠",
                "CG01",
                "穿戴式多模态 AI 吊坠，支持实时画面拍照与状态查询。",
                List.of("拍照识别眼前场景", "查询电量与滑盖状态"),
                List.of("当用户询问眼前看到什么时优先调用拍照。"),
                List.of(
                        DeviceSkillOperation.mediaCapture(
                                "pendant_take_photo",
                                "拍摄照片",
                                "拍摄一张本轮临时实时照片",
                                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                                "{\"type\":\"object\",\"properties\":{\"savedToGallery\":{\"type\":\"boolean\",\"const\":false}}}",
                                "仅采集本轮临时画面供视觉识别，不保存到相册；遇到 CAMERA_COVERED 严禁重试。",
                                true,
                                12_000L)));

        String md = descriptor.toSkillMarkdown();
        assertTrue(md.startsWith("---\n"));
        assertTrue(md.contains("name: device-test-pendant"));
        assertTrue(md.contains("required_tools:\n  - pendant_take_photo"));
        assertTrue(md.contains("## Operations"));
        assertTrue(md.contains("`pendant_take_photo` [MEDIA_CAPTURE]"));
        assertTrue(md.contains("Usage hint: 仅采集本轮临时画面供视觉识别"));
        assertTrue(md.contains("Output schema: `{\"type\":\"object\""));

        String summary = descriptor.toCompactPromptSummary();
        assertTrue(summary.contains("AI 吊坠"));
        assertTrue(summary.contains("pendant_take_photo(MEDIA_CAPTURE)"));
        assertTrue(summary.contains("* pendant_take_photo: 仅采集本轮临时画面供视觉识别"));
        assertTrue(summary.contains("CAMERA_COVERED"));
    }

    @Test
    public void rendersCleanlyWhenDisplayNameAndModelIdAreBlank() {
        DeviceSkillDescriptor descriptor = new DeviceSkillDescriptor(
                "device-ai-pendant",
                "wearable_pendant",
                "",
                "",
                "Wearable AI Pendant summary.",
                List.of(),
                List.of(),
                List.of());

        String md = descriptor.toSkillMarkdown();
        assertTrue(md.contains("description: \"Wearable AI Pendant summary.\""));
        assertTrue(md.contains("# device-ai-pendant\n\n"));

        String summary = descriptor.toCompactPromptSummary();
        assertTrue(summary.startsWith("- device-ai-pendant: Wearable AI Pendant summary."));
    }
}
