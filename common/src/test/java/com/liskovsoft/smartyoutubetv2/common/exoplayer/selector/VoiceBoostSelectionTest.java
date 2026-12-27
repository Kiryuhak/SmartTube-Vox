package com.liskovsoft.smartyoutubetv2.common.exoplayer.selector;

import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.util.MimeTypes;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.AudioTrack;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.MediaTrack;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VoiceBoostSelectionTest {

    private static AudioTrack audioTrack(String id, int bitrate, String lang, boolean isDrc, boolean isVb) {
        AudioTrack track = new AudioTrack(1);
        track.format = Format.createAudioSampleFormat(
                id, MimeTypes.AUDIO_MP4, "mp4a.40.2", bitrate, Format.NO_VALUE,
                2, 44100, null, null, 0, lang, isDrc, isVb);
        return track;
    }

    @Test
    public void normalTrackDoesNotAutoSelectVoiceBoostVariant() {
        AudioTrack normal = audioTrack("140", 128000, "en", false, false);
        AudioTrack vb = audioTrack("140-vb", 128000, "en", false, true);

        assertEquals(-1, normal.inBounds(vb));
        assertEquals(0, normal.compare(vb));
        assertEquals(0, vb.compare(normal));
        assertEquals(1, vb.compare(vb));
    }

    @Test
    public void drcAndVbAreDistinctInLabelsAndSelection() {
        AudioTrack drc = audioTrack("140-drc", 128000, "en", true, false);
        AudioTrack vb = audioTrack("140-vb", 128000, "en", false, true);
        AudioTrack both = audioTrack("140-vb-drc", 128000, "en", true, true);

        assertFalse(TrackSelectorUtil.isVb(drc.format));
        assertTrue(TrackSelectorUtil.isDrc(drc.format));
        assertTrue(TrackSelectorUtil.isVb(vb.format));
        assertFalse(TrackSelectorUtil.isDrc(vb.format));
        assertTrue(TrackSelectorUtil.isVb(both.format));
        assertTrue(TrackSelectorUtil.isDrc(both.format));

        assertEquals("", TrackSelectorUtil.buildVbMark(drc.format));
        assertEquals("VB", TrackSelectorUtil.buildVbMark(vb.format));
        assertEquals("DRC", TrackSelectorUtil.buildDrcMark(both.format));
        assertEquals("VB", TrackSelectorUtil.buildVbMark(both.format));
        assertEquals(0, drc.compare(vb));
        assertEquals(0, vb.compare(both));
    }

    @Test
    public void exoFormatItemRoundTrips12FieldsAndLegacy11Fields() {
        AudioTrack vb = audioTrack("140-vb", 128000, "en", false, true);
        ExoFormatItem item = ExoFormatItem.from(vb);
        String spec = item.toString();
        assertTrue(spec.endsWith(",false,true"));

        FormatItem parsed = ExoFormatItem.from(spec);
        assertNotNull(parsed);
        assertEquals(item, parsed);

        // Legacy 11-field persisted spec (no isVb) defaults isVb=false cleanly
        FormatItem legacy = ExoFormatItem.from("2,1,140,mp4a.40.2,-1,-1,-1.0,en,false,128000,false");
        assertNotNull(legacy);
        assertTrue(legacy.toString().endsWith(",false,false"));
    }

    @Test
    public void preferByDrcAlsoPreservesVbParity() {
        AudioTrack originNormal = audioTrack("140", 128000, "en", false, false);
        AudioTrack prevNormal = audioTrack("140", 128000, "en", false, false);
        AudioTrack nextVb = audioTrack("140-vb", 128000, "en", false, true);

        assertFalse(MediaTrack.preferByDrc(originNormal, prevNormal, nextVb));
        assertTrue(MediaTrack.preferByDrc(originNormal, prevNormal, originNormal));
    }
}
