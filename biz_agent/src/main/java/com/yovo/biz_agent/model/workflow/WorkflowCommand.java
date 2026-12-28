package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 发送给运行中或已挂起工作流实例的控制指令。 */
public sealed interface WorkflowCommand {

    /** 恢复被 {@link WorkflowInterrupt} 挂起的节点并注入人工/外部恢复载荷。 */
    record Resume(@NonNull String interruptId, @Nullable Object payload) implements WorkflowCommand {
        public Resume {
            Objects.requireNonNull(interruptId, "interruptId");
            if (interruptId.isBlank()) {
                throw new IllegalArgumentException("interruptId must not be blank");
            }
        }
    }

    /** 取消正在执行或已挂起的工作流实例并级联终止在途节点。 */
    record Cancel(@NonNull String reason) implements WorkflowCommand {
        public Cancel {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
