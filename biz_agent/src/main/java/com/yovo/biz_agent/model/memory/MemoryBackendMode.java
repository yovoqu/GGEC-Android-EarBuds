package com.yovo.biz_agent.model.memory;

/** 双引擎记忆模式枚举（SDK 同时支持 DOCUMENT_VAULT 与 SQLITE_HYBRID；宿主按需择一或禁用）。 */
public enum MemoryBackendMode {
    /** 本地文档记忆系统（Markdown + YAML Frontmatter + WAL + BM25 + Backlinks）。 */
    DOCUMENT_VAULT,
    /** 本地 SQLite 混合记忆系统（WAL + FTS5 + Vector + KG）。 */
    SQLITE_HYBRID,
    /** 禁用记忆持久化与检索（无痕模式）。 */
    DISABLED
}
