package com.yovo.lib_common.network;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.internal.core.NetworkInstallation;
import com.yovo.lib_common.network.model.NetworkClientConfig;

import org.junit.Test;

public final class YoNetworkLifecycleTest {

    @Test
    public void newClientWorksPureJvmAndInstallationReplacesCleanly() {
        NetworkClient standalone = YoNetwork.newClient();
        standalone.close();

        NetworkInstallation installation = new NetworkInstallation();
        assertFalse(installation.isInitialized());
        try {
            installation.require();
            fail("expected IllegalStateException before install");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("YoNetwork"));
        }
        assertTrue(installation.installIfNeeded(NetworkClientConfig.defaults()));
        assertFalse(installation.installIfNeeded(NetworkClientConfig.defaults()));
        assertTrue(installation.isInitialized());
        installation.install(NetworkClientConfig.defaults());
        assertTrue(installation.isInitialized());
        installation.shutdown();
        assertFalse(installation.isInitialized());
    }
}
