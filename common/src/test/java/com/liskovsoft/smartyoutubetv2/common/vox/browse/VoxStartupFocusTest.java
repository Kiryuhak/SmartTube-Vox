package com.liskovsoft.smartyoutubetv2.common.vox.browse;

import android.app.Activity;
import android.content.Context;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.service.SidebarService;
import com.liskovsoft.smartyoutubetv2.common.app.views.BrowseView;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VoxStartupFocusTest {
    private Context context;
    private GeneralData generalData;
    private SidebarService sidebarService;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        BrowsePresenter.unhold();
        AppPrefs.unhold();
        resetGeneralDataSingleton();
        generalData = GeneralData.instance(context);
        sidebarService = SidebarService.instance(context);
        generalData.setStartupFocusTarget(GeneralData.STARTUP_FOCUS_VIDEO_CARDS);
        sidebarService.setBootSectionId(MediaGroup.TYPE_HOME);
    }

    @After
    public void tearDown() throws Exception {
        generalData.setStartupFocusTarget(GeneralData.STARTUP_FOCUS_VIDEO_CARDS);
        sidebarService.setBootSectionId(MediaGroup.TYPE_HOME);
        BrowsePresenter.unhold();
        resetGeneralDataSingleton();
        AppPrefs.unhold();
    }

    private static void resetGeneralDataSingleton() throws Exception {
        Field sInst = GeneralData.class.getDeclaredField("sInstance");
        sInst.setAccessible(true);
        sInst.set(null, null);
    }

    @Test
    public void preferenceDefaultsAndUnknownNormalization_retainsVideoCards() throws Exception {
        assertEquals(GeneralData.STARTUP_FOCUS_VIDEO_CARDS, generalData.getStartupFocusTarget());
        generalData.setStartupFocusTarget(999);
        assertEquals(GeneralData.STARTUP_FOCUS_VIDEO_CARDS, generalData.getStartupFocusTarget());

        generalData.setStartupFocusTarget(GeneralData.STARTUP_FOCUS_SIDEBAR);
        assertEquals(GeneralData.STARTUP_FOCUS_SIDEBAR, generalData.getStartupFocusTarget());

        // Verify persistence across AppPrefs reload without resetting other fields
        generalData.persistNow();
        org.robolectric.shadows.ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        Field sInst = GeneralData.class.getDeclaredField("sInstance");
        sInst.setAccessible(true);
        sInst.set(null, null);
        GeneralData reloaded = GeneralData.instance(context);
        assertEquals(GeneralData.STARTUP_FOCUS_SIDEBAR, reloaded.getStartupFocusTarget());
    }

    @Test
    public void freshStartup_sidebarModeSelectsBootSectionWithoutFocusingContent() {
        generalData.setStartupFocusTarget(GeneralData.STARTUP_FOCUS_SIDEBAR);
        sidebarService.setBootSectionId(MediaGroup.TYPE_SUBSCRIPTIONS);

        RecordingBrowseView view = Robolectric.buildActivity(RecordingBrowseView.class)
                .create().start().resume().get();
        BrowsePresenter presenter = BrowsePresenter.instance(view);
        presenter.setView(view);
        presenter.onViewInitialized();

        assertFalse("Sidebar mode must pass focusOnContent=false on fresh startup", view.lastFocusOnContent);
        // When unsigned and VideoStateService is empty, BrowsePresenter falls back to TYPE_MUSIC
        int expectedIndex = view.indexOfSection(MediaGroup.TYPE_MUSIC);
        assertTrue("Music fallback section must be present", expectedIndex >= 0);
        assertEquals(expectedIndex, view.lastSelectedIndex);
    }

    @Test
    public void defaultVideoMode_andDeepLinkOverride_focusContent() {
        // Default video cards mode -> focusOnContent=true
        RecordingBrowseView viewDefault = Robolectric.buildActivity(RecordingBrowseView.class)
                .create().start().resume().get();
        BrowsePresenter p1 = BrowsePresenter.instance(viewDefault);
        p1.setView(viewDefault);
        p1.onViewInitialized();
        assertTrue(viewDefault.lastFocusOnContent);

        // Sidebar mode + explicit bootstrap section (deep link / resume) -> focusOnContent=true
        BrowsePresenter.unhold();
        generalData.setStartupFocusTarget(GeneralData.STARTUP_FOCUS_SIDEBAR);
        RecordingBrowseView viewDeep = Robolectric.buildActivity(RecordingBrowseView.class)
                .create().start().resume().get();
        BrowsePresenter p2 = BrowsePresenter.instance(viewDeep);
        p2.selectSection(MediaGroup.TYPE_HISTORY);
        p2.setView(viewDeep);
        p2.onViewInitialized();
        assertTrue("Explicit/deep-link section must still focus content", viewDeep.lastFocusOnContent);
    }

    @Test
    public void setStartupFocusTarget_persistsImmediatelyWithoutDelayedFlush() throws Exception {
        generalData.setStartupFocusTarget(GeneralData.STARTUP_FOCUS_SIDEBAR);
        Field sInst = GeneralData.class.getDeclaredField("sInstance");
        sInst.setAccessible(true);
        sInst.set(null, null);
        GeneralData reloaded = GeneralData.instance(context);
        assertEquals(GeneralData.STARTUP_FOCUS_SIDEBAR, reloaded.getStartupFocusTarget());
    }

    public static class RecordingBrowseView extends Activity implements BrowseView {
        final List<BrowseSection> sections = new ArrayList<>();
        int lastSelectedIndex = -1;
        boolean lastFocusOnContent = true;

        int indexOfSection(int id) {
            for (int i = 0; i < sections.size(); i++) {
                if (sections.get(i).getId() == id) return i;
            }
            return -1;
        }

        @Override public void addSection(int index, BrowseSection section) {
            if (index >= 0 && index <= sections.size()) sections.add(index, section);
            else sections.add(section);
        }
        @Override public void removeSection(BrowseSection category) { sections.remove(category); }
        @Override public void removeAllSections() { sections.clear(); }
        @Override public void selectSection(int index, boolean focusOnContent) {
            lastSelectedIndex = index;
            lastFocusOnContent = focusOnContent;
        }
        @Override public void updateSection(VideoGroup group) {}
        @Override public void updateSection(com.liskovsoft.smartyoutubetv2.common.app.models.data.SettingsGroup group) {}
        @Override public void clearSection(BrowseSection section) {}
        @Override public void selectSectionItem(int index) {}
        @Override public void selectSectionItem(Video item) {}
        @Override public void showError(com.liskovsoft.smartyoutubetv2.common.app.models.errors.ErrorFragmentData data) {}
        @Override public void showProgressBar(boolean show) {}
        @Override public boolean isProgressBarShowing() { return false; }
        @Override public void focusOnContent() {}
        @Override public boolean isEmpty() { return false; }
        @Override public void updateBadge() {}
    }
}
