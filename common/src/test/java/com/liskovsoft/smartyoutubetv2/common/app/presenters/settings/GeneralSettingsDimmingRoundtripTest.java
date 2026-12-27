package com.liskovsoft.smartyoutubetv2.common.app.presenters.settings;

import android.content.Context;
import android.os.Looper;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionCategory;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * R246 vNext.75: Scoped host-side verification of GeneralSettingsPresenter Screen Dimming
 * amount & timeout radio options and persistence across GeneralData reload.
 */
@RunWith(RobolectricTestRunner.class)
public class GeneralSettingsDimmingRoundtripTest {

    private Context mContext;

    @Before
    public void setUp() throws Exception {
        mContext = RuntimeEnvironment.getApplication();
        resetSingletons();
    }

    @After
    public void tearDown() throws Exception {
        resetSingletons();
    }

    private static void resetSingletons() throws Exception {
        Field gd = GeneralData.class.getDeclaredField("sInstance");
        gd.setAccessible(true);
        gd.set(null, null);
        AppPrefs.unhold();
    }

    private static void clearDialog(AppDialogPresenter dialog) throws Exception {
        Method clear = AppDialogPresenter.class.getDeclaredMethod("clear");
        clear.setAccessible(true);
        clear.invoke(dialog);
    }

    @SuppressWarnings("unchecked")
    private static List<OptionCategory> getCategories(AppDialogPresenter dialog) throws Exception {
        Field cats = AppDialogPresenter.class.getDeclaredField("mCategories");
        cats.setAccessible(true);
        return (List<OptionCategory>) cats.get(dialog);
    }

    @Test
    public void screenDimmingOptions_persistAcrossGeneralDataReload() throws Exception {
        GeneralSettingsPresenter settingsPresenter = GeneralSettingsPresenter.instance(mContext);
        AppDialogPresenter dialog = AppDialogPresenter.instance(mContext);
        clearDialog(dialog);

        Method amountMethod = GeneralSettingsPresenter.class.getDeclaredMethod(
                "appendScreenDimmingAmountCategory", AppDialogPresenter.class);
        amountMethod.setAccessible(true);
        amountMethod.invoke(settingsPresenter, dialog);

        List<OptionCategory> categories = getCategories(dialog);
        assertEquals(1, categories.size());
        assertEquals(mContext.getString(R.string.screen_dimming_amount), categories.get(0).title);

        OptionItem target50 = null;
        for (OptionItem item : categories.get(0).options) {
            if ("50%".equals(String.valueOf(item.getTitle()))) {
                target50 = item;
                break;
            }
        }
        assertNotNull("Expected 50% dimming option", target50);
        target50.onSelect(true);

        assertEquals(50, GeneralData.instance(mContext).getScreensaverDimmingPercents());

        // Flush delayed persistStateInt (10s debounce) and simulate cold reload of singleton prefs
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS);
        resetSingletons();
        assertEquals(50, GeneralData.instance(mContext).getScreensaverDimmingPercents());

        dialog = AppDialogPresenter.instance(mContext);
        clearDialog(dialog);
        amountMethod.invoke(GeneralSettingsPresenter.instance(mContext), dialog);
        boolean found50Selected = false;
        boolean found80Unselected = false;
        for (OptionItem item : getCategories(dialog).get(0).options) {
            if ("50%".equals(String.valueOf(item.getTitle()))) {
                assertTrue("50% should remain selected after reload", item.isSelected());
                found50Selected = true;
            } else if ("80%".equals(String.valueOf(item.getTitle()))) {
                assertFalse("80% default should be unselected", item.isSelected());
                found80Unselected = true;
            }
        }
        assertTrue(found50Selected && found80Unselected);
    }
}
