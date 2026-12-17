package com.ggec.iot.data.ai.store;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.testing.ai.MemorySecretStore;

import org.junit.Test;

import java.util.Map;

public class SeededSecretStoreTest {

    private static final String ALIAS = EncryptedCredentialStore.voiceAlias(AiVoiceModel.CHATGPT);
    private static final String BUILTIN_KEY = "sk-builtin-default";

    @Test
    public void seedsBuiltinKeyOnceOnFirstAccess() {
        MemorySecretStore raw = new MemorySecretStore();
        SeededSecretStore store = new SeededSecretStore(raw, Map.of(ALIAS, BUILTIN_KEY));

        assertEquals(BUILTIN_KEY, store.get(ALIAS));
        assertEquals(BUILTIN_KEY, raw.secrets.get(ALIAS));
    }

    @Test
    public void userModificationPersistsAcrossRestart() {
        MemorySecretStore raw = new MemorySecretStore();
        SeededSecretStore first = new SeededSecretStore(raw, Map.of(ALIAS, BUILTIN_KEY));
        first.put(ALIAS, "sk-user-custom");

        SeededSecretStore restarted = new SeededSecretStore(raw, Map.of(ALIAS, BUILTIN_KEY));
        assertEquals("sk-user-custom", restarted.get(ALIAS));
    }

    @Test
    public void userClearIsNotOverwrittenOnRestart() {
        MemorySecretStore raw = new MemorySecretStore();
        SeededSecretStore first = new SeededSecretStore(raw, Map.of(ALIAS, BUILTIN_KEY));
        assertEquals(BUILTIN_KEY, first.get(ALIAS));
        first.remove(ALIAS);

        SeededSecretStore restarted = new SeededSecretStore(raw, Map.of(ALIAS, BUILTIN_KEY));
        assertNull(restarted.get(ALIAS));
    }

    @Test
    public void existingStoredKeyIsPreservedWhenFirstWrapping() {
        MemorySecretStore raw = new MemorySecretStore();
        raw.secrets.put(ALIAS, "sk-existing-before-upgrade");

        SeededSecretStore store = new SeededSecretStore(raw, Map.of(ALIAS, BUILTIN_KEY));
        assertEquals("sk-existing-before-upgrade", store.get(ALIAS));
    }
}
