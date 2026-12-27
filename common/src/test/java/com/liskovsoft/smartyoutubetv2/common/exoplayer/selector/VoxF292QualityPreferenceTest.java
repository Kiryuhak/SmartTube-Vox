package com.liskovsoft.smartyoutubetv2.common.exoplayer.selector;

import android.content.Context;

import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.source.TrackGroup;
import com.google.android.exoplayer2.source.TrackGroupArray;
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.MediaTrack;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.VideoTrack;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VoxF292QualityPreferenceTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    private Format makeVideoFormat(String id, int width, int height, float fps, String codecs, int bitrate) {
        return Format.createVideoSampleFormat(
                id,
                "video/avc",
                codecs,
                bitrate,
                Format.NO_VALUE,
                width,
                height,
                fps,
                null,
                null
        );
    }

    @Test
    public void test1080pPreferencePersistsAndSelects1080pOver360p480p() throws Exception {
        PlayerData pd = PlayerData.instance(context);
        pd.setFormat(FormatItem.VIDEO_FHD_AVC_30);
        assertEquals(FormatItem.VIDEO_FHD_AVC_30, pd.getFormat(FormatItem.TYPE_VIDEO));

        TrackGroup group = new TrackGroup(
                makeVideoFormat("360p", 640, 360, 30f, "avc1.4d401e", 500_000),
                makeVideoFormat("480p", 854, 480, 30f, "avc1.4d401f", 900_000),
                makeVideoFormat("720p", 1280, 720, 30f, "avc1.4d401f", 2_000_000),
                makeVideoFormat("1080p", 1920, 1080, 30f, "avc1.640028", 4_000_000)
        );

        MediaTrack selected = runFindBestMatch(group, pd.getFormat(FormatItem.TYPE_VIDEO));
        assertNotNull(selected.format);
        assertEquals(1080, selected.format.height);
    }

    @Test
    public void test1080pPreferenceFallsBackTo720pWhen1080pAbsent() throws Exception {
        PlayerData pd = PlayerData.instance(context);
        pd.setFormat(FormatItem.VIDEO_FHD_AVC_30);

        TrackGroup group = new TrackGroup(
                makeVideoFormat("360p", 640, 360, 30f, "avc1.4d401e", 500_000),
                makeVideoFormat("480p", 854, 480, 30f, "avc1.4d401f", 900_000),
                makeVideoFormat("720p", 1280, 720, 30f, "avc1.4d401f", 2_000_000)
        );

        MediaTrack selected = runFindBestMatch(group, pd.getFormat(FormatItem.TYPE_VIDEO));
        assertNotNull(selected.format);
        assertEquals(720, selected.format.height);
    }

    @Test
    public void testAutoFormatClearsFixedTrackSelectionForAbr() throws Exception {
        PlayerData pd = PlayerData.instance(context);
        pd.setFormat(FormatItem.VIDEO_AUTO);
        assertEquals(FormatItem.VIDEO_AUTO, pd.getFormat(FormatItem.TYPE_VIDEO));

        TrackGroup group = new TrackGroup(
                makeVideoFormat("360p", 640, 360, 30f, "avc1.4d401e", 500_000),
                makeVideoFormat("1080p", 1920, 1080, 30f, "avc1.640028", 4_000_000)
        );
        TrackGroupArray trackGroupArray = new TrackGroupArray(group);

        TrackSelectorManager manager = new TrackSelectorManager(context);
        DefaultTrackSelector trackSelector = new DefaultTrackSelector();
        Field tsField = TrackSelectorManager.class.getDeclaredField("mTrackSelector");
        tsField.setAccessible(true);
        tsField.set(manager, trackSelector);

        Class<?> rendererClass = Class.forName(TrackSelectorManager.class.getName() + "$Renderer");
        java.lang.reflect.Constructor<?> ctor = rendererClass.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object renderer = ctor.newInstance();
        Field tgField = rendererClass.getDeclaredField("trackGroups");
        tgField.setAccessible(true);
        tgField.set(renderer, trackGroupArray);

        Field selField = rendererClass.getDeclaredField("selectedTrack");
        selField.setAccessible(true);

        Field renderersField = TrackSelectorManager.class.getDeclaredField("mRenderers");
        renderersField.setAccessible(true);
        Object[] renderers = (Object[]) renderersField.get(manager);
        renderers[TrackSelectorManager.RENDERER_INDEX_VIDEO] = renderer;

        Method applyOverride = TrackSelectorManager.class.getDeclaredMethod("applyOverride", int.class);
        applyOverride.setAccessible(true);

        // 1. Fixed 1080p override sets a SelectionOverride on DefaultTrackSelector
        VideoTrack fhdTrack = new VideoTrack(TrackSelectorManager.RENDERER_INDEX_VIDEO);
        fhdTrack.format = group.getFormat(1);
        fhdTrack.groupIndex = 0;
        fhdTrack.trackIndex = 1;
        selField.set(renderer, fhdTrack);
        applyOverride.invoke(manager, TrackSelectorManager.RENDERER_INDEX_VIDEO);
        assertTrue("Fixed 1080p track must set SelectionOverride",
                trackSelector.getParameters().hasSelectionOverride(TrackSelectorManager.RENDERER_INDEX_VIDEO, trackGroupArray));

        // 2. Auto track (groupIndex=-1) clears SelectionOverride so ABR is active
        MediaTrack autoTrack = MediaTrack.forRendererIndex(TrackSelectorManager.RENDERER_INDEX_VIDEO);
        selField.set(renderer, autoTrack);
        applyOverride.invoke(manager, TrackSelectorManager.RENDERER_INDEX_VIDEO);
        assertFalse("Auto track (groupIndex=-1) must clear SelectionOverride for ABR",
                trackSelector.getParameters().hasSelectionOverride(TrackSelectorManager.RENDERER_INDEX_VIDEO, trackGroupArray));
    }

    @Test
    public void testManualOverrideUpdatesPersistedFormat() {
        PlayerData pd = PlayerData.instance(context);
        pd.setFormat(FormatItem.VIDEO_FHD_AVC_30);
        assertEquals(FormatItem.VIDEO_FHD_AVC_30, pd.getFormat(FormatItem.TYPE_VIDEO));

        pd.setFormat(FormatItem.VIDEO_HD_AVC_30);
        assertEquals(FormatItem.VIDEO_HD_AVC_30, pd.getFormat(FormatItem.TYPE_VIDEO));
    }

    @Test
    public void testLowerResVp9DoesNotBlock1080pAvcUpgrade() throws Exception {
        PlayerData pd = PlayerData.instance(context);
        pd.setFormat(FormatItem.VIDEO_FHD_AVC_30);

        // Lower-res VP9 listed before 1080p AVC must NOT block 1080p upgrade
        TrackGroup mixed = new TrackGroup(
                makeVideoFormat("720p_vp9", 1280, 720, 30f, "vp9", 1_500_000),
                makeVideoFormat("1080p_avc", 1920, 1080, 30f, "avc1.640028", 4_000_000)
        );
        MediaTrack selected = runFindBestMatch(mixed, pd.getFormat(FormatItem.TYPE_VIDEO));
        assertNotNull(selected.format);
        assertEquals(1080, selected.format.height);

        // Same-resolution codec preference (VP9 > AVC) still preserved when no specific codec requested
        TrackGroup sameRes = new TrackGroup(
                makeVideoFormat("1080p_avc", 1920, 1080, 30f, "avc1.640028", 4_000_000),
                makeVideoFormat("1080p_vp9", 1920, 1080, 30f, "vp9", 3_500_000)
        );
        MediaTrack sameSelected = runFindBestMatch(sameRes, ExoFormatItem.fromVideoParams(1920, 1080, 30));
        assertNotNull(sameSelected.format);
        assertEquals("vp9", sameSelected.format.codecs);
    }

    @Test
    public void testPortrait1080x1920MapsTo1080pInsteadOfDroppingTo480p() throws Exception {
        PlayerData pd = PlayerData.instance(context);
        pd.setFormat(FormatItem.VIDEO_FHD_AVC_30);

        TrackGroup portrait = new TrackGroup(
                makeVideoFormat("360p_p", 360, 640, 30f, "avc1.4d401e", 500_000),
                makeVideoFormat("480p_p", 480, 854, 30f, "avc1.4d401f", 900_000),
                makeVideoFormat("720p_p", 720, 1280, 30f, "avc1.4d401f", 2_000_000),
                makeVideoFormat("1080p_p", 1080, 1920, 30f, "avc1.640028", 4_000_000)
        );
        MediaTrack selected = runFindBestMatch(portrait, pd.getFormat(FormatItem.TYPE_VIDEO));
        assertNotNull(selected.format);
        assertEquals(1080, selected.format.width);
        assertEquals(1920, selected.format.height);
    }

    @Test
    public void testRestoreTrackSelectorFallsBackToAdaptiveWhenSelectedTrackNull() throws Exception {
        TrackGroup group = new TrackGroup(
                makeVideoFormat("360p", 640, 360, 30f, "avc1.4d401f", 500_000),
                makeVideoFormat("1080p", 1920, 1080, 30f, "avc1.4d401f", 4_000_000)
        );
        TrackGroupArray tga = new TrackGroupArray(group);
        com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.selector.RestoreTrackSelector selector =
                new com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.selector.RestoreTrackSelector(
                        new com.google.android.exoplayer2.trackselection.AdaptiveTrackSelection.Factory());
        TrackSelectorManager manager = new TrackSelectorManager(context);
        selector.setOnTrackSelectCallback(manager);

        Method selectVideo = com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.selector.RestoreTrackSelector.class
                .getDeclaredMethod("selectVideoTrack",
                        TrackGroupArray.class,
                        int[][].class,
                        int.class,
                        DefaultTrackSelector.Parameters.class,
                        boolean.class);
        selectVideo.setAccessible(true);
        int adaptiveHandled = com.google.android.exoplayer2.RendererCapabilities.FORMAT_HANDLED
                | com.google.android.exoplayer2.RendererCapabilities.ADAPTIVE_SEAMLESS;
        int[][] supports = new int[][]{{adaptiveHandled, adaptiveHandled}};
        DefaultTrackSelector.Parameters params = new DefaultTrackSelector.ParametersBuilder()
                .setMaxVideoSize(1920, 1080)
                .build();
        com.google.android.exoplayer2.trackselection.TrackSelection.Definition def =
                (com.google.android.exoplayer2.trackselection.TrackSelection.Definition) selectVideo.invoke(
                        selector, tga, supports, 0, params, true);
        assertNotNull("RestoreTrackSelector must fall back to ABR Definition when no fixed track selected", def);
        assertEquals(2, def.tracks.length);
    }

    @Test
    public void test1080p30PresetCharacterizes720p30FallbackOn1080p60Only() throws Exception {
        PlayerData pd = PlayerData.instance(context);
        pd.setFormat(FormatItem.VIDEO_FHD_AVC_30);

        TrackGroup group = new TrackGroup(
                makeVideoFormat("720p30", 1280, 720, 30f, "avc1.4d401f", 2_000_000),
                makeVideoFormat("1080p60", 1920, 1080, 60f, "avc1.64002a", 6_000_000)
        );
        MediaTrack selected = runFindBestMatch(group, pd.getFormat(FormatItem.TYPE_VIDEO));
        assertNotNull(selected.format);
        assertEquals(720, selected.format.height);
    }

    @Test
    public void testGetRealHeightRejectsInvalidAndZeroDimensions() {
        assertEquals(-1, TrackSelectorUtil.getRealHeight(null));
        assertEquals(-1, TrackSelectorUtil.getRealHeight(makeVideoFormat("z1", 0, 1080, 30f, "avc1.640028", 1_000_000)));
        assertEquals(-1, TrackSelectorUtil.getRealHeight(makeVideoFormat("z2", 1920, 0, 30f, "avc1.640028", 1_000_000)));
        assertEquals(-1, TrackSelectorUtil.getRealHeight(makeVideoFormat("nv1", Format.NO_VALUE, 1080, 30f, "avc1.640028", 1_000_000)));
        assertEquals(-1, TrackSelectorUtil.getRealHeight(makeVideoFormat("nv2", 1920, Format.NO_VALUE, 30f, "avc1.640028", 1_000_000)));
        assertEquals(-1, TrackSelectorUtil.getRealHeight(makeVideoFormat("neg", -1920, -1080, 30f, "avc1.640028", 1_000_000)));
    }

    @Test
    public void testGetRealHeightHandlesUltrawide2560x1080() throws Exception {
        Format uw = makeVideoFormat("uw_2560x1080", 2560, 1080, 30f, "avc1.640028", 5_000_000);
        assertEquals(1440, TrackSelectorUtil.getRealHeight(uw));
        Format std = makeVideoFormat("std_1080p", 1920, 1080, 30f, "avc1.640028", 4_000_000);
        assertEquals(1080, TrackSelectorUtil.getRealHeight(std));

        TrackGroup group = new TrackGroup(std, uw);
        MediaTrack selected = runFindBestMatch(group, ExoFormatItem.fromVideoParams(2560, 1440, 30));
        assertNotNull(selected.format);
        assertEquals(2560, selected.format.width);
    }

    @Test
    public void testExplicitNoVideoDisablesRendererAndClearsOverride() throws Exception {
        TrackGroup group = new TrackGroup(
                makeVideoFormat("360p", 640, 360, 30f, "avc1.4d401e", 500_000),
                makeVideoFormat("1080p", 1920, 1080, 30f, "avc1.640028", 4_000_000)
        );
        TrackGroupArray tga = new TrackGroupArray(group);
        TrackSelectorManager manager = new TrackSelectorManager(context);
        DefaultTrackSelector trackSelector = new DefaultTrackSelector();
        Field tsField = TrackSelectorManager.class.getDeclaredField("mTrackSelector");
        tsField.setAccessible(true);
        tsField.set(manager, trackSelector);

        Class<?> rendererClass = Class.forName(TrackSelectorManager.class.getName() + "$Renderer");
        java.lang.reflect.Constructor<?> ctor = rendererClass.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object renderer = ctor.newInstance();
        Field tgField = rendererClass.getDeclaredField("trackGroups");
        tgField.setAccessible(true);
        tgField.set(renderer, tga);
        Field disabledField = rendererClass.getDeclaredField("isDisabled");
        disabledField.setAccessible(true);
        disabledField.setBoolean(renderer, true);
        Field selField = rendererClass.getDeclaredField("selectedTrack");
        selField.setAccessible(true);
        selField.set(renderer, MediaTrack.forRendererIndex(TrackSelectorManager.RENDERER_INDEX_VIDEO));

        Field renderersField = TrackSelectorManager.class.getDeclaredField("mRenderers");
        renderersField.setAccessible(true);
        Object[] renderers = (Object[]) renderersField.get(manager);
        renderers[TrackSelectorManager.RENDERER_INDEX_VIDEO] = renderer;

        Method applyOverride = TrackSelectorManager.class.getDeclaredMethod("applyOverride", int.class);
        applyOverride.setAccessible(true);
        applyOverride.invoke(manager, TrackSelectorManager.RENDERER_INDEX_VIDEO);

        assertTrue(trackSelector.getParameters().getRendererDisabled(TrackSelectorManager.RENDERER_INDEX_VIDEO));
        assertFalse(trackSelector.getParameters().hasSelectionOverride(TrackSelectorManager.RENDERER_INDEX_VIDEO, tga));
    }

    @Test
    public void testCrossVideoStaleOverrideAndTrackIndexMismatchRejected() throws Exception {
        TrackGroup groupA = new TrackGroup(
                makeVideoFormat("360p_A", 640, 360, 30f, "avc1.4d401e", 500_000),
                makeVideoFormat("1080p_A", 1920, 1080, 30f, "avc1.640028", 4_000_000)
        );
        TrackGroup groupB = new TrackGroup(
                makeVideoFormat("360p_B", 640, 360, 30f, "avc1.4d401e", 500_000),
                makeVideoFormat("480p_B", 854, 480, 30f, "avc1.4d401f", 900_000),
                makeVideoFormat("1080p_B", 1920, 1080, 30f, "avc1.640028", 4_000_000)
        );
        TrackGroupArray tgaA = new TrackGroupArray(groupA);
        TrackGroupArray tgaB = new TrackGroupArray(groupB);

        TrackSelectorManager manager = new TrackSelectorManager(context);
        DefaultTrackSelector trackSelector = new DefaultTrackSelector();
        Field tsField = TrackSelectorManager.class.getDeclaredField("mTrackSelector");
        tsField.setAccessible(true);
        tsField.set(manager, trackSelector);

        // Video A fixed override at (0, 1)
        trackSelector.setParameters(trackSelector.buildUponParameters().setSelectionOverride(
                TrackSelectorManager.RENDERER_INDEX_VIDEO,
                tgaA,
                new DefaultTrackSelector.SelectionOverride(0, 1)));
        assertTrue(trackSelector.getParameters().hasSelectionOverride(TrackSelectorManager.RENDERER_INDEX_VIDEO, tgaA));
        assertFalse(trackSelector.getParameters().hasSelectionOverride(TrackSelectorManager.RENDERER_INDEX_VIDEO, tgaB));

        // Switch to Video B with 1080p preference -> selects index 2 (1080p_B), NOT stale index 1 (480p_B)
        manager.invalidate();
        VideoTrack pref = new VideoTrack(TrackSelectorManager.RENDERER_INDEX_VIDEO);
        pref.format = makeVideoFormat("1080p_A", 1920, 1080, 30f, "avc1.640028", 4_000_000);
        pref.groupIndex = 0;
        pref.trackIndex = 1;
        Field selTracksField = TrackSelectorManager.class.getDeclaredField("mSelectedTracks");
        selTracksField.setAccessible(true);
        MediaTrack[] selTracks = (MediaTrack[]) selTracksField.get(manager);
        selTracks[TrackSelectorManager.RENDERER_INDEX_VIDEO] = pref;

        android.util.Pair<com.google.android.exoplayer2.trackselection.TrackSelection.Definition, MediaTrack> res =
                manager.onSelectVideoTrack(tgaB, trackSelector.getParameters());
        assertNotNull(res);
        assertNotNull(res.second);
        assertEquals(2, res.second.trackIndex);
        assertEquals(1080, res.second.format.height);
    }

    private MediaTrack runFindBestMatch(TrackGroup group, FormatItem targetFormat) throws Exception {
        TrackSelectorManager manager = new TrackSelectorManager(context);
        DefaultTrackSelector trackSelector = new DefaultTrackSelector();

        Field tsField = TrackSelectorManager.class.getDeclaredField("mTrackSelector");
        tsField.setAccessible(true);
        tsField.set(manager, trackSelector);

        // Populate mRenderers[0] cleanly via reflection using nested Renderer class
        Class<?> rendererClass = Class.forName(TrackSelectorManager.class.getName() + "$Renderer");
        java.lang.reflect.Constructor<?> ctor = rendererClass.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object renderer = ctor.newInstance();
        Field tgField = rendererClass.getDeclaredField("trackGroups");
        tgField.setAccessible(true);
        tgField.set(renderer, new TrackGroupArray(group));

        Field mtField = rendererClass.getDeclaredField("mediaTracks");
        mtField.setAccessible(true);
        MediaTrack[][] tracks = new MediaTrack[1][group.length];
        for (int i = 0; i < group.length; i++) {
            VideoTrack vt = new VideoTrack(TrackSelectorManager.RENDERER_INDEX_VIDEO);
            vt.format = group.getFormat(i);
            vt.groupIndex = 0;
            vt.trackIndex = i;
            tracks[0][i] = vt;
        }
        mtField.set(renderer, tracks);

        Field renderersField = TrackSelectorManager.class.getDeclaredField("mRenderers");
        renderersField.setAccessible(true);
        Object[] renderers = (Object[]) renderersField.get(manager);
        renderers[TrackSelectorManager.RENDERER_INDEX_VIDEO] = renderer;

        ExoFormatItem exoTarget = (ExoFormatItem) targetFormat;
        Method findBestMatch = TrackSelectorManager.class.getDeclaredMethod("findBestMatch", MediaTrack.class);
        findBestMatch.setAccessible(true);
        return (MediaTrack) findBestMatch.invoke(manager, exoTarget.getTrack());
    }
}
