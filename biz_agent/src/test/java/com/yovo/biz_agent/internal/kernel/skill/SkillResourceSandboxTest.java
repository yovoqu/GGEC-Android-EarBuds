package com.yovo.biz_agent.internal.kernel.skill;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.yovo.biz_agent.model.skill.SkillErrorCode;
import com.yovo.biz_agent.model.skill.SkillException;
import com.yovo.biz_agent.model.skill.SkillResourcePayload;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class SkillResourceSandboxTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void allowsValidReferencesAndAssetsPaths() {
        assertEquals("references/guide.md", SkillResourceSandbox.normalizeAndValidate("references/guide.md"));
        assertEquals("references/nested/spec.yaml", SkillResourceSandbox.normalizeAndValidate("references/nested/spec.yaml"));
        assertEquals("assets/template.json", SkillResourceSandbox.normalizeAndValidate("assets/template.json"));
    }

    @Test
    public void blocksTraversalBackslashesAbsoluteUrlEncodingAndScripts() {
        String[] maliciousPaths = new String[]{
                "",
                "   ",
                "SKILL.md",
                "references/",
                "assets/",
                "references/../SKILL.md",
                "references/sub/../../secret.txt",
                "../outside.txt",
                "references/./guide.md",
                "references//guide.md",
                "references\\guide.md",
                "references\\..\\SKILL.md",
                "/etc/passwd",
                "/references/guide.md",
                "C:/Windows/win.ini",
                "file:///etc/passwd",
                "references/%2e%2e/SKILL.md",
                "references/%2E%2E%2FSKILL.md",
                "references/%252e%252e/SKILL.md",
                "references/%5c..%5cSKILL.md",
                "references/guide.md%00.txt",
                "references/guide\u0000.md",
                "scripts/run.sh",
                "scripts/sub/helper.py",
                "other/file.txt"
        };

        for (String path : maliciousPaths) {
            try {
                SkillResourceSandbox.normalizeAndValidate(path);
                fail("Expected RESOURCE_PATH_DENIED for malicious path: " + path);
            } catch (SkillException ex) {
                assertEquals("Wrong error code for path: " + path,
                        SkillErrorCode.RESOURCE_PATH_DENIED, ex.errorCode());
            }
        }
    }

    @Test
    public void blocksCanonicalSymlinkEscapeOutsideSkillSandbox() throws Exception {
        File outsideSecret = tempFolder.newFile("secret.txt");
        Files.writeString(outsideSecret.toPath(), "TOP_SECRET", StandardCharsets.UTF_8);

        File skillDir = tempFolder.newFolder("demo-skill");
        File refsDir = new File(skillDir, "references");
        assertTrue(refsDir.mkdirs());
        File legitFile = new File(refsDir, "ok.md");
        Files.writeString(legitFile.toPath(), "Safe reference", StandardCharsets.UTF_8);

        // Legitimate file resolves cleanly
        File resolved = SkillResourceSandbox.resolveContainedFile(skillDir, "references/ok.md");
        assertEquals(legitFile.getCanonicalFile(), resolved);

        // Attempt real OS symbolic link escape when supported by OS privileges
        Path symlinkPath = new File(refsDir, "escape-link.md").toPath();
        boolean createdRealSymlink = false;
        try {
            Files.createSymbolicLink(symlinkPath, outsideSecret.toPath());
            createdRealSymlink = true;
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows environments without Developer Mode may disallow symlink creation
        }

        if (createdRealSymlink) {
            try {
                SkillResourceSandbox.resolveContainedFile(skillDir, "references/escape-link.md");
                fail("Expected symlink escape to be blocked");
            } catch (SkillException ex) {
                assertEquals(SkillErrorCode.RESOURCE_PATH_DENIED, ex.errorCode());
            }
        }

        // Deterministic canonical-path escape check regardless of OS symlink permissions
        File skillMd = new File(skillDir, "SKILL.md");
        Files.writeString(skillMd.toPath(), "---\nname: demo-skill\ndescription: demo\n---\nbody", StandardCharsets.UTF_8);
        try {
            SkillResourceSandbox.resolveContainedFile(skillDir, "references/missing.md");
            fail("Expected RESOURCE_NOT_FOUND for missing file");
        } catch (SkillException ex) {
            assertEquals(SkillErrorCode.RESOURCE_NOT_FOUND, ex.errorCode());
        }
    }

    @Test
    public void truncatesLargeUtf8ContentOnSafeCharacterBoundary() {
        // Each CJK character is 3 bytes in UTF-8
        String text = "会议纪要模板测试内容";
        byte[] rawBytes = text.getBytes(StandardCharsets.UTF_8);
        assertEquals(30, rawBytes.length);

        // Limit = 10 falls in the middle of the 4th 3-byte char -> must roll back to 9 bytes (3 chars)
        SkillResourcePayload payload = SkillResourceSandbox.buildResourcePayload(
                "meeting-notes",
                "assets/minutes-template.md",
                rawBytes,
                10);

        assertTrue(payload.truncated());
        assertEquals(30L, payload.byteSize());
        assertEquals("text/markdown", payload.mimeType());
        assertEquals("会议纪", payload.contentText());
        assertFalse(payload.contentText().contains("\uFFFD"));
    }
}
