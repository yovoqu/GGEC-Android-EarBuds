package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkProgress;

/**
 * 上传 / 下载进度监听器。
 */
public interface NetworkProgressListener {

    void onProgress(@NonNull NetworkProgress progress);
}
