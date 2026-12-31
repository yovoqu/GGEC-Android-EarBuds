package com.yovo.lib_ai.internal.gemini;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.gemini.YoGeminiPart;
import com.yovo.lib_ai.gemini.YoGeminiRequest;
import com.yovo.lib_ai.gemini.YoGeminiResponse;
import com.yovo.lib_ai.gemini.YoGeminiResponseSchema;
import com.yovo.lib_ai.gemini.YoGeminiThinkingConfig;
import com.yovo.lib_ai.gemini.YoGeminiTool;
import com.yovo.lib_ai.gemini.YoGeminiTurn;
import com.yovo.lib_ai.gemini.YoGeminiUsage;
import com.yovo.lib_ai.internal.json.Jsons;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.protocol.UsageFields;
import com.yovo.lib_ai.retrieval.YoEmbedding;
import com.yovo.lib_ai.retrieval.YoEmbeddingRequest;
import com.yovo.lib_ai.retrieval.YoEmbeddingResult;
import com.yovo.lib_ai.retrieval.YoTokenCountRequest;
import com.yovo.lib_ai.retrieval.YoTokenCountResult;
import com.yovo.lib_ai.schema.YoJsonSchema;
import com.yovo.lib_ai.schema.YoSchemaDialect;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Google Gemini REST / SSE 协议编解码器：覆盖 GenerateContent、EmbedContent / BatchEmbedContents 与 CountTokens。
 */
public final class GeminiCodec {

    private GeminiCodec() {
    }

    @NonNull
    public static String resourceModelName(@NonNull String model) {
        String trimmed = model.trim();
        return trimmed.startsWith("models/") ? trimmed : "models/" + trimmed;
    }

    @NonNull
    public static JSONObject encodeGenerateRequest(@NonNull YoGeminiRequest request) throws JSONException {
        JSONObject json = new JSONObject();
        JSONArray contents = new JSONArray();
        for (YoGeminiTurn turn : request.contents()) {
            contents.put(encodeTurn(turn));
        }
        json.put("contents", contents);

        if (request.systemInstruction() != null) {
            JSONObject sysPart = new JSONObject().put("text", request.systemInstruction());
            JSONObject sysInstruction = new JSONObject().put("parts", new JSONArray().put(sysPart));
            json.put("systemInstruction", sysInstruction);
        }

        if (request.cachedContent() != null) {
            json.put("cachedContent", request.cachedContent());
        }

        if (!request.tools().isEmpty()) {
            JSONArray declarations = new JSONArray();
            for (YoGeminiTool tool : request.tools()) {
                JSONObject decl = new JSONObject();
                decl.put("name", tool.name());
                Jsons.put(decl, "description", tool.description());
                JSONObject params = YoJsonSchema.compileToolParameters(
                        tool.parameters(), YoSchemaDialect.GEMINI_SCHEMA, false);
                if (params.length() > 0) {
                    decl.put("parameters", params);
                }
                declarations.put(decl);
            }
            JSONObject toolGroup = new JSONObject().put("functionDeclarations", declarations);
            json.put("tools", new JSONArray().put(toolGroup));
        }

        if (request.toolConfig() != null) {
            json.put("toolConfig", request.toolConfig());
        }

        JSONObject generationConfig = encodeGenerationConfig(request);
        if (generationConfig.length() > 0) {
            json.put("generationConfig", generationConfig);
        }

        return json;
    }

