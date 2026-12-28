# 引擎 04：Skill Engine（技能发现、三阶渐进式披露与运行期治理）

> **所属层**：L2 Agent SDK 能力与状态引擎层（`com.yovo.biz_agent.internal.kernel.skill`）  
> **对标标杆**：Agent Skills Open Standard（`agentskills.io` `SKILL.md` 规范）、Claude Code Skills、Cursor / Gemini CLI 多根技能体系

---

## 一、现状源码审查与核心缺陷诊断（全 SDK 最薄弱模块之一）

源码审查 `DefaultSkillRegistry.java`、`PromptComposer.java`、`TurnRunner.java` 显示，当前 Skill Engine 几乎停留在“占位符”状态（仅 **15 / 100** 分）：

| # | 源码位置 | 现状问题 | 严重性 |
|---|---|---|---|
| 1 | `DefaultSkillRegistry.java`（仅 55 行） | **纯内存 Map，零自动发现**：只能靠硬编码手动调用 `register()`，没有任何文件系统/Asset 目录扫描，无法解析行业标准的 `SKILL.md`（YAML Frontmatter + Markdown 正文）。 | **P0** |
| 2 | `PromptComposer.java` | **Level 1 发现目录从未渲染**：`compose()` 方法签名接收了 `List<SkillDescriptor> discoverableSkills`，但在方法体中**完全没有读取该参数**！LLM 根本不知道系统有哪些技能存在。 | **P0** |
| 3 | `TurnRunner.java` | **Level 2 运行期激活完全断路**：`TurnRunner` 中 `activatedSkills` 始终为空 `LinkedHashMap`，全代码库**没有任何内置 `activate_skill` 工具**供 LLM 按需激活技能正文！ | **P0** |
| 4 | `SkillDescriptor.java` | **零 Level 3 附属资源与依赖管理**：不支持 `references/`、`assets/`、`scripts/` 按需读取；没有 `requiredTools` / `compatibility` 前置检查，技能依赖缺失工具时会误导模型幻觉调用。 | **P1** |
| 5 | `DefaultSkillRegistry.java` | **零多根优先级覆写与热更新**：不支持 `workspace > user > plugin > builtin` 覆盖规则、版本冲突诊断、沙箱路径穿越防护（Path Traversal）与禁用开关。 | **P1** |

---

## 二、业界标杆对齐：`agentskills.io` 三阶渐进式披露标准

全面对齐 `agentskills.io` 开放标准，使 YoAgent 能够**原生兼容社区生态的任意 `SKILL.md` 技能包**，同时严格适配 Android 端侧沙箱安全模型：

### 2.1 标准技能包目录布局
```text
<skill-root>/<skill-name>/
├── SKILL.md           # 必填：YAML Frontmatter（元数据）+ Markdown 正文（建议 <= 500 行）
├── references/        # 可选：深度规范文档、领域手册（Level 3 按需读取）
├── assets/            # 可选：JSON Schema、输出模板、静态配置（Level 3 按需读取）
└── scripts/           # 可选：受控脚本清单（Android 端默认禁用裸 Shell，仅允许映射到已审计本地工具）
```

### 2.2 标准 `SKILL.md` YAML Frontmatter 规范
```yaml
---
name: meeting-notes-synthesizer          # 必填：kebab-case 唯一标识
description: >                           # 必填：触发条件与能力描述（Level 1 唯一决策依据，<= 1024 chars）
  将会议转写或语音记录整理为结构化纪要、决策清单与跟进待办。
  当用户提到会议总结、纪要整理、行动项提取时激活本技能。
version: "1.2.0"
license: MIT
required_tools:                          # 可选：缺失则自动降级为 UNAVAILABLE
  - memory_search
  - calendar_create_event
allowed_modalities: [TEXT, AUDIO]
tags: [productivity, summary]
---
# 会议纪要整理流程
...（Level 2 激活正文）
详细模板见 [assets/minutes-template.md](assets/minutes-template.md)。
```

### 2.3 三阶渐进式披露（Progressive Disclosure）Token 经济学
- **Level 1（Discovery — 常驻 Zone A 冻结前缀）**：仅渲染所有 `AVAILABLE` 技能的 `name` + `description` 紧凑索引（每技能约 30–80 tokens），稳定缓存，零上下文膨胀。
- **Level 2（Activation — 按需注入 Zone B）**：当用户意图命中某技能时，LLM 调用内置 `activate_skill(skillName)` 工具，Skill Engine 读取该技能 `SKILL.md` 正文与附属资源清单，以**追加写**方式挂载到当前会话的 Zone B（不破坏 Zone A 缓存）。
- **Level 3（Resource Loading — 懒加载）**：仅当流程执行到特定分支时，LLM 调用内置 `read_skill_resource(skillName, relativePath)` 读取 `references/` 或 `assets/` 中的单个文件，并受路径沙箱校验与大文件分页限制。

