package com.tvbox.android44.data.repository;

import android.content.Context;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.domain.model.ApiLine;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 28}, application = android.app.Application.class)
public class VodSourceSettingsTest {
    @Test public void disablingDefaultsUsesAndPersistsOnlyEnabledCustomSources() {
        Context app = RuntimeEnvironment.getApplication();
        SettingsRepository settings = new SettingsRepository(app);
        assertTrue(settings.useDefaultApis());
        assertNotNull(settings.currentApi());
        assertTrue(settings.currentApi().builtIn);
        String defaultId = settings.currentApi().id;
        ApiLine first = settings.addCustomApi("First", "https://first.example/api");
        ApiLine second = settings.addCustomApi("Second", "https://second.example/api");

        settings.setUseDefaultApis(false);
        assertEquals(2, settings.allApis().size());
        assertEquals(first.id, settings.currentApi().id);
        settings.setCurrentApi(defaultId);
        assertEquals(first.id, settings.currentApi().id);
        assertNull(settings.findEnabledApi(defaultId));
        settings = new SettingsRepository(app);
        assertFalse(settings.useDefaultApis());
        assertTrue(settings.isPreferredApi(first.id));

        settings.removeCustomApi(first.id);
        assertEquals(second.id, settings.currentApi().id);
        assertTrue(settings.isPreferredApi(second.id));
        settings.removeCustomApi(second.id);
        assertFalse(settings.useDefaultApis());
        assertTrue(settings.allApis().isEmpty());
        assertNull(settings.currentApi());

        ApiLine added = settings.addCustomApi("Added", "https://added.example/api");
        assertEquals(added.id, settings.currentApi().id);
        settings.setUseDefaultApis(true);
        assertNotNull(settings.findEnabledApi(defaultId));
        assertEquals(added.id, settings.currentApi().id);
        settings.removeCustomApi(added.id);
        assertTrue(settings.currentApi().builtIn);
    }

    @Test public void togglingDefaultsDoesNotReplaceAnAlreadySelectedCustomSource() {
        SettingsRepository settings = new SettingsRepository(RuntimeEnvironment.getApplication());
        settings.addCustomApi("First", "https://first.example/api");
        ApiLine selected = settings.addCustomApi("Selected", "https://selected.example/api");
        settings.setCurrentApi(selected.id);
        settings.setUseDefaultApis(false);
        assertEquals(selected.id, settings.currentApi().id);
        settings.setUseDefaultApis(true);
        assertEquals(selected.id, settings.currentApi().id);
        assertEquals(2, settings.customApis().size());
    }
}