    @NonNull
    private static JSONObject encodeGenerationConfig(@NonNull YoGeminiRequest request) throws JSONException {
        JSONObject config = new JSONObject();
        Jsons.put(config, "temperature", request.temperature());
        Jsons.put(config, "topP", request.topP());
        Jsons.put(config, "topK", request.topK());
        Jsons.put(config, "maxOutputTokens", request.maxOutputTokens());

        if (!request.stopSequences().isEmpty()) {
            JSONArray stops = new JSONArray();
            for (String stop : request.stopSequences()) {
                stops.put(stop);
            }
            config.put("stopSequences", stops);
        }

        YoGeminiResponseSchema responseSchema = request.responseSchema();
        if (responseSchema != null) {
            config.put("responseMimeType", responseSchema.mimeType());
            if (responseSchema.schema() != null) {
                config.put("responseSchema", YoJsonSchema.compileStructuredOutput(
                        responseSchema.schema(), YoSchemaDialect.GEMINI_SCHEMA, false));
            }
        }

        YoGeminiThinkingConfig thinking = request.thinkingConfig();
        if (thinking != null) {
            JSONObject thinkingJson = new JSONObject();
            if (thinking.thinkingLevel() != null) {
                thinkingJson.put("thinkingLevel", thinking.thinkingLevel().wireValue());
            }
            if (thinking.thinkingBudget() != null) {
                thinkingJson.put("thinkingBudget", thinking.thinkingBudget());
            }
            if (thinking.includeThoughts() != null) {
                thinkingJson.put("includeThoughts", thinking.includeThoughts());
            }
            if (thinkingJson.length() > 0) {
                config.put("thinkingConfig", thinkingJson);
            }
        }
        return config;
    }

