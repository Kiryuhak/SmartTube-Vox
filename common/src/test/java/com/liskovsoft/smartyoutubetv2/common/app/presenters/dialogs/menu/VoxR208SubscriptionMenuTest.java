package com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu;

import android.content.Context;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.SignInService;
import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.atomic.AtomicInteger;

import io.reactivex.Completable;
import io.reactivex.Observable;
import io.reactivex.Single;
import io.reactivex.subjects.CompletableSubject;
import io.reactivex.subjects.SingleSubject;

import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VoxR208SubscriptionMenuTest {
    private Context context;
    private VideoMenuPresenter presenter;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.setTheme(android.R.style.Theme_Material);
        VoxSubscriptionStateContract.clearAllPendingMutationsForTest();
        presenter = VideoMenuPresenter.instance(context);
    }

    @After
    public void tearDown() {
        VoxSubscriptionStateContract.clearAllPendingMutationsForTest();
        presenter.setSyntheticSignedInAccountForTest(null);
        presenter.setSubscriptionStateSourceForTest(null);
    }

    private Account makeAccount(int id, String name) {
        return new Account() {
            @Override public int getId() { return id; }
            @Override public String getName() { return name; }
            @Override public String getEmail() { return name + "@example.invalid"; }
            @Override public String getAvatarImageUrl() { return null; }
            @Override public boolean isSelected() { return true; }
            @Override public boolean isEmpty() { return false; }
        };
    }

    private Video makeVideo(String vid, String chId) {
        Video v = Video.from(vid);
        v.title = "Title " + vid;
        v.author = "Author " + chId;
        v.channelId = chId;
        return v;
    }

    private int getSpanColor(CharSequence cs) {
        assertTrue("Expected Spanned colored text", cs instanceof Spanned);
        ForegroundColorSpan[] spans = ((Spanned) cs).getSpans(0, cs.length(), ForegroundColorSpan.class);
        assertTrue("Expected ForegroundColorSpan", spans.length > 0);
        return spans[0].getForegroundColor();
    }

    @Test
    public void testSubscribedAndNotSubscribedLabelsColorsAndNoSubscriptionTabInference() {
        presenter.setSyntheticSignedInAccountForTest(makeAccount(1, "acct1"));
        Video v = makeVideo("v1", "ch1");
        v.isSubscribed = true; // stale flag must NOT bypass authoritative lookup

        SingleSubject<VoxSubscriptionStateContract.LookupResult> lookup = SingleSubject.create();
        presenter.setSubscriptionStateSourceForTest(new VoxSubscriptionStateContract.Source() {
            @Override
            public Single<VoxSubscriptionStateContract.LookupResult> lookupSubscriptionState(Account a, Video video) {
                return lookup;
            }
            @Override public Completable subscribe(Account a, Video video) { return Completable.complete(); }
            @Override public Completable unsubscribe(Account a, Video video) { return Completable.complete(); }
        });

        presenter.showMenu(v);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(VoxSubscriptionStateContract.State.LOADING, presenter.getSubscriptionStateForTest());
        OptionItem item = presenter.getSubscribeOptionItemForTest();
        assertNotNull(item);
        assertFalse(item.isEnabled());

        // Resolve NOT_SUBSCRIBED even though belongsToSubscriptions was true
        lookup.onSuccess(new VoxSubscriptionStateContract.LookupResult(
                VoxSubscriptionStateContract.State.NOT_SUBSCRIBED, "ch1", "Author ch1"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(VoxSubscriptionStateContract.State.NOT_SUBSCRIBED, presenter.getSubscriptionStateForTest());
        assertTrue(item.isEnabled());
        assertEquals(context.getString(R.string.subscribe_to_channel), item.getTitle().toString());
        assertTrue(item.getDescription().toString().contains(context.getString(R.string.vox_sub_state_not_subscribed)));
        assertEquals(0xFFFF7777, getSpanColor(item.getDescription()));
        android.text.style.RelativeSizeSpan[] sizeSpans = ((Spanned) item.getDescription())
                .getSpans(0, item.getDescription().length(), android.text.style.RelativeSizeSpan.class);
        assertTrue("Expected RelativeSizeSpan on status", sizeSpans.length > 0);
        assertEquals(1.2f, sizeSpans[0].getSizeChange(), 0.01f);

        // Now test SUBSCRIBED
        presenter.setSubscriptionStateSourceForTest(new VoxSubscriptionStateContract.Source() {
            @Override
            public Single<VoxSubscriptionStateContract.LookupResult> lookupSubscriptionState(Account a, Video video) {
                return Single.just(new VoxSubscriptionStateContract.LookupResult(
                        VoxSubscriptionStateContract.State.SUBSCRIBED, "ch1", "Author ch1"));
            }
            @Override public Completable subscribe(Account a, Video video) { return Completable.complete(); }
            @Override public Completable unsubscribe(Account a, Video video) { return Completable.complete(); }
        });
        presenter.showMenu(makeVideo("v2", "ch1"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        OptionItem item2 = presenter.getSubscribeOptionItemForTest();
        assertEquals(VoxSubscriptionStateContract.State.SUBSCRIBED, presenter.getSubscriptionStateForTest());
        assertEquals(context.getString(R.string.unsubscribe_from_channel), item2.getTitle().toString());
        assertTrue(item2.getDescription().toString().contains(context.getString(R.string.vox_sub_state_subscribed)));
        assertEquals(0xFF81E69A, getSpanColor(item2.getDescription()));
    }

    @Test
    public void testAuthoritativeMutationBothDirectionsFailureAndRetry() {
        presenter.setSyntheticSignedInAccountForTest(makeAccount(1, "acct1"));
        AtomicInteger callbackAction = new AtomicInteger(-1);
        CompletableSubject subOp = CompletableSubject.create();
        CompletableSubject unsubOp = CompletableSubject.create();
        AtomicInteger lookupCount = new AtomicInteger(0);

        presenter.setSubscriptionStateSourceForTest(new VoxSubscriptionStateContract.Source() {
            @Override
            public Single<VoxSubscriptionStateContract.LookupResult> lookupSubscriptionState(Account a, Video video) {
                int c = lookupCount.incrementAndGet();
                return Single.just(new VoxSubscriptionStateContract.LookupResult(
                        c == 1 ? VoxSubscriptionStateContract.State.NOT_SUBSCRIBED : VoxSubscriptionStateContract.State.SUBSCRIBED,
                        "ch1", "Author ch1"));
            }
            @Override public Completable subscribe(Account a, Video video) { return subOp; }
            @Override public Completable unsubscribe(Account a, Video video) { return unsubOp; }
        });

        Video v = makeVideo("v1", "ch1");
        presenter.showMenu(v, (videoItem, action) -> callbackAction.set(action));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        OptionItem item = presenter.getSubscribeOptionItemForTest();
        AtomicInteger inPlaceUpdates = new AtomicInteger(0);
        item.setUpdateListener(inPlaceUpdates::incrementAndGet);

        // Click -> MUTATING (not optimistically SUBSCRIBED yet!)
        item.onSelect(true);
        assertEquals(VoxSubscriptionStateContract.State.MUTATING, presenter.getSubscriptionStateForTest());
        assertFalse(v.isSubscribed);
        assertFalse(item.isEnabled());

        // Complete subscribe -> SUBSCRIBED
        subOp.onComplete();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(VoxSubscriptionStateContract.State.SUBSCRIBED, presenter.getSubscriptionStateForTest());
        assertTrue(v.isSubscribed);
        assertTrue(item.isEnabled());
        assertTrue(inPlaceUpdates.get() >= 2);

        // Click unsubscribe -> fail -> UNKNOWN_ERROR (truthful failure, no false success!)
        item.onSelect(true);
        assertEquals(VoxSubscriptionStateContract.State.MUTATING, presenter.getSubscriptionStateForTest());
        unsubOp.onError(new RuntimeException("network error"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(VoxSubscriptionStateContract.State.UNKNOWN_ERROR, presenter.getSubscriptionStateForTest());
        assertEquals(0xFFFFD166, getSpanColor(item.getDescription()));
        assertEquals(-1, callbackAction.get());

        // Explicit retry on UNKNOWN_ERROR triggers fresh lookup
        item.onSelect(true);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(2, lookupCount.get());
        assertEquals(VoxSubscriptionStateContract.State.SUBSCRIBED, presenter.getSubscriptionStateForTest());
    }

    @Test
    public void testDoubleClickBlockedAndCrossMenuPendingGuard() {
        presenter.setSyntheticSignedInAccountForTest(makeAccount(1, "acct1"));
        AtomicInteger writeCalls = new AtomicInteger(0);
        CompletableSubject subOp = CompletableSubject.create();

        presenter.setSubscriptionStateSourceForTest(new VoxSubscriptionStateContract.Source() {
            @Override
            public Single<VoxSubscriptionStateContract.LookupResult> lookupSubscriptionState(Account a, Video video) {
                return Single.just(new VoxSubscriptionStateContract.LookupResult(
                        VoxSubscriptionStateContract.State.NOT_SUBSCRIBED, "ch1", "Author ch1"));
            }
            @Override
            public Completable subscribe(Account a, Video video) {
                writeCalls.incrementAndGet();
                return subOp;
            }
            @Override public Completable unsubscribe(Account a, Video video) { return Completable.complete(); }
        });

        presenter.showMenu(makeVideo("v1", "ch1"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        OptionItem item1 = presenter.getSubscribeOptionItemForTest();
        item1.onSelect(true);
        item1.onSelect(true); // rapid duplicate OK
        assertEquals(1, writeCalls.get());

        // Reopen menu for same (account, channel) while write still in-flight -> MUTATING, 0 new writes
        presenter.showMenu(makeVideo("v1_other_video_same_ch", "ch1"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(VoxSubscriptionStateContract.State.MUTATING, presenter.getSubscriptionStateForTest());
        presenter.getSubscribeOptionItemForTest().onSelect(true);
        assertEquals(1, writeCalls.get());

        // When original write completes, reopened menu transitions out of MUTATING -> SUBSCRIBED
        subOp.onComplete();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(VoxSubscriptionStateContract.State.SUBSCRIBED, presenter.getSubscriptionStateForTest());
        assertTrue(presenter.getSubscribeOptionItemForTest().isEnabled());
    }

    @Test
    public void testStaleCallbackDroppedOnChannelSwitchAndAccountSwitch() {
        presenter.setSyntheticSignedInAccountForTest(makeAccount(1, "acct1"));
        SingleSubject<VoxSubscriptionStateContract.LookupResult> slowChA = SingleSubject.create();
        SingleSubject<VoxSubscriptionStateContract.LookupResult> fastChB = SingleSubject.create();

        presenter.setSubscriptionStateSourceForTest(new VoxSubscriptionStateContract.Source() {
            @Override
            public Single<VoxSubscriptionStateContract.LookupResult> lookupSubscriptionState(Account a, Video video) {
                return "chA".equals(video.channelId) ? slowChA : fastChB;
            }
            @Override public Completable subscribe(Account a, Video video) { return Completable.complete(); }
            @Override public Completable unsubscribe(Account a, Video video) { return Completable.complete(); }
        });

        presenter.showMenu(makeVideo("vA", "chA"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        presenter.showMenu(makeVideo("vB", "chB"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        fastChB.onSuccess(new VoxSubscriptionStateContract.LookupResult(
                VoxSubscriptionStateContract.State.NOT_SUBSCRIBED, "chB", "Author B"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(VoxSubscriptionStateContract.State.NOT_SUBSCRIBED, presenter.getSubscriptionStateForTest());

        // Late callback from chA must be ignored
        slowChA.onSuccess(new VoxSubscriptionStateContract.LookupResult(
                VoxSubscriptionStateContract.State.SUBSCRIBED, "chA", "Author A"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(VoxSubscriptionStateContract.State.NOT_SUBSCRIBED, presenter.getSubscriptionStateForTest());

        // Account switch before lookup completes drops result
        SingleSubject<VoxSubscriptionStateContract.LookupResult> acct1Lookup = SingleSubject.create();
        presenter.setSubscriptionStateSourceForTest(new VoxSubscriptionStateContract.Source() {
            @Override
            public Single<VoxSubscriptionStateContract.LookupResult> lookupSubscriptionState(Account a, Video video) {
                return acct1Lookup;
            }
            @Override public Completable subscribe(Account a, Video video) { return Completable.complete(); }
            @Override public Completable unsubscribe(Account a, Video video) { return Completable.complete(); }
        });
        presenter.showMenu(makeVideo("vC", "chC"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        presenter.setSyntheticSignedInAccountForTest(makeAccount(2, "acct2"));
        acct1Lookup.onSuccess(new VoxSubscriptionStateContract.LookupResult(
                VoxSubscriptionStateContract.State.SUBSCRIBED, "chC", "Author C"));
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(VoxSubscriptionStateContract.State.LOADING, presenter.getSubscriptionStateForTest());
    }

    @Test
    public void testDefaultMediaServiceCoreSourceHonestBlockedFalseAndSignedOut() {
        final boolean[] signed = {false};
        final boolean[] subFlag = {false};
        SignInService signIn = (SignInService) Proxy.newProxyInstance(
                SignInService.class.getClassLoader(),
                new Class<?>[]{SignInService.class},
                (proxy, method, args) -> "isSigned".equals(method.getName()) ? signed[0] : null);
        MediaItemMetadata meta = (MediaItemMetadata) Proxy.newProxyInstance(
                MediaItemMetadata.class.getClassLoader(),
                new Class<?>[]{MediaItemMetadata.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getChannelId": return "ch1";
                        case "getAuthor": return "Author 1";
                        case "isSubscribed": return subFlag[0];
                        default: return null;
                    }
                });
        MediaItemService mediaItem = (MediaItemService) Proxy.newProxyInstance(
                MediaItemService.class.getClassLoader(),
                new Class<?>[]{MediaItemService.class},
                (proxy, method, args) -> "getMetadataObserve".equals(method.getName()) ? Observable.just(meta) : null);

        VoxSubscriptionStateContract.Source src = VoxSubscriptionStateContract.createDefaultSource(signIn, mediaItem);
        VoxSubscriptionStateContract.LookupResult out = src.lookupSubscriptionState(null, makeVideo("v1", "ch1")).blockingGet();
        assertEquals(VoxSubscriptionStateContract.State.SIGNED_OUT, out.state);

        // Signed in, MediaItemMetadata.isSubscribed() == false -> UNKNOWN_ERROR (BLOCKED_SUBSCRIPTION_STATE_SOURCE)
        signed[0] = true;
        subFlag[0] = false;
        VoxSubscriptionStateContract.LookupResult falseRes = src.lookupSubscriptionState(makeAccount(1, "a"), makeVideo("v1", null)).blockingGet();
        assertEquals(VoxSubscriptionStateContract.State.UNKNOWN_ERROR, falseRes.state);

        // Signed in, MediaItemMetadata.isSubscribed() == true -> SUBSCRIBED
        subFlag[0] = true;
        VoxSubscriptionStateContract.LookupResult trueRes = src.lookupSubscriptionState(makeAccount(1, "a"), makeVideo("v1", null)).blockingGet();
        assertEquals(VoxSubscriptionStateContract.State.SUBSCRIBED, trueRes.state);
    }
}
