package com.yovo.biz_agent.internal.kernel.security;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.spi.Guardrail;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 前置/后置安全护栏执行链（内置全局开关、网络可达性与密钥脱敏默认护栏）。
 * <p>未注册的 {@code guardrailId} 采用 Fail-Closed 策略直接阻断并记录告警，绝不静默跳过。</p>
 */
public final class GuardrailChain {

    public static final String ID_GLOBAL_ENABLE = "guardrail.global_enable";
    public static final String ID_NETWORK_ONLINE = "guardrail.network_online";
    public static final String ID_SECRET_REDACTOR = "guardrail.secret_redactor";
    private static final String TAG = "GuardrailChain";

    private final AgentLogger logger;
    private final Map<String, Guardrail> registered = new LinkedHashMap<>();

    public GuardrailChain() {
        this(AgentLogger.SILENT);
    }

    public GuardrailChain(@NonNull AgentLogger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
        register(new Guardrail() {
            @NonNull
            @Override
            public String id() {
                return ID_GLOBAL_ENABLE;
            }

            @NonNull
            @Override
            public Result evaluate(@NonNull Context ctx) {
                if (!ctx.globalEnabled()) {
                    return new Result.Block("GLOBAL_DISABLED", "AI service is disabled");
                }
                return Result.Allow.PASS;
            }
        });
        register(new Guardrail() {
            @NonNull
            @Override
            public String id() {
                return ID_NETWORK_ONLINE;
            }

            @NonNull
            @Override
            public Result evaluate(@NonNull Context ctx) {
                if (!ctx.networkAvailable()) {
                    return new Result.Block("NETWORK_OFFLINE", "Network unavailable");
                }
                return Result.Allow.PASS;
            }
        });
        register(new Guardrail() {
            @NonNull
            @Override
            public String id() {
                return ID_SECRET_REDACTOR;
            }

            @NonNull
            @Override
            public Result evaluate(@NonNull Context ctx) {
                if ((ctx.phase() == Phase.OUTPUT || ctx.phase() == Phase.TOOL_OUTPUT)
                        && !ctx.textContent().isEmpty()) {
                    String clean = SecretRedactor.redact(ctx.textContent());
                    if (!clean.equals(ctx.textContent())) {
                        return new Result.Allow(clean);
                    }
                }
                return Result.Allow.PASS;
            }
        });
    }

    @NonNull
    public synchronized AgentSubscription register(@NonNull Guardrail guardrail) {
        String id = Objects.requireNonNull(guardrail, "guardrail").id();
        registered.put(id, guardrail);
        return () -> {
            synchronized (GuardrailChain.this) {
                registered.remove(id, guardrail);
            }
        };
    }

    @NonNull
    public Guardrail.Result evaluateChain(
            @NonNull List<String> guardrailIds,
            @NonNull Guardrail.Context context) {
        Objects.requireNonNull(guardrailIds, "guardrailIds");
        Objects.requireNonNull(context, "context");
        String currentText = context.textContent();
        boolean modified = false;
        List<Guardrail> toRun = new ArrayList<>(guardrailIds.size());
        synchronized (this) {
            for (String id : guardrailIds) {
                Guardrail g = registered.get(id);
                if (g == null) {
                    logger.w(TAG, "Fail-closed: unregistered guardrail id=" + id);
                    return new Guardrail.Result.Block(
                            "GUARDRAIL_UNREGISTERED",
                            "Unregistered guardrail: " + id);
                }
                toRun.add(g);
            }
        }
        for (Guardrail g : toRun) {
            Guardrail.Context stepCtx = new Guardrail.Context(
                    context.phase(), context.agentId(), context.sessionId(),
                    currentText, context.globalEnabled(), context.networkAvailable());
            Guardrail.Result res = g.evaluate(stepCtx);
            if (res instanceof Guardrail.Result.Block) {
                return res;
            }
            if (res instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
                currentText = allow.sanitizedText();
                modified = true;
            }
        }
        return modified ? new Guardrail.Result.Allow(currentText) : Guardrail.Result.Allow.PASS;
    }
}
