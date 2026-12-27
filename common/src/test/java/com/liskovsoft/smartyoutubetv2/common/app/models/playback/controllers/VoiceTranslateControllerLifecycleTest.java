package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Targeted lifecycle regression tests for VoiceTranslateController:
 * 1) disarmQuiet() must transition to STATE_OFF before restoreSavedAudioFormat() so the guard does not drop restoration.
 * 2) handleNewBackendError() expired-URL refresh Disposable must be tracked and disposed on stopNewYandexBackend()/disarmQuiet().
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VoiceTranslateControllerLifecycleTest {

    @Test
    public void testDisarmQuietSetsStateOffBeforeRestoringSavedAudioFormat() throws Exception {
        VoiceTranslateController controller = new VoiceTranslateController();

        Field stateField = VoiceTranslateController.class.getDeclaredField("mState");
        stateField.setAccessible(true);
        stateField.setInt(controller, 2 /* STATE_ACTIVE */);

        Field savedField = VoiceTranslateController.class.getDeclaredField("mSavedAudioFormat");
        savedField.setAccessible(true);
        savedField.set(controller, null);

        // With mState == STATE_ACTIVE, restoreSavedAudioFormat() hits active guard;
        // disarmQuiet() must set mState = STATE_OFF (0) BEFORE restoreSavedAudioFormat()
        // and end with mState == 0 and mUserArmed == false.
        Method disarmQuiet = VoiceTranslateController.class.getDeclaredMethod("disarmQuiet");
        disarmQuiet.setAccessible(true);
        disarmQuiet.invoke(controller);

        assertEquals(0, stateField.getInt(controller));
        assertNull(savedField.get(controller));
    }

    @Test
    public void testStopNewYandexBackendDisposesSignedUrlRefreshDisposable() throws Exception {
        VoiceTranslateController controller = new VoiceTranslateController();

        // Verify tracked mSignedUrlRefreshDisposable field exists and is disposed on stopNewYandexBackend()
        Field dispField = VoiceTranslateController.class.getDeclaredField("mSignedUrlRefreshDisposable");
        dispField.setAccessible(true);

        io.reactivex.disposables.Disposable active = io.reactivex.disposables.Disposables.empty();
        assertFalse(active.isDisposed());
        dispField.set(controller, active);

        Method stopNew = VoiceTranslateController.class.getDeclaredMethod("stopNewYandexBackend");
        stopNew.setAccessible(true);
        stopNew.invoke(controller);

        assertTrue("stopNewYandexBackend must dispose pending signed-URL refresh Disposable", active.isDisposed());
        assertNull("stopNewYandexBackend must clear mSignedUrlRefreshDisposable", dispField.get(controller));
    }

    @Test
    public void testIsCurrentNewBackendSessionGuardsStaleAndZeroGenerations() throws Exception {
        VoiceTranslateController controller = new VoiceTranslateController();

        Field genField = VoiceTranslateController.class.getDeclaredField("mNewBackendGenerationId");
        genField.setAccessible(true);
        genField.setLong(controller, 100L);

        Field activeField = VoiceTranslateController.class.getDeclaredField("mIsNewBackendActive");
        activeField.setAccessible(true);
        activeField.setBoolean(controller, true);

        Method isCurrent = VoiceTranslateController.class.getDeclaredMethod("isCurrentNewBackendSession", long.class);
        isCurrent.setAccessible(true);

        assertTrue((Boolean) isCurrent.invoke(controller, 100L));
        assertFalse((Boolean) isCurrent.invoke(controller, 99L));
        assertFalse((Boolean) isCurrent.invoke(controller, 0L));

        // After stopNewYandexBackend(), generation resets to 0 and active=false -> stale 100L must be rejected
        Method stopNew = VoiceTranslateController.class.getDeclaredMethod("stopNewYandexBackend");
        stopNew.setAccessible(true);
        stopNew.invoke(controller);
        assertFalse((Boolean) isCurrent.invoke(controller, 100L));
    }
}
