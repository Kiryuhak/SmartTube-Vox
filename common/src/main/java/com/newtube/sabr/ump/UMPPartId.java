/*
 * Adapted from NewTube :sabr-media3 (MIT, commit 6f96a1b42bb9272935360d7e5aec34d35f2753f0)
 * and VOX exoplayer-amzn-2.10.6/library/sabr (Apache-2.0, tv-legacy ccb01fc4ad6e573eec7c23bb0b590fa51947727d).
 */
package com.newtube.sabr.ump;

/** Relevant identifiers retained from tv-legacy's UMPPartId (see module PROVENANCE). */
public final class UMPPartId {
    public static final int UNKNOWN = -1;
    public static final int ONESIE_HEADER = 10;
    public static final int ONESIE_DATA = 11;
    public static final int ONESIE_ENCRYPTED_MEDIA = 12;
    public static final int MEDIA_HEADER = 20;
    public static final int MEDIA = 21;
    public static final int MEDIA_END = 22;
    public static final int LIVE_METADATA = 31;
    public static final int HOSTNAME_CHANGE_HINT = 32;
    public static final int LIVE_METADATA_PROMISE = 33;
    public static final int LIVE_METADATA_PROMISE_CANCELLATION = 34;
    public static final int NEXT_REQUEST_POLICY = 35;
    public static final int USTREAMER_VIDEO_AND_FORMAT_DATA = 36;
    public static final int FORMAT_SELECTION_CONFIG = 37;
    public static final int USTREAMER_SELECTED_MEDIA_STREAM = 38;
    public static final int FORMAT_INITIALIZATION_METADATA = 42;
    public static final int SABR_REDIRECT = 43;
    public static final int SABR_ERROR = 44;
    public static final int SABR_SEEK = 45;
    public static final int RELOAD_PLAYER_RESPONSE = 46;
    public static final int PLAYBACK_START_POLICY = 47;
    public static final int ALLOWED_CACHED_FORMATS = 48;
    public static final int START_BW_SAMPLING_HINT = 49;
    public static final int PAUSE_BW_SAMPLING_HINT = 50;
    public static final int SELECTABLE_FORMATS = 51;
    public static final int REQUEST_IDENTIFIER = 52;
    public static final int REQUEST_CANCELLATION_POLICY = 53;
    public static final int ONESIE_PREFETCH_REJECTION = 54;
    public static final int TIMELINE_CONTEXT = 55;
    public static final int REQUEST_PIPELINING = 56;
    public static final int SABR_CONTEXT_UPDATE = 57;
    public static final int STREAM_PROTECTION_STATUS = 58;
    public static final int SABR_CONTEXT_SENDING_POLICY = 59;
    public static final int LAWNMOWER_POLICY = 60;
    public static final int SABR_ACK = 61;
    public static final int END_OF_TRACK = 62;
    public static final int CACHE_LOAD_POLICY = 63;
    public static final int LAWNMOWER_MESSAGING_POLICY = 64;
    public static final int PREWARM_CONNECTION = 65;
    public static final int PLAYBACK_DEBUG_INFO = 66;
    public static final int SNACKBAR_MESSAGE = 67;

    private UMPPartId() { }
}
