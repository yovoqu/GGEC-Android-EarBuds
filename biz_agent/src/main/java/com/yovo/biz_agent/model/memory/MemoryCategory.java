package com.yovo.biz_agent.model.memory;

/** 语义与程序性记忆分类。 */
public enum MemoryCategory {
    PROFILE,
    PREFERENCE,
    FACT,
    EVENT,
    RULE,
    /** 程序性记忆：从用户纠错与习惯中提炼的可执行行为约束。 */
    PROCEDURAL
}
