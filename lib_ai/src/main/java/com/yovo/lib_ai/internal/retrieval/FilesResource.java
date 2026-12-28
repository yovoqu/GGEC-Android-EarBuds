package com.yovo.lib_ai.internal.retrieval;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoFiles;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiMultipartPart;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.retrieval.YoFileRef;
import com.yovo.lib_ai.retrieval.YoFileUploadRequest;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * 文件服务的阻塞实现。路径按厂商切换：OpenAI / Anthropic / DeepSeek 走 {@code /v1/files}，
 * DashScope 原生走 {@code /api/v1/files}。
 */
public final class FilesResource implements YoFiles {

    public enum Dialect {
        OPENAI("/v1/files", false),
        ANTHROPIC("/v1/files", false),
        DEEPSEEK("/v1/files", false),
        QWEN("/api/v1/files", true);

        private final String path;
        private final boolean temporaryUrl;

        Dialect(String path, boolean temporaryUrl) {
            this.path = path;
            this.temporaryUrl = temporaryUrl;
        }

        @NonNull
        public String path() {
            return path;
        }
    }

    private final AiNetworkPort port;
    private final YoServiceTarget target;
    private final CallRegistry registry;
    private final Dialect dialect;

    public FilesResource(
            @NonNull AiNetworkPort port,
            @NonNull YoServiceTarget target,
            @NonNull CallRegistry registry,
            @NonNull Dialect dialect) {
        this.port = port;
        this.target = target;
        this.registry = registry;
        this.dialect = dialect;
    }

    @NonNull
    @Override
    public YoFileRef upload(@NonNull YoFileUploadRequest request) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            List<AiMultipartPart> parts = new ArrayList<>(2);
            parts.add(AiMultipartPart.bytes("file", request.filename(), request.dataUnsafe(), request.contentType()));
            if (request.purpose() != null) {
                parts.add(AiMultipartPart.text("purpose", request.purpose()));
            }
            AiHttpResponse response = RetrievalCalls.multipart(port, target, dialect.path(), parts, token);
            ProtocolSupport.requireSuccess(response);
            String raw = response.bodyString();
            return FilesCodec.decodeFile(RetrievalJson.parseObject(raw, "File upload"), raw);
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    @Override
    public List<YoFileRef> list() {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = RetrievalCalls.raw(port, target, "GET", dialect.path(), token);
            ProtocolSupport.requireSuccess(response);
            return FilesCodec.decodeList(response.bodyString());
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    @Override
    public YoFileRef get(@NonNull String fileId) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = RetrievalCalls.raw(
                    port, target, "GET", dialect.path() + "/" + encode(fileId), token);
            ProtocolSupport.requireSuccess(response);
            String raw = response.bodyString();
            return FilesCodec.decodeFile(RetrievalJson.parseObject(raw, "File"), raw);
        } finally {
            registry.unregister(token);
        }
    }

    @Override
    public boolean delete(@NonNull String fileId) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = RetrievalCalls.raw(
                    port, target, "DELETE", dialect.path() + "/" + encode(fileId), token);
            if (response.statusCode() == 404) {
                return true;
            }
            ProtocolSupport.requireSuccess(response);
            return true;
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    @Override
    public String temporaryUrl(@NonNull String fileId) {
        if (!dialect.temporaryUrl) {
            throw new UnsupportedOperationException("Temporary file URL is not supported by " + dialect);
        }
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = RetrievalCalls.raw(
                    port, target, "POST", dialect.path() + "/" + encode(fileId) + "/temporary-url", token);
            ProtocolSupport.requireSuccess(response);
            String raw = response.bodyString();
            String url = FilesCodec.temporaryUrl(raw);
            if (url == null) {
                throw new YoAiProtocolException("Temporary URL response has no url", raw);
            }
            return url;
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    private static String encode(@NonNull String value) {
        if (value.isBlank()) {
            throw new IllegalArgumentException("fileId is required");
        }
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException error) {
            throw new IllegalStateException("UTF-8 not supported", error);
        }
    }
}