---

## 三、自底向上分层模块架构图

```mermaid
flowchart TB
    subgraph L4_API["对外接口与内置工具 (SkillApi & Built-in Tools)"]
        SApi["SkillApi<br/>listSkills() / enableSkill() / disableSkill() / reload() / registerSource()"]
        STools["内置自省工具 (自动注册至 Tool Engine)<br/>activate_skill(name) | read_skill_resource(name, path)"]
    end

    subgraph L3_ENGINE["技能生命周期管理层 (SkillEngineImpl)"]
        Catalog["SkillCatalog & PrecedenceResolver<br/>优先级仲裁: HOST_WORKSPACE > USER_LOCAL > AGENT_PLUGIN > BUILTIN_ASSETS"]
        SessionAct["SessionSkillActivator<br/>维护每会话激活集合 (有序追加，支持 TTL/手动卸载)"]
        CompatGuard["SkillCompatibilityGuard<br/>校验 required_tools / required_modalities / 安全策略"]
        PathSandbox["SkillResourceSandbox<br/>规范化路径，严防 ../ 路径穿越与越权读取"]
    end

    subgraph L2_PARSER["解析与校验层 (Parser & Validator)"]
        Scanner["MultiRootSkillScanner<br/>并行扫描所有 SkillSource 根，增量哈希检测热变更"]
        MdParser["SkillMarkdownParser<br/>纯 Java YAML Frontmatter 解析 + 正文延迟加载 (Lazy Body)"]
        Validator["SkillSchemaValidator<br/>校验 name(kebab-case) / description 长度 / 行数告警 / 依赖声明"]
    end

    subgraph L1_SOURCES["多根技能源 SPI (SkillSource)"]
        Src_Builtin["Classpath/AndroidAssetSkillSource (内置技能)"]
        Src_Plugin["PluginBundledSkillSource (AgentPlugin 自带技能)"]
        Src_User["LocalDirectorySkillSource (用户自定义/导入目录)"]
        Src_Mcp["McpPromptSkillBridge (可选：将 MCP Prompts 映射为技能)"]
    end

    subgraph L0_CONSUMERS["下游协作端口"]
        CtxPort["Context Engine (读取 Level 1 目录 & Level 2 激活正文)"]
        ToolPort["Tool Engine (校验 required_tools & 注册激活工具)"]
    end

    SApi --> Catalog
    STools --> SessionAct
    STools --> PathSandbox
    Catalog --> CompatGuard
    Catalog --> Scanner
    Scanner --> MdParser
    MdParser --> Validator
    Scanner --> Src_Builtin
    Scanner --> Src_Plugin
    Scanner --> Src_User
    Scanner --> Src_Mcp
    Catalog --> CtxPort
    SessionAct --> CtxPort
    CompatGuard --> ToolPort
    STools --> ToolPort
```

---

## 四、核心状态机设计

### 4.1 单个技能生命周期状态机（`SkillLifecycleState`）

```mermaid
stateDiagram-v2
    [*] --> DISCOVERED : MultiRootSkillScanner 扫描到 SKILL.md

    DISCOVERED --> INVALID : Frontmatter 缺失 name/description 或 YAML 语法非法
    DISCOVERED --> INDEXED : Schema 校验通过，仅加载 Level 1 元数据入索引

    INDEXED --> SHADOWED : 存在更高优先级 SkillSource 的同名技能
    INDEXED --> UNAVAILABLE : required_tools 缺失或所需模态未就绪
    INDEXED --> DISABLED : 用户/策略显式禁用
    INDEXED --> AVAILABLE : 全部依赖满足且启用 -> 进入 Zone A Level 1 目录

    UNAVAILABLE --> AVAILABLE : 动态工具/MCP Server 注册补齐所需工具
    AVAILABLE --> UNAVAILABLE : 依赖的工具或 MCP Server 下线
    AVAILABLE --> DISABLED : 用户禁用
    DISABLED --> AVAILABLE : 用户重新启用

    AVAILABLE --> ACTIVATED : 会话中 LLM 调用 activate_skill(name) -> 加载 Level 2 正文
    ACTIVATED --> RESOURCE_LOADED : LLM 调用 read_skill_resource(name, relPath) -> 读取 Level 3
    RESOURCE_LOADED --> ACTIVATED : 资源内容已注入当前回合
    ACTIVATED --> AVAILABLE : 会话结束或显式 deactivate_skill(name)

    AVAILABLE --> DISCOVERED : 检测到 SKILL.md 文件哈希变更 (热重载)
    INVALID --> DISCOVERED : 修复后重新扫描
```

