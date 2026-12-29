# 04 技能引擎（Skill Engine）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.skill`）  
> **标准对齐**：`agentskills.io` `SKILL.md` 开放标准 + 三阶渐进式披露 + 程序性技能自演进闭环

---

## 一、模块定位与职责边界

技能引擎是平台内**唯一**的可发现、可激活、可演进程序性知识（SOP / 工作流指南 / 领域能力包）中心，严格区分于原子可执行的 Tool：

- **Tool**（引擎 05）解决“能调用什么动作”（原子 RPC / 函数 Schema）；
- **Skill**（引擎 04）解决“按什么最佳实践与多步流程完成一类任务”（`SKILL.md` 指南 + `references/` + `assets/`）。
- **单一真相源**：内置资产技能、插件自带技能、MCP Prompt 桥接技能、用户本地导入技能、夜间 Dreaming 提炼技能以及**热插拔 Device Node 动态技能**，全部统一汇入 `SkillEngineImpl`。

---

## 二、总体分层架构图

```mermaid
flowchart TB
    subgraph L4_API["对外接口与内置自省工具"]
        SApi["SkillApi\nlistSkills / inspectSkill / enable / disable / reload / registerSource"]
        STools["内置技能工具 (经 ToolPort 注册)\nactivate_skill(name) | read_skill_resource(name, relPath)"]
    end

    subgraph L3_ENGINE["统一技能生命周期引擎 (SkillEngineImpl)"]
        Catalog["SkillCatalog & PrecedenceResolver\n6 级优先级仲裁与热变更监听"]
        Activator["SessionSkillActivator\n按会话维护有序追加激活集合 (保护 Zone B 缓存)"]
        Compat["SkillCompatibilityGuard\n统一校验 required_tools + allowed_modalities + Agent ToolPolicy"]
        Sandbox["SkillResourceSandbox\n规范化路径 + 统一 toRealPath() 符号链接逃逸防护"]
    end

    subgraph L2_PARSER["解析与校验层"]
        Scanner["MultiRootSkillScanner\n增量内容哈希扫描 + 变更 Diff"]
        Parser["SkillMarkdownParser\n纯 Java YAML Frontmatter 解析 + 正文延迟加载 (Lazy Body)"]
        Validator["SkillSchemaValidator\n校验 kebab-case name / description / required_tools / allowed_modalities"]
    end

    subgraph L1_SOURCES["6 级优先级多根技能源 (SkillSource SPI)"]
        S6["6. HOST_DYNAMIC_NODE (rank 60)\n连接中的穿戴/外部设备动态 SKILL.md"]
        S5["5. HOST_WORKSPACE (rank 50)\n宿主工程或场景级覆盖技能"]
        S4["4. USER_LOCAL (rank 40)\n用户导入与 Dreaming 提炼的个人技能库"]
        S3["3. MCP_PROMPT_BRIDGE (rank 30)\nMCP Server prompts/list 桥接的只读技能"]
        S2["2. AGENT_PLUGIN (rank 20)\nAgent 插件随包附带的领域技能"]
        S1["1. BUILTIN_ASSETS (rank 10)\n平台内置预置技能 (Android Assets)"]
    end

    subgraph L0_CONSUMERS["跨引擎消费端口"]
        Ctx["ContextPort (Zone A 渲染 L1 目录 / Zone B 追加 L2 正文)"]
        Tool["ToolPort (订阅工具目录变化 -> 重评可用性)"]
    end

    SApi --> Catalog
    STools --> Activator
    STools --> Sandbox
    Catalog --> Compat
    Catalog --> Scanner --> Parser --> Validator
    Scanner --> S6 & S5 & S4 & S3 & S2 & S1
    Catalog --> Ctx
    Activator --> Ctx
    Tool --> Compat
    STools --> Tool
```

---

## 三、核心状态机：单技能生命周期 FSM（`SkillLifecycleState`）

