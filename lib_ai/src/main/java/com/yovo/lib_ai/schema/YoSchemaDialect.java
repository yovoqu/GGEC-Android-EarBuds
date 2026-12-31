package com.yovo.lib_ai.schema;

/**
 * 各大模型协议在线缆层（Wire）对 JSON Schema 的方言规范。
 *
 * <p>上层工具或结构化输出只需表达标准 JSON Schema，由 {@link YoJsonSchema}
 * 在协议编码出口按目标方言确定性编译，避免把单家厂商的 Schema 限制泄漏到业务或内核层。</p>
 */
public enum YoSchemaDialect {

    /**
     * OpenAI Function Calling 方言（Chat Completions / Responses / Realtime GA &amp; Beta /
     * Qwen Omni-Realtime）。
     *
     * <p>硬约束：顶层必须为 {@code type="object"}，顶层禁止出现
     * {@code oneOf}/{@code anyOf}/{@code allOf}/{@code enum}/{@code const}/{@code not}。</p>
     */
    OPENAI_FUNCTION,

    /**
     * OpenAI 结构化输出方言（Chat {@code response_format.json_schema.schema} 与
     * Responses {@code text.format.schema}）。
     */
    OPENAI_STRUCTURED_OUTPUT,

    /**
     * Anthropic Messages 工具入参方言（{@code tools[].input_schema}）。
     *
     * <p>硬约束：顶层必须为 {@code type="object"}，不含顶层组合/枚举关键字。</p>
     */
    ANTHROPIC_TOOL,

    /**
     * Anthropic Messages 结构化输出方言（{@code output_config.format.schema}）。
     */
    ANTHROPIC_STRUCTURED_OUTPUT,

    /**
     * Google Gemini OpenAPI 3.0 Protobuf {@code Schema} 方言（GenerateContent / Gemini Live
     * {@code functionDeclarations[].parameters} 与 {@code generationConfig.responseSchema}）。
     *
     * <p>硬约束：仅接受 Gemini Proto 白名单字段（剔除 {@code additionalProperties}、{@code const}、
     * {@code oneOf}/{@code allOf}/{@code not}、{@code $schema}/{@code $defs}/{@code $ref}），
     * {@code type} 统一大写，联合可空类型转换为 {@code nullable: true}。</p>
     */
    GEMINI_SCHEMA
}
