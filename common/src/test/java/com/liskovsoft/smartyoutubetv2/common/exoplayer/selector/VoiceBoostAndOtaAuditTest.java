package com.liskovsoft.smartyoutubetv2.common.exoplayer.selector;

import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.metadata.Metadata;
import com.google.android.exoplayer2.util.MimeTypes;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.AudioTrack;
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannel;
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxVersionComparator;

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
public class VoiceBoostAndOtaAuditTest {

    @Test
    public void formatCopyMethodsPreserveIsVbAndIsDrc() {
        Format base = Format.createAudioContainerFormat(
                "140-vb-drc", "Voice Boost", MimeTypes.AUDIO_MP4, MimeTypes.AUDIO_AAC,
                "mp4a.40.2", null, 128000, 2, 44100, null, 0, 0, "en", true, true, 12345L);

        Format withLabel = base.copyWithLabel("New Label");
        assertTrue(withLabel.isVb);
        assertTrue(withLabel.isDrc);

        Format withBitrate = base.copyWithBitrate(96000);
        assertTrue(withBitrate.isVb);
        assertTrue(withBitrate.isDrc);

        Format withMeta = base.copyWithMetadata(new Metadata());
        assertTrue(withMeta.isVb);
        assertTrue(withMeta.isDrc);

        assertTrue(TrackSelectorUtil.isVb(withLabel));
        assertTrue(TrackSelectorUtil.isDrc(withLabel));
    }

    @Test
    public void vbOnlyFallbackStillSelectsSingleAvailableTrackAndHandlesNullId() {
        AudioTrack vbOnly = new AudioTrack(1);
        vbOnly.format = Format.createAudioSampleFormat(
                "140-vb", MimeTypes.AUDIO_MP4, "mp4a.40.2", 128000, Format.NO_VALUE,
                2, 44100, null, null, 0, "ru", false, true);

        // Against null track2, vbOnly is selectable (returns 1)
        assertEquals(1, vbOnly.inBounds(null));

        AudioTrack nullId = new AudioTrack(1);
        nullId.format = Format.createAudioSampleFormat(
                null, MimeTypes.AUDIO_MP4, "mp4a.40.2", 128000, Format.NO_VALUE,
                2, 44100, null, null, 0, null, false, false);
        assertFalse(TrackSelectorUtil.isVb(nullId.format));
        assertFalse(TrackSelectorUtil.isVb(null));

        ExoFormatItem itemNullId = ExoFormatItem.from(nullId);
        assertNotNull(itemNullId);
        assertTrue(itemNullId.toString().endsWith(",false,false"));
    }

    @Test
    public void otaVersionComparatorOrders3283Vox13To3302Vox14Monotonically() {
        assertTrue(VoxVersionComparator.compare("32.83-vox.13", "33.02-vox.14") < 0);
        assertTrue(VoxVersionComparator.isUpdateAvailable(
                "32.83-vox.13", "33.02-vox.14", VoxUpdateChannel.STABLE, 2483021L, 2492022L));
        // Downgrade blocked
        assertFalse(VoxVersionComparator.isUpdateAvailable(
                "33.02-vox.14", "32.83-vox.13", VoxUpdateChannel.STABLE, 2492022L, 2483021L));
        // Same version without higher versionCode blocked
        assertFalse(VoxVersionComparator.isUpdateAvailable(
                "33.02-vox.14", "33.02-vox.14", VoxUpdateChannel.STABLE, 2492022L, 2492022L));
    }
}
