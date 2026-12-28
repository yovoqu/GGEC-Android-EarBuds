package com.yovo.lib_common.network.internal.ssl;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.model.NetworkSslConfig;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.List;
import java.util.Map;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import okhttp3.CertificatePinner;
import okhttp3.OkHttpClient;

/**
 * TLS / SSL（单向、PEM 信任根、mTLS 客户端证书）与证书固定装配器。
 * 移除不安全的默认全信任兜底。
 */
public final class SslConfigurator {

    private SslConfigurator() {
    }

    public static void apply(@NonNull OkHttpClient.Builder builder, @NonNull NetworkSslConfig config) {
        if (config.sslSocketFactory() != null && config.trustManager() != null) {
            builder.sslSocketFactory(config.sslSocketFactory(), config.trustManager());
        } else {
            KeyManager[] keyManagers = prepareKeyManagers(
                    config.clientKeyStoreBytes(), config.clientKeyStorePassword(), config.clientKeyStoreType());
            boolean hasCustomTrust = !config.trustedCertificatesPem().isEmpty();
            if (hasCustomTrust || keyManagers != null) {
                X509TrustManager trustManager = hasCustomTrust
                        ? trustManagerForPemCertificates(config.trustedCertificatesPem())
                        : defaultTrustManager();
                SSLContext sslContext = createSslContext(keyManagers, trustManager);
                builder.sslSocketFactory(sslContext.getSocketFactory(), trustManager);
            }
        }
        if (config.hostnameVerifier() != null) {
            builder.hostnameVerifier(config.hostnameVerifier());
        }
        if (!config.certificatePins().isEmpty()) {
            CertificatePinner.Builder pinner = new CertificatePinner.Builder();
            for (Map.Entry<String, List<String>> entry : config.certificatePins().entrySet()) {
                for (String pin : entry.getValue()) {
                    pinner.add(entry.getKey(), pin);
                }
            }
            builder.certificatePinner(pinner.build());
        }
    }

    @Nullable
    private static KeyManager[] prepareKeyManagers(
            @Nullable byte[] keyStoreBytes,
            @Nullable char[] password,
            @NonNull String keyStoreType) {
        if (keyStoreBytes == null || keyStoreBytes.length == 0) {
            return null;
        }
        try (ByteArrayInputStream in = new ByteArrayInputStream(keyStoreBytes)) {
            KeyStore clientKeyStore = KeyStore.getInstance(keyStoreType);
            clientKeyStore.load(in, password);
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(clientKeyStore, password);
            return kmf.getKeyManagers();
        } catch (GeneralSecurityException | IOException exception) {
            throw new IllegalArgumentException("Failed to initialize mTLS client certificate KeyStore", exception);
        }
    }

    @NonNull
    private static X509TrustManager defaultTrustManager() {
        try {
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init((KeyStore) null);
            return pickX509(tmf.getTrustManagers());
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Failed to load default system X509TrustManager", exception);
        }
    }

    @NonNull
    private static X509TrustManager trustManagerForPemCertificates(@NonNull List<String> pems) {
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
            keyStore.load(null, null);
            int index = 0;
            for (String pem : pems) {
                try (ByteArrayInputStream in = new ByteArrayInputStream(pem.getBytes(StandardCharsets.UTF_8))) {
                    Certificate cert = factory.generateCertificate(in);
                    keyStore.setCertificateEntry("yo-cert-" + index++, cert);
                }
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(keyStore);
            return pickX509(tmf.getTrustManagers());
        } catch (GeneralSecurityException | IOException exception) {
            throw new IllegalArgumentException("Failed to initialize SSL trust manager from PEM certificates", exception);
        }
    }

    @NonNull
    private static X509TrustManager pickX509(@NonNull TrustManager[] managers) {
        for (TrustManager tm : managers) {
            if (tm instanceof X509TrustManager x509) {
                return x509;
            }
        }
        throw new IllegalStateException("No X509TrustManager found");
    }

    @NonNull
    private static SSLContext createSslContext(
            @Nullable KeyManager[] keyManagers,
            @NonNull X509TrustManager trustManager) {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keyManagers, new TrustManager[]{trustManager}, null);
            return context;
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Failed to initialize TLS SSLContext", exception);
        }
    }
}
