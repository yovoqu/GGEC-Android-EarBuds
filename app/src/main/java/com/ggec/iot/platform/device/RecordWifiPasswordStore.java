package com.ggec.iot.platform.device;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.data.store.DocumentStore;
import com.ggec.iot.data.store.FileDocumentStore;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * 录音导入用的 WiFi 密码本地保存（按 SSID 记忆，选择同一热点时自动回填）。
 *
 * <p>按项目约定不直接用 SharedPreferences：走 {@link DocumentStore}（原子写），
 * 文档名 {@code wifi_audio_pwd.txt}，每行 {@code ssid\tpassword}（Base64 编码，避免分隔符冲突）。</p>
 */
public final class RecordWifiPasswordStore {

    private static final String DOC = "wifi_audio_pwd.txt";

    private final DocumentStore documents;

    public RecordWifiPasswordStore(@NonNull Context context) {
        this.documents = new FileDocumentStore(new File(context.getFilesDir(), "record"));
    }

    /** 读取某个 SSID 保存的密码；没有则返回 null。 */
    @Nullable
    public String passwordFor(@Nullable String ssid) {
        if (ssid == null || ssid.isEmpty()) {
            return null;
        }
        Optional<String> content = read();
        if (content.isEmpty()) {
            return null;
        }
        for (String line : content.get().split("\n")) {
            int tab = line.indexOf('\t');
            if (tab <= 0) {
                continue;
            }
            if (ssid.equals(decode(line.substring(0, tab)))) {
                return decode(line.substring(tab + 1));
            }
        }
        return null;
    }

    /** 保存（覆盖）某个 SSID 的密码；密码为空则删除该条记录。 */
    public void save(@Nullable String ssid, @Nullable String password) {
        if (ssid == null || ssid.isEmpty()) {
            return;
        }
        StringBuilder out = new StringBuilder();
        Optional<String> content = read();
        if (content.isPresent()) {
            for (String line : content.get().split("\n")) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                if (ssid.equals(decode(line.substring(0, tab)))) {
                    continue;
                }
                out.append(line).append('\n');
            }
        }
        if (password != null && !password.isEmpty()) {
            out.append(encode(ssid)).append('\t').append(encode(password)).append('\n');
        }
        try {
            documents.write(DOC, out.toString());
        } catch (RuntimeException ignored) {
            // 记住密码属于体验增强，写失败不影响导入。
        }
    }

    @NonNull
    private Optional<String> read() {
        try {
            return documents.read(DOC);
        } catch (RuntimeException failure) {
            return Optional.empty();
        }
    }

    @NonNull
    private static String encode(@NonNull String raw) {
        return java.util.Base64.getEncoder()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    @NonNull
    private static String decode(@NonNull String encoded) {
        try {
            return new String(java.util.Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            return "";
        }
    }
}
