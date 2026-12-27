package com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu;

import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.SignInService;
import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.reactivex.Completable;
import io.reactivex.Single;

/**
 * Authoritative subscription state contract and cross-menu pending mutation guard
 * for the long-OK video context menu.
 */
public final class VoxSubscriptionStateContract {
    public enum State {
        SUBSCRIBED,
        NOT_SUBSCRIBED,
        LOADING,
        UNKNOWN_ERROR,
        SIGNED_OUT,
        MUTATING
    }

    public static final class LookupResult {
        public final State state;
        public final String channelId;
        public final String author;

        public LookupResult(State state, String channelId, String author) {
            this.state = state;
            this.channelId = channelId;
            this.author = author;
        }
    }

    public interface Source {
        Single<LookupResult> lookupSubscriptionState(Account account, Video video);
        Completable subscribe(Account account, Video video);
        Completable unsubscribe(Account account, Video video);
    }

    public interface MutationCompletionListener {
        void onMutationFinished(boolean success, State resultingState);
    }

    private static final Map<String, State> sPendingMutations = new ConcurrentHashMap<>();
    private static final Map<String, MutationCompletionListener> sPendingListeners = new ConcurrentHashMap<>();

    private VoxSubscriptionStateContract() {
    }

    public static String getAccountKey(SignInService signInService) {
        if (signInService == null || !signInService.isSigned()) {
            return "SIGNED_OUT";
        }
        return getAccountKey(signInService.getSelectedAccount());
    }

    public static String getAccountKey(Account account) {
        if (account == null || account.isEmpty()) {
            return "SIGNED_OUT";
        }
        if (account.getEmail() != null && !account.getEmail().isEmpty()) {
            return account.getEmail();
        }
        if (account.getName() != null && !account.getName().isEmpty()) {
            return account.getName() + "#" + account.getId();
        }
        return "acct#" + account.getId();
    }

    public static String getChannelKey(Video video) {
        if (video == null) {
            return "";
        }
        if (video.channelId != null && !video.channelId.isEmpty()) {
            return video.channelId;
        }
        return video.videoId != null ? "vid:" + video.videoId : "";
    }

    public static String getMutationKey(String accountKey, Video video) {
        String channelKey = getChannelKey(video);
        if (channelKey.isEmpty()) {
            return "";
        }
        return (accountKey != null ? accountKey : "SIGNED_OUT") + "|" + channelKey;
    }

    public static boolean isMutationPending(String accountKey, Video video) {
        String key = getMutationKey(accountKey, video);
        return !key.isEmpty() && sPendingMutations.containsKey(key);
    }

    public static State getPendingMutationTarget(String accountKey, Video video) {
        String key = getMutationKey(accountKey, video);
        return key.isEmpty() ? null : sPendingMutations.get(key);
    }

    public static void markMutationPendingByKey(String key, State targetState) {
        if (key != null && !key.isEmpty() && targetState != null) {
            sPendingMutations.put(key, targetState);
        }
    }

    public static void markMutationPending(String accountKey, Video video, State targetState) {
        markMutationPendingByKey(getMutationKey(accountKey, video), targetState);
    }

    public static void clearMutationPendingByKey(String key, boolean success, State resultingState) {
        if (key != null && !key.isEmpty()) {
            sPendingMutations.remove(key);
            MutationCompletionListener listener = sPendingListeners.remove(key);
            if (listener != null) {
                listener.onMutationFinished(success, resultingState);
            }
        }
    }

    public static void clearMutationPending(String accountKey, Video video, boolean success, State resultingState) {
        clearMutationPendingByKey(getMutationKey(accountKey, video), success, resultingState);
    }

    public static void registerPendingListener(String accountKey, Video video, MutationCompletionListener listener) {
        String key = getMutationKey(accountKey, video);
        if (!key.isEmpty() && listener != null) {
            sPendingListeners.put(key, listener);
        }
    }

    public static void clearAllPendingMutationsForTest() {
        sPendingMutations.clear();
        sPendingListeners.clear();
    }

    /**
     * Default production source backed by MediaServiceCore.
     * Note: MediaItemMetadata.isSubscribed() collapses missing fields to false and has no
     * channel-only lookup without videoId, so false or channel-only lookups truthfully report
     * UNKNOWN_ERROR (BLOCKED_SUBSCRIPTION_STATE_SOURCE) rather than guessing NOT_SUBSCRIBED.
     */
    public static Source createDefaultSource(SignInService signInService, MediaItemService mediaItemService) {
        return new Source() {
            @Override
            public Single<LookupResult> lookupSubscriptionState(Account account, Video video) {
                if (signInService == null || !signInService.isSigned()) {
                    return Single.just(new LookupResult(State.SIGNED_OUT,
                            video != null ? video.channelId : null,
                            video != null ? video.author : null));
                }
                if (video == null || !video.hasVideo() || mediaItemService == null) {
                    return Single.just(new LookupResult(State.UNKNOWN_ERROR,
                            video != null ? video.channelId : null,
                            video != null ? video.author : null));
                }
                return mediaItemService.getMetadataObserve(video.videoId)
                        .firstOrError()
                        .map(metadata -> mapMetadata(metadata, video))
                        .onErrorReturnItem(new LookupResult(State.UNKNOWN_ERROR, video.channelId, video.author));
            }

            private LookupResult mapMetadata(MediaItemMetadata metadata, Video fallback) {
                if (metadata == null || metadata.getChannelId() == null || metadata.getChannelId().isEmpty()) {
                    return new LookupResult(State.UNKNOWN_ERROR,
                            fallback != null ? fallback.channelId : null,
                            fallback != null ? fallback.author : null);
                }
                // Positive isSubscribed() is authoritative when true; false cannot distinguish
                // unsubscribed from omitted field in pinned MediaServiceCore (BLOCKED_SUBSCRIPTION_STATE_SOURCE).
                State state = metadata.isSubscribed() ? State.SUBSCRIBED : State.UNKNOWN_ERROR;
                return new LookupResult(state, metadata.getChannelId(), metadata.getAuthor());
            }

            @Override
            public Completable subscribe(Account account, Video video) {
                if (mediaItemService == null || video == null || video.channelId == null || video.channelId.isEmpty()) {
                    return Completable.error(new IllegalStateException("Missing channelId for subscribe"));
                }
                return mediaItemService.subscribeObserve(video.channelId).ignoreElements();
            }

            @Override
            public Completable unsubscribe(Account account, Video video) {
                if (mediaItemService == null || video == null || video.channelId == null || video.channelId.isEmpty()) {
                    return Completable.error(new IllegalStateException("Missing channelId for unsubscribe"));
                }
                return mediaItemService.unsubscribeObserve(video.channelId).ignoreElements();
            }
        };
    }
}
