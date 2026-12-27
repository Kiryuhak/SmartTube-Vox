package com.liskovsoft.smartyoutubetv2.common.app.presenters;

import android.content.Context;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * R118 #128: Verify pinned playlist routing in BrowsePresenter uses grid mapping
 * (ChannelUploadsPresenter) rather than row mapping (ChannelPresenter).
 */
@RunWith(RobolectricTestRunner.class)
public class BrowsePresenterPinnedPlaylistR118Test {

    private Context mContext;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        AppPrefs.unhold();
        BrowsePresenter.unhold();
    }

    @After
    public void tearDown() {
        BrowsePresenter.unhold();
        AppPrefs.unhold();
    }

    @Test
    public void pinnedPlaylist_usesGridSectionAndDoesNotRouteToChannelRows() throws Exception {
        BrowsePresenter presenter = BrowsePresenter.instance(mContext);

        Video pinnedPlaylist = new Video();
        pinnedPlaylist.playlistId = "PL1234567890";
        pinnedPlaylist.channelId = "UC_CHANNEL_ID";
        pinnedPlaylist.itemType = MediaItem.TYPE_PLAYLIST;
        pinnedPlaylist.title = "Pinned Playlist";
        pinnedPlaylist.sectionId = -1;

        assertTrue("Pinned playlist must be recognized as playlist-as-channel", pinnedPlaylist.isPlaylistAsChannel());

        Method enableRowsMethod = BrowsePresenter.class.getDeclaredMethod("enableRows", Video.class);
        enableRowsMethod.setAccessible(true);
        boolean useRows = (boolean) enableRowsMethod.invoke(presenter, pinnedPlaylist);
        assertFalse("Pinned playlist must NOT route to pinned channel rows", useRows);

        Method createSectionMethod = BrowsePresenter.class.getDeclaredMethod("createPinnedSection", Video.class);
        createSectionMethod.setAccessible(true);
        BrowseSection section = (BrowseSection) createSectionMethod.invoke(presenter, pinnedPlaylist);
        assertEquals(BrowseSection.TYPE_GRID, section.getType());
    }
}