    @NonNull
    private static JSONObject encodeTurn(@NonNull YoGeminiTurn turn) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("role", turn.role());
        JSONArray parts = new JSONArray();
        for (YoGeminiPart part : turn.parts()) {
            parts.put(encodePart(part));
        }
        json.put("parts", parts);
        return json;
    }

    @NonNull
    private static JSONObject encodePart(@NonNull YoGeminiPart part) throws JSONException {
        JSONObject json = new JSONObject();
        switch (part.type()) {
            case TEXT -> json.put("text", part.text());
            case THOUGHT -> {
                json.put("text", part.text());
                json.put("thought", true);
                Jsons.put(json, "thoughtSignature", part.thoughtSignature());
            }
            case INLINE_DATA -> {
                JSONObject inlineData = new JSONObject();
                inlineData.put("mimeType", part.mimeType());
                inlineData.put("data", part.data());
                json.put("inlineData", inlineData);
            }
            case FUNCTION_CALL -> {
                JSONObject fnCall = new JSONObject();
                Jsons.put(fnCall, "id", part.functionCallId());
                fnCall.put("name", part.functionName());
                fnCall.put("args", part.functionArgs() == null ? new JSONObject() : part.functionArgs());
                json.put("functionCall", fnCall);
                Jsons.put(json, "thoughtSignature", part.thoughtSignature());
            }
            case FUNCTION_RESPONSE -> {
                JSONObject fnResp = new JSONObject();
                Jsons.put(fnResp, "id", part.functionCallId());
                fnResp.put("name", part.functionName());
                fnResp.put("response", part.functionResponse() == null ? new JSONObject() : part.functionResponse());
                json.put("functionResponse", fnResp);
            }
        }
        return json;
    }

    @NonNull
    public static YoGeminiResponse decodeResponse(@NonNull String raw) {
        return decodeResponse(Jsons.parseObject(raw));
    }

    @NonNull
    public static YoGeminiResponse decodeResponse(@NonNull JSONObject json) {
        JSONObject error = Jsons.optObject(json, "error");
        if (error != null) {
            throw ProtocolSupport.streamErrorException(error, "Gemini stream error", json.toString());
        }
        String responseId = Jsons.optString(json, "responseId");
        String modelVersion = Jsons.optString(json, "modelVersion");
        String finishReason = null;
        List<YoGeminiPart> parts = new ArrayList<>();

        JSONArray candidates = Jsons.optArray(json, "candidates");
        if (candidates != null && candidates.length() > 0) {
            JSONObject candidate = candidates.optJSONObject(0);
            if (candidate != null) {
                finishReason = Jsons.optString(candidate, "finishReason");
                JSONObject content = Jsons.optObject(candidate, "content");
                JSONArray rawParts = Jsons.optArray(content, "parts");
                if (rawParts != null) {
                    for (int i = 0; i < rawParts.length(); i++) {
                        JSONObject rawPart = rawParts.optJSONObject(i);
                        if (rawPart != null) {
                            YoGeminiPart decoded = decodePart(rawPart);
                            if (decoded != null) {
                                parts.add(decoded);
                            }
                        }
                    }
                }
            }
        }
        YoGeminiUsage usage = decodeUsage(Jsons.optObject(json, "usageMetadata"));
        return new YoGeminiResponse(responseId, modelVersion, finishReason, parts, usage, json.toString());
    }

    @Nullable
    private static YoGeminiPart decodePart(@NonNull JSONObject rawPart) {
        String thoughtSignature = Jsons.optString(rawPart, "thoughtSignature");
        boolean isThought = rawPart.optBoolean("thought", false);

        JSONObject fnCall = Jsons.optObject(rawPart, "functionCall");
        if (fnCall != null) {
            String name = Jsons.optString(fnCall, "name");
            if (name == null || name.isBlank()) {
                throw new YoAiProtocolException("Gemini functionCall requires name", rawPart.toString());
            }
            String id = Jsons.optString(fnCall, "id");
            JSONObject args = Jsons.optObject(fnCall, "args");
            return YoGeminiPart.functionCall(id, name, args == null ? new JSONObject() : args, thoughtSignature);
        }

        JSONObject fnResp = Jsons.optObject(rawPart, "functionResponse");
        if (fnResp != null) {
            String name = Jsons.optString(fnResp, "name");
            if (name == null || name.isBlank()) {
                throw new YoAiProtocolException("Gemini functionResponse requires name", rawPart.toString());
            }
            String id = Jsons.optString(fnResp, "id");
            JSONObject resp = Jsons.optObject(fnResp, "response");
            return YoGeminiPart.functionResponse(id, name, resp == null ? new JSONObject() : resp);
        }

        JSONObject inlineData = Jsons.optObject(rawPart, "inlineData");
        if (inlineData != null) {
            String mimeType = Jsons.optString(inlineData, "mimeType");
            String data = Jsons.optString(inlineData, "data");
            if (mimeType != null && !mimeType.isBlank() && data != null && !data.isBlank()) {
                return YoGeminiPart.inlineData(mimeType, data);
            }
            return null;
        }

        if (rawPart.has("text") && !rawPart.isNull("text")) {
            String text = rawPart.optString("text", "");
            return isThought ? YoGeminiPart.thought(text, thoughtSignature) : YoGeminiPart.text(text);
        }
        return null;
    }

    @Nullable
    public static YoGeminiUsage decodeUsage(@Nullable JSONObject usage) {
        if (usage == null) {
            return null;
        }
        int prompt = UsageFields.intOrZero(usage, "promptTokenCount");
        int candidates = UsageFields.intOrZero(usage, "candidatesTokenCount");
        int total = UsageFields.intOrZero(usage, "totalTokenCount");
        Integer thoughts = UsageFields.firstInt(usage, "thoughtsTokenCount");
        Integer cached = UsageFields.firstInt(usage, "cachedContentTokenCount");
        return new YoGeminiUsage(prompt, candidates, total, thoughts, cached);
    }

    // ---------------------------------------------------------------- Embeddings

    @NonNull
    public static JSONObject encodeSingleEmbedding(@NonNull YoEmbeddingRequest request) throws JSONException {
        return encodeEmbedItem(request.model(), request.inputs().get(0), request.dimensions());
    }

    @NonNull
    public static JSONObject encodeBatchEmbeddings(@NonNull YoEmbeddingRequest request) throws JSONException {
        JSONArray requests = new JSONArray();
        for (String input : request.inputs()) {
            requests.put(encodeEmbedItem(request.model(), input, request.dimensions()));
        }
        return new JSONObject().put("requests", requests);
    }

    @NonNull
    private static JSONObject encodeEmbedItem(
            @NonNull String model,
            @NonNull String text,
            @Nullable Integer dimensions) throws JSONException {
        JSONObject item = new JSONObject();
        item.put("model", resourceModelName(model));
        item.put("content", new JSONObject().put(
                "parts", new JSONArray().put(new JSONObject().put("text", text))));
        if (dimensions != null) {
            item.put("outputDimensionality", dimensions);
        }
        return item;
    }

    @NonNull
    public static YoEmbeddingResult decodeSingleEmbedding(@NonNull String raw, @NonNull String model) {
        JSONObject json = Jsons.parseObject(raw);
        JSONObject embeddingObj = Jsons.optObject(json, "embedding");
        if (embeddingObj == null) {
            throw new YoAiProtocolException("Gemini embedContent response missing embedding", raw);
        }
        List<Float> vector = decodeFloatValues(embeddingObj, raw);
        return new YoEmbeddingResult(
                List.of(new YoEmbedding(0, vector)),
                model,
                null,
                null,
                raw);
    }

    @NonNull
    public static YoEmbeddingResult decodeBatchEmbeddings(@NonNull String raw, @NonNull String model) {
        JSONObject json = Jsons.parseObject(raw);
        JSONArray array = Jsons.optArray(json, "embeddings");
        if (array == null) {
            throw new YoAiProtocolException("Gemini batchEmbedContents response missing embeddings", raw);
        }
        List<YoEmbedding> results = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) {
                throw new YoAiProtocolException("Gemini batchEmbedContents item is null at " + i, raw);
            }
            results.add(new YoEmbedding(i, decodeFloatValues(item, raw)));
        }
        return new YoEmbeddingResult(results, model, null, null, raw);
    }

    @NonNull
    private static List<Float> decodeFloatValues(@NonNull JSONObject embeddingObj, @NonNull String raw) {
        JSONArray values = Jsons.optArray(embeddingObj, "values");
        if (values == null) {
            throw new YoAiProtocolException("Gemini embedding missing values array", raw);
        }
        List<Float> vector = new ArrayList<>(values.length());
        for (int i = 0; i < values.length(); i++) {
            vector.add((float) values.optDouble(i, 0.0d));
        }
        return vector;
    }

    // ---------------------------------------------------------------- Token Counter

    @NonNull
    public static JSONObject encodeCountTokens(@NonNull YoTokenCountRequest request) throws JSONException {
        JSONArray contents = new JSONArray();
        if (request.inputText() != null) {
            contents.put(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", request.inputText()))));
        }
        for (JSONObject message : request.messages()) {
            contents.put(convertMessageToGeminiContent(message));
        }
        for (JSONObject item : request.inputItems()) {
            contents.put(convertMessageToGeminiContent(item));
        }

        JSONObject body = new JSONObject();
        if (request.system() != null || !request.tools().isEmpty()) {
            JSONObject genReq = new JSONObject();
            genReq.put("model", resourceModelName(request.model()));
            genReq.put("contents", contents);
            if (request.system() != null) {
                genReq.put("systemInstruction", new JSONObject().put(
                        "parts", new JSONArray().put(new JSONObject().put("text", request.system()))));
            }
            if (!request.tools().isEmpty()) {
                JSONArray declarations = new JSONArray();
                for (JSONObject tool : request.tools()) {
                    declarations.put(tool);
                }
                genReq.put("tools", new JSONArray().put(
                        new JSONObject().put("functionDeclarations", declarations)));
            }
            body.put("generateContentRequest", genReq);
        } else {
            body.put("contents", contents);
        }
        return body;
    }

    @NonNull
    private static JSONObject convertMessageToGeminiContent(@NonNull JSONObject message) throws JSONException {
        if (message.has("parts")) {
            return new JSONObject(message.toString());
        }
        String rawRole = message.optString("role", "user");
        String geminiRole = "assistant".equalsIgnoreCase(rawRole) || "model".equalsIgnoreCase(rawRole)
                ? "model" : "user";
        JSONArray parts = new JSONArray();
        Object content = message.opt("content");
        if (content instanceof String text) {
            parts.put(new JSONObject().put("text", text));
        } else if (content instanceof JSONArray array) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject block = array.optJSONObject(i);
                if (block != null && block.has("text")) {
                    parts.put(new JSONObject().put("text", block.optString("text", "")));
                }
            }
        } else if (message.has("text")) {
            parts.put(new JSONObject().put("text", message.optString("text", "")));
        }
        if (parts.length() == 0) {
            parts.put(new JSONObject().put("text", ""));
        }
        return new JSONObject().put("role", geminiRole).put("parts", parts);
    }

    @NonNull
    public static YoTokenCountResult decodeCountTokens(@NonNull String raw, @NonNull String model) {
        JSONObject json = Jsons.parseObject(raw);
        Integer totalTokens = UsageFields.firstInt(json, "totalTokens", "total_tokens");
        if (totalTokens == null) {
            throw new YoAiProtocolException("Gemini countTokens response missing totalTokens", raw);
        }
        return new YoTokenCountResult(totalTokens, model, raw);
    }
}
