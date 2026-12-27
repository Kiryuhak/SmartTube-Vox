package com.liskovsoft.smartyoutubetv2.common.app.presenters;

import com.liskovsoft.mediaserviceinterfaces.ContentService;
import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import io.reactivex.Observable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

@RunWith(RobolectricTestRunner.class)
public class ChannelUploadsPresenterRealTest {

    @Test
    public void obtainUploadsObservable_normalizesPlaylistPrefixAndHandlesEmptyReloadKey() {
        List<String> requestedBrowseKeys = new ArrayList<>();
        ContentService fakeContentService = (ContentService) Proxy.newProxyInstance(
                ContentService.class.getClassLoader(),
                new Class<?>[]{ContentService.class},
                (proxy, method, args) -> {
                    if ("getGroupObserve".equals(method.getName()) && args != null && args.length == 1 && args[0] instanceof String) {
                        requestedBrowseKeys.add((String) args[0]);
                        return Observable.empty();
                    }
                    return Observable.empty();
                }
        );
        MediaItemService fakeMediaService = (MediaItemService) Proxy.newProxyInstance(
                MediaItemService.class.getClassLoader(),
                new Class<?>[]{MediaItemService.class},
                (proxy, method, args) -> Observable.empty()
        );

        ChannelUploadsPresenter presenter = new ChannelUploadsPresenter(RuntimeEnvironment.getApplication()) {
            @Override
            protected ContentService getContentService() {
                return fakeContentService;
            }

            @Override
            protected MediaItemService getMediaItemService() {
                return fakeMediaService;
            }
        };

        Video plainPlaylist = new Video();
        plainPlaylist.playlistId = "PL12345";
        plainPlaylist.reloadPageKey = "";
        Observable<MediaGroup> obs1 = presenter.obtainUploadsObservable(plainPlaylist);
        assertNotNull(obs1);
        assertEquals("VLPL12345", plainPlaylist.reloadPageKey);

        Video alreadyVl = new Video();
        alreadyVl.playlistId = "VLWL";
        Observable<MediaGroup> obs2 = presenter.obtainUploadsObservable(alreadyVl);
        assertNotNull(obs2);
        assertEquals("VLWL", alreadyVl.reloadPageKey);

        assertEquals(2, requestedBrowseKeys.size());
        assertEquals("VLPL12345", requestedBrowseKeys.get(0));
        assertEquals("VLWL", requestedBrowseKeys.get(1));
    }
}
