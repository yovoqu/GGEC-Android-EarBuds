package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.skill.SkillInspectionRecord;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.spi.SkillSource;

import java.util.List;

/**
 * 宿主面向 Skill Engine 的公开治理接口（多根源管理、热重载、启用/禁用与全量诊断视图）。
 */
public interface SkillApi {

    /** 注册技能源并立即触发扫描与索引，返回可取消订阅句柄。 */
    @NonNull
    AgentSubscription registerSource(@NonNull SkillSource source);

    /** 按 {@code sourceId} 注销技能源并重新收敛索引。 */
    void unregisterSource(@NonNull String sourceId);

    /** 重新扫描全部已注册技能源，基于内容哈希增量热更新并刷新冲突/诊断视图。 */
    void reloadAll();

    /** 返回全部已发现技能的完整诊断记录（含 INVALID / SHADOWED / UNAVAILABLE / DISABLED / AVAILABLE / ACTIVATED / RESOURCE_LOADED）。 */
    @NonNull
    List<SkillInspectionRecord> listAllInspections();

    /** 返回当前满足全部前置依赖且处于启用状态的可用技能 Level 1 清单（按名称确定性排序）。 */
    @NonNull
    List<SkillManifest> listAvailable();

    /** 重新启用被显式禁用的技能。 */
    void enableSkill(@NonNull String skillName);

    /** 显式禁用指定技能，使其退出 Level 1 发现目录并从活跃会话中卸载。 */
    void disableSkill(@NonNull String skillName);
}