### 4.2 安全与确定性不变式
1. **路径沙箱不变式**：`read_skill_resource(name, relativePath)` 必须对路径做 `Path.normalize()` 并校验结果严格位于 `<skillRoot>/(references|assets)/` 子目录内，拒绝任何 `..`、符号链接逃逸或读取 `SKILL.md` 之外的系统文件。
2. **Android 端脚本零裸执行**：对于 `scripts/` 目录，Android 运行时默认**禁止裸 Shell 执行**；若技能声明了脚本能力，必须通过 Tool Engine 显式绑定的沙箱安全工具调用，绝不绕过 HITL 风险审批。
3. **缓存友好激活不变式**：一个技能在当前会话首次被激活后，其 Level 2 正文按**激活时间先后顺序追加**到 `Zone B`，后续重复激活直接幂等返回 `ALREADY_ACTIVE`，严禁重排已有激活列表而导致 Prompt Cache 失效。
4. **严格依赖过滤**：若技能声明 `required_tools: [take_photo]` 而当前端点不支持拍照工具，该技能停留在 `UNAVAILABLE` 状态且**不会渲染进 Level 1 目录**，从根源杜绝模型幻觉尝试无能力技能。

---

## 五、严格包封装与接口契约（Java 21）

```java
// com.yovo.biz_agent.model.skill
public enum SkillSourcePriority {
    BUILTIN_ASSETS(10),
    AGENT_PLUGIN(20),
    MCP_PROMPT_BRIDGE(30),
    USER_LOCAL(40),
    HOST_WORKSPACE(50);
    public final int rank;
    SkillSourcePriority(int rank) { this.rank = rank; }
}

public enum SkillStatus {
    INVALID, SHADOWED, UNAVAILABLE, DISABLED, AVAILABLE
}

public record SkillManifest(
    String name,
    String description,
    String version,
    SkillSourcePriority sourcePriority,
    Set<String> requiredTools,
    Set<String> tags,
    List<String> resourcePaths   // references/* 与 assets/* 相对路径清单
) {}

// com.yovo.biz_agent.spi
public interface SkillSource {
    String sourceId();
    SkillSourcePriority priority();
    List<SkillEntryHandle> scan();
    String loadBody(String skillName);                 // Level 2 按需加载
    byte[] loadResource(String skillName, String rel); // Level 3 沙箱加载
}

// com.yovo.biz_agent.internal.port
public interface SkillPort {
    List<SkillManifest> listAvailableForAgent(String agentId, Set<String> availableTools);
    ActivatedSkillPayload activate(String sessionId, String skillName);
    SkillResourcePayload readResource(String sessionId, String skillName, String relativePath);
    List<ActivatedSkillPayload> listActivatedInSession(String sessionId);
}
```

---

## 六、分阶段重构清单

- **P0（彻底打通三阶渐进式披露闭环）**：
  1. 实现纯 Java 21 `SkillMarkdownParser`（零第三方重型 YAML 依赖即可支持标准 Frontmatter 子集）与 `SkillSchemaValidator`。
  2. 实现 `MultiRootSkillScanner`、`SkillCatalog`（多根优先级覆写）与 `SkillCompatibilityGuard`。
  3. 注册内置工具 `activate_skill` 与 `read_skill_resource`（带 `SkillResourceSandbox` 路径防穿越校验）。
  4. 与 `Context Engine` 联动：在 Zone A 渲染紧凑 Level 1 索引目录，在 Zone B 按激活顺序注入 Level 2 正文，修复 `TurnRunner.activatedSkills` 恒为空的缺陷。
- **P1（多端技能源与热加载）**：
  1. 提供 Android `AssetSkillSource` 与 `LocalDirectorySkillSource`（支持用户导入外部 `SKILL.md` 文件夹）。
  2. 支持工具动态上下线（如外设断开 / MCP Server 重连）时自动重新评估技能 `AVAILABLE <-> UNAVAILABLE` 状态。
- **P2（生态扩展）**：
  1. 对接 MCP Adapter 的 `prompts/list` 桥接为只读 Skill；提供 Skill 调试面板查看当前已发现/被覆盖/依赖缺失/已激活技能。
