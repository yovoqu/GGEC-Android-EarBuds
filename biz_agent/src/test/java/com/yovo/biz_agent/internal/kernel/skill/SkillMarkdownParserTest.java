package com.yovo.biz_agent.internal.kernel.skill;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.model.agent.Modality;

import org.junit.Test;

import java.util.List;
import java.util.Set;

public final class SkillMarkdownParserTest {

    @Test
    public void parsesFoldedMultilineListsNestedMetadataAndBody() {
        String raw = "\uFEFF---\r\n"
                + "name: meeting-notes-synthesizer\r\n"
                + "description: >\r\n"
                + "  Synthesize transcripts into structured minutes.\r\n"
                + "  Activate when the user asks for meeting summaries.\r\n"
                + "\r\n"
                + "  Includes action items and owners.\r\n"
                + "version: \"1.2.0\" # semantic version\r\n"
                + "license: MIT\r\n"
                + "required_tools:\r\n"
                + "  - memory_search\r\n"
                + "  - calendar_create_event # inline comment\r\n"
                + "allowed_modalities: [TEXT, AUDIO]\r\n"
                + "tags: [productivity, \"notes, summary\", 'work']\r\n"
                + "metadata:\r\n"
                + "  author: platform-team\r\n"
                + "  tier: core\r\n"
                + "---\r\n"
                + "\r\n"
                + "# Meeting Minutes Workflow\r\n"
                + "---\r\n"
                + "Step 1: Collect action items.\r\n";

        SkillMarkdownParser.ParseResult result = SkillMarkdownParser.parse(raw);
        assertTrue("Expected valid parse, got error: " + result.errorMessage(), result.success());
        SkillMarkdownParser.ParsedSkillDocument doc = result.document();
        assertNotNull(doc);

        assertEquals("meeting-notes-synthesizer", doc.name());
        assertEquals(
                "Synthesize transcripts into structured minutes. Activate when the user asks for meeting summaries.\nIncludes action items and owners.",
                doc.description());
        assertEquals("1.2.0", doc.version());
        assertEquals("MIT", doc.license());
        assertEquals(List.of("memory_search", "calendar_create_event"), doc.requiredTools());
        assertEquals(List.of("TEXT", "AUDIO"), doc.allowedModalities());
        assertEquals(List.of("productivity", "notes, summary", "work"), doc.tags());
        assertEquals("platform-team", doc.metadata().get("author"));
        assertEquals("core", doc.metadata().get("tier"));
        assertEquals("# Meeting Minutes Workflow\n---\nStep 1: Collect action items.", doc.bodyMarkdown());
        assertEquals(3, doc.bodyLineCount());
        assertEquals(64, doc.contentHash().length());
        assertNotEquals(doc.contentHash(), SkillMarkdownParser.computeContentHash(raw + " "));
    }

    @Test
    public void parsesLiteralBlockScalarAndMetadataFallbackVersion() {
        String raw = "---\n"
                + "name: doc-writer\n"
                + "description: |\n"
                + "  Line one.\n"
                + "  Line two.\n"
                + "metadata:\n"
                + "  version: 2.0.1\n"
                + "  license: Apache-2.0\n"
                + "---\n"
                + "Body content.\n";

        SkillMarkdownParser.ParseResult result = SkillMarkdownParser.parse(raw);
        assertTrue(result.success());
        assertNotNull(result.document());
        assertEquals("Line one.\nLine two.", result.document().description());
        assertEquals("2.0.1", result.document().version());
        assertEquals("Apache-2.0", result.document().license());
    }

    @Test
    public void rejectsMalformedYamlFrontmatter() {
        assertFalse(SkillMarkdownParser.parse("# No frontmatter at all").success());
        assertFalse(SkillMarkdownParser.parse("---\nname: unclosed\ndescription: missing end").success());
        assertFalse(SkillMarkdownParser.parse("---\nname: bad-quote\ndescription: \"unterminated\n---\nbody").success());
        assertFalse(SkillMarkdownParser.parse("---\nname: bad-array\ndescription: ok\ntags: [a, b\n---\nbody").success());
        assertFalse(SkillMarkdownParser.parse("---\nname: bad-tab\n\tdescription: ok\n---\nbody").success());
        assertFalse(SkillMarkdownParser.parse("---\nname: bad-line\njust-a-naked-token\n---\nbody").success());
        assertFalse(SkillMarkdownParser.parse("---\n- orphan-item\n---\nbody").success());
    }

    @Test
    public void validatorEnforcesSchemaAndWarnsOnLongBodies() {
        // Invalid kebab-case names
        assertInvalidSchema("InvalidName", "Valid description");
        assertInvalidSchema("bad_underscore", "Valid description");
        assertInvalidSchema("-leading-hyphen", "Valid description");
        assertInvalidSchema("double--hyphen", "Valid description");
        assertInvalidSchema("a".repeat(65), "Valid description");

        // Invalid description
        assertInvalidSchema("valid-skill", "");
        assertInvalidSchema("valid-skill", "x".repeat(1025));

        // Valid skill with >500 body lines produces warning but remains valid
        StringBuilder longBody = new StringBuilder();
        for (int i = 0; i < 505; i++) {
            longBody.append("Line ").append(i).append('\n');
        }
        String raw = "---\n"
                + "name: long-guide\n"
                + "description: Comprehensive workflow guide.\n"
                + "allowed_modalities: [text, structured]\n"
                + "---\n"
                + longBody;
        SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(raw);
        assertTrue(parsed.success());
        assertNotNull(parsed.document());

        SkillSchemaValidator.ValidationResult validation = SkillSchemaValidator.validate(
                parsed.document(),
                "long-guide",
                List.of("references/guide.md", "scripts/forbidden.sh", "../escape.txt", "assets/tpl.json"));
        assertTrue(validation.valid());
        assertEquals(Set.of(Modality.TEXT, Modality.STRUCTURED), validation.allowedModalities());
        assertEquals(List.of("references/guide.md", "assets/tpl.json"), validation.sanitizedResourcePaths());
        assertTrue("Expected >500 lines warning",
                validation.warnings().stream().anyMatch(w -> w.contains("500")));
    }

    private static void assertInvalidSchema(String name, String description) {
        String raw = "---\nname: " + name + "\ndescription: \"" + description + "\"\n---\nBody.";
        SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(raw);
        assertTrue("Parser should parse structurally valid YAML for " + name, parsed.success());
        assertNotNull(parsed.document());
        SkillSchemaValidator.ValidationResult validation =
                SkillSchemaValidator.validate(parsed.document(), name, List.of());
        assertFalse("Expected schema rejection for name=" + name, validation.valid());
        assertNotNull(validation.errorMessage());
    }
}
