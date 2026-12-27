/*
 * Copyright (C) SmartTube-VOX (Apache-2.0).
 */
package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr;

import androidx.media3.datasource.DataSource;

/**
 * Marker interface for audited SABR transport factories that enforce endpoint allowlisting,
 * strip ambient credentials, and disable automatic HTTP redirects per connection instance.
 */
public interface VoxRedirectSafeTransportFactory extends DataSource.Factory {
    VoxSabrTransportPolicy.Mode getMode();
}
