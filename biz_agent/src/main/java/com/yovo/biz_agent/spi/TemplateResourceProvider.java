package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.mcp.McpResourceTemplate;

import java.util.List;
import java.util.Map;

/**
 * 支持 RFC 6570 URI 模板匹配、变量提取、模板展开与元数据列举的资源提供者扩展 SPI。
 * <p>使资源注册中心仅依赖纯 SPI 契约，彻底解耦具体 MCP 资源桥接实现。</p>
 */
public interface TemplateResourceProvider extends ResourceProvider {

    /** 检查该提供方是否可处理指定 URI（精确资源或任意已声明 URI 模板命中）。 */
    boolean canHandle(@NonNull String uri);

    /** 若指定 URI 命中某个已声明模板，返回提取出的模板变量映射；否则返回 {@code null}。 */
    @Nullable
    default Map<String, String> matchTemplateVariables(@NonNull String uri) {
        return null;
    }

    /** 按指定模板 URI 与变量映射展开为具体资源 URI；未找到匹配模板时返回 {@code null}。 */
    @Nullable
    default String expandTemplate(@NonNull String uriTemplate, @NonNull Map<String, String> variables) {
        return null;
    }

    /** 列出该提供方声明的全部 RFC 6570 URI 模板定义。 */
    @NonNull
    List<McpResourceTemplate> listResourceTemplates();
}