```mermaid
stateDiagram-v2
    [*] --> DISCOVERED : MultiRootSkillScanner 扫描到 SKILL.md

    DISCOVERED --> INVALID : Frontmatter 缺失必填项 / YAML 非法 / 名称非法
    DISCOVERED --> INDEXED : Schema 校验通过 (仅常驻加载 L1 元数据)

    INDEXED --> SHADOWED : 存在更高优先级 SkillSource 的同名技能
    INDEXED --> UNAVAILABLE : required_tools 缺失 或 allowed_modalities 不匹配
    INDEXED --> DISABLED : 用户或策略显式禁用
    INDEXED --> AVAILABLE : 全部依赖满足且启用 -> 进入对应 Agent 的 Zone A L1 索引

    UNAVAILABLE --> AVAILABLE : Device Node 上线 / MCP Server 连接补齐工具
    AVAILABLE --> UNAVAILABLE : 依赖工具下线或设备断开
    AVAILABLE --> DISABLED : 用户禁用
    DISABLED --> AVAILABLE : 用户重新启用

    AVAILABLE --> ACTIVATED : 会话中调用 activate_skill(name) -> 懒加载 L2 正文追加至 Zone B
    ACTIVATED --> RESOURCE_LOADED : 调用 read_skill_resource(name, relPath) -> 沙箱校验后加载 L3
    RESOURCE_LOADED --> ACTIVATED : 资源内容已注入当前回合
    ACTIVATED --> AVAILABLE : 会话结束或显式卸载

    AVAILABLE --> DISCOVERED : 检测到文件哈希变更或动态源触发 onSourceChanged()
    INVALID --> DISCOVERED : 修正后重扫
```

---

## 四、三阶渐进式披露、安全与一致性不变量

1. **发现与激活判据严格一致**：`listAvailableForAgent(agentContext)` 与 `activate(sessionId, agentContext, skillName)` 共用同一纯函数 `SkillCompatibilityGuard.evaluate(manifest, agentContext)`，同时校验：
   - `manifest.requiredTools()` 必须全部存在于 **该 Agent 当前策略可见** 的工具集合中；
   - `manifest.allowedModalities()` 与当前会话/模型支持的模态存在非空交集。
2. **三阶 Token 经济学**：
   - **Level 1（Zone A）**：每技能仅占 `name` + `description`（约 30–80 tokens），常驻缓存；
   - **Level 2（Zone B）**：经 `activate_skill(name)` 懒加载正文，严格按激活时间顺序**追加**至 Zone B（重复激活幂等返回，绝不重排破坏缓存）；
   - **Level 3（按需）**：经 `read_skill_resource(name, relPath)` 读取 `references/` 或 `assets/`，超长文件自动走 `ArtifactSpillStore`。
3. **统一符号链接安全沙箱**：`scan()`、`loadBody()` 与 `loadResource()` 全部统一使用 `Path.toRealPath()` 校验真实规范路径严格位于 `<skillRoot>/(references|assets)/` 子目录内，严防 `..` 与符号链接逃逸。
4. **Android 端零裸脚本执行**：`scripts/` 仅作说明元数据，禁止裸 Shell 执行；任何可执行动作必须映射为经 `ToolPort` 治理的显式工具。
5. **动态节点按变更事件增量更新**：`HOST_DYNAMIC_NODE` 仅在设备连接、断连或能力清单真实发生哈希变化时调用 `SkillSource.notifyChanged()`，实现毫秒级上下线与零无效抖动。

---

## 五、核心 Java 21 接口契约

```java
package com.yovo.biz_agent.model.skill;

public enum SkillSourcePriority {
    BUILTIN_ASSETS(10),
    AGENT_PLUGIN(20),
    MCP_PROMPT_BRIDGE(30),
    USER_LOCAL(40),
    HOST_WORKSPACE(50),
    HOST_DYNAMIC_NODE(60);
    public final int rank;
    SkillSourcePriority(int rank) { this.rank = rank; }
}

public record SkillManifest(
    String name,
    String description,
    String version,
    SkillSourcePriority sourcePriority,
    Set<String> requiredTools,
    Set<Modality> allowedModalities,
    Set<String> tags,
    List<String> resourcePaths
) {}

public record SkillEvalContext(
    String agentId,
    Set<String> visibleToolNames,
    Set<Modality> activeModalities
) {}
```

```java
package com.yovo.biz_agent.spi;

public interface SkillSource {
    String sourceId();
    SkillSourcePriority priority();
    List<SkillEntryHandle> scan();
    String loadBody(String skillName);
    byte[] loadResource(String skillName, String relativePath);
    default AgentSubscription observeChanges(Runnable onChanged) {
        return () -> {};
    }
}
```
