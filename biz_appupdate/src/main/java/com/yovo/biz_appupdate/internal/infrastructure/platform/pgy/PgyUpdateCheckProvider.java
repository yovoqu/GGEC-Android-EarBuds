package com.yovo.biz_appupdate.internal.infrastructure.platform.pgy;

import androidx.annotation.NonNull;

import com.yovo.biz_appupdate.BuildConfig;
import com.yovo.biz_appupdate.internal.contract.UpdateCheckProvider;
import com.yovo.biz_appupdate.internal.model.RemoteUpdate;
import com.yovo.biz_appupdate.provider.lib_common.log.YoUpdateLogger;
import com.yovo.biz_appupdate.provider.lib_common.network.YoUpdateHttpClient;

import org.json.JSONObject;

import java.util.LinkedHashMap;

public final class PgyUpdateCheckProvider implements UpdateCheckProvider {

    private static final String TAG = "PgyUpdateCheck";
    private static final String API_URL = "https://api.pgyer.com/apiv2/app/check";

    private final YoUpdateHttpClient httpClient = new YoUpdateHttpClient();

    @Override
    public void check(@NonNull String currentVersion, @NonNull Callback callback) {
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        params.put("_api_key", BuildConfig.PGY_API_KEY);
        params.put("appKey", BuildConfig.PGY_APP_KEY);
        params.put("buildVersion", currentVersion);

        httpClient.postForm(API_URL, params, new YoUpdateHttpClient.Callback() {
            @Override
            public void onSuccess(@NonNull String response) {
                try {
                    JSONObject json = new JSONObject(response);
                    if (json.optInt("code", -1) != 0) {
                        callback.onError(json.optString("message", "Unknown error"));
                        return;
                    }
                    JSONObject data = json.getJSONObject("data");
                    RemoteUpdate update = new RemoteUpdate(
                            data.optBoolean("buildHaveNewVersion"),
                            data.optString("buildVersion"),
                            PgyerCheckMapper.parseVersionCode(data.optString("buildVersionNo")),
                            data.optString("buildUpdateDescription"),
                            PgyerCheckMapper.resolveDownloadUrl(
                                    data.optString("downloadURL"),
                                    data.optString("buildKey"),
                                    BuildConfig.PGY_API_KEY),
                            data.optBoolean("needForceUpdate", false),
                            data.optString("buildMd5"),
                            data.optString("buildSha256"),
                            PgyerCheckMapper.parseFileSize(data.opt("buildFileSize")));
                    callback.onSuccess(update);
                } catch (Exception e) {
                    YoUpdateLogger.e(TAG, "解析更新响应失败", e);
                    callback.onError(e.getMessage() != null ? e.getMessage() : "check failed");
                }
            }

            @Override
            public void onError(@NonNull String message) {
                YoUpdateLogger.e(TAG, "检查更新请求失败: " + message);
                callback.onError(message);
            }
        });
    }
}
