package com.yovo.lib_device_skill;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertTrue;

public final class DeviceSkillMarkdownRendererTest {

    @Test
    public void rendersValidSkillMarkdownAndCompactSummary() {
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
                                "拍照",
                                "拍摄一张实时照片",
                                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                                true,
                                12_000L)));

        String md = descriptor.toSkillMarkdown();
        assertTrue(md.startsWith("---\n"));
        assertTrue(md.contains("name: device-test-pendant"));
        assertTrue(md.contains("required_tools:\n  - pendant_take_photo"));
        assertTrue(md.contains("## Operations"));
        assertTrue(md.contains("`pendant_take_photo` [MEDIA_CAPTURE]"));

        String summary = descriptor.toCompactPromptSummary();
        assertTrue(summary.contains("AI 吊坠"));
        assertTrue(summary.contains("pendant_take_photo(MEDIA_CAPTURE)"));
    }
}
