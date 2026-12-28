package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;

/**
 * TLS / SSL 与证书固定配置。
 */
public final class NetworkSslConfig {

    @Nullable
    private final SSLSocketFactory sslSocketFactory;
    @Nullable
    private final X509TrustManager trustManager;
    @Nullable
    private final HostnameVerifier hostnameVerifier;
    private final Map<String, List<String>> certificatePins;
    private final List<String> trustedCertificatesPem;
    @Nullable
    private final byte[] clientKeyStoreBytes;
    @Nullable
    private final char[] clientKeyStorePassword;
    private final String clientKeyStoreType;

    private NetworkSslConfig(Builder builder) {
        this.sslSocketFactory = builder.sslSocketFactory;
        this.trustManager = builder.trustManager;
        this.hostnameVerifier = builder.hostnameVerifier;
        Map<String, List<String>> copyPins = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : builder.certificatePins.entrySet()) {
            copyPins.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        this.certificatePins = Collections.unmodifiableMap(copyPins);
        this.trustedCertificatesPem = List.copyOf(builder.trustedCertificatesPem);
        this.clientKeyStoreBytes = builder.clientKeyStoreBytes == null ? null : builder.clientKeyStoreBytes.clone();
        this.clientKeyStorePassword = builder.clientKeyStorePassword == null
                ? null : builder.clientKeyStorePassword.clone();
        this.clientKeyStoreType = builder.clientKeyStoreType;
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    @Nullable
    public SSLSocketFactory sslSocketFactory() {
        return sslSocketFactory;
    }

    @Nullable
    public X509TrustManager trustManager() {
        return trustManager;
    }

    @Nullable
    public HostnameVerifier hostnameVerifier() {
        return hostnameVerifier;
    }

    @NonNull
    public Map<String, List<String>> certificatePins() {
        return certificatePins;
    }

    @NonNull
    public List<String> trustedCertificatesPem() {
        return trustedCertificatesPem;
    }

    @Nullable
    public byte[] clientKeyStoreBytes() {
        return clientKeyStoreBytes == null ? null : clientKeyStoreBytes.clone();
    }

    @Nullable
    public char[] clientKeyStorePassword() {
        return clientKeyStorePassword == null ? null : clientKeyStorePassword.clone();
    }

    @NonNull
    public String clientKeyStoreType() {
        return clientKeyStoreType;
    }

    public static final class Builder {
        @Nullable
        private SSLSocketFactory sslSocketFactory;
        @Nullable
        private X509TrustManager trustManager;
        @Nullable
        private HostnameVerifier hostnameVerifier;
        private final Map<String, List<String>> certificatePins = new LinkedHashMap<>();
        private final java.util.ArrayList<String> trustedCertificatesPem = new java.util.ArrayList<>();
        @Nullable
        private byte[] clientKeyStoreBytes;
        @Nullable
        private char[] clientKeyStorePassword;
        private String clientKeyStoreType = "PKCS12";

        @NonNull
        public Builder sslSocketFactory(
                @NonNull SSLSocketFactory sslSocketFactory,
                @NonNull X509TrustManager trustManager) {
            this.sslSocketFactory = Objects.requireNonNull(sslSocketFactory, "sslSocketFactory");
            this.trustManager = Objects.requireNonNull(trustManager, "trustManager");
            return this;
        }

        @NonNull
        public Builder hostnameVerifier(@NonNull HostnameVerifier hostnameVerifier) {
            this.hostnameVerifier = Objects.requireNonNull(hostnameVerifier, "hostnameVerifier");
            return this;
        }

        @NonNull
        public Builder pin(@NonNull String pattern, @NonNull List<String> pins) {
            Objects.requireNonNull(pattern, "pattern");
            Objects.requireNonNull(pins, "pins");
            certificatePins.put(pattern, List.copyOf(pins));
            return this;
        }

        @NonNull
        public Builder addTrustedCertificatePem(@NonNull String pem) {
            Objects.requireNonNull(pem, "pem");
            trustedCertificatesPem.add(pem);
            return this;
        }

        /** 配置 mTLS 客户端证书 KeyStore（默认类型 PKCS12）。 */
        @NonNull
        public Builder clientCertificate(
                @NonNull byte[] keyStoreBytes,
                @Nullable char[] password,
                @Nullable String keyStoreType) {
            this.clientKeyStoreBytes = Objects.requireNonNull(keyStoreBytes, "keyStoreBytes").clone();
            this.clientKeyStorePassword = password == null ? null : password.clone();
            this.clientKeyStoreType = (keyStoreType == null || keyStoreType.isBlank()) ? "PKCS12" : keyStoreType;
            return this;
        }

        @NonNull
        public NetworkSslConfig build() {
            return new NetworkSslConfig(this);
        }
    }
}
