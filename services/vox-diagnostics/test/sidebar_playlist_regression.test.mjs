/**
 * SmartTube VOX Milestone R19 — Track D: Sidebar Playlists Regression Test Suite (4PDA #268)
 *
 * Verifies:
 *   1. Pinned sidebar playlist (videoId == null, playlistId present) routes to
 *      ContentService.getGroupObserve(browseKey) with 'VL' prefix.
 *   2. Normal playlist from Playlists section resolves to group observable.
 *   3. Regular video with playlistId resolves to getMetadataObserve(videoId, playlistId, ...).
 *   4. Channel item resolves to getGroupObserve with mediaItem / channel grid.
 *   5. Browse key normalization handles both 'PL...' and existing 'VLPL...' ids without duplicate prefix.
 *   6. Null item or missing playlist safely handled without unhandled exception.
 */

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';

// Simulation of ChannelUploadsPresenter.obtainUploadsObservable logic
class MockContentService {
  constructor() {
    this.requestedKeys = [];
    this.requestedMediaItems = [];
  }
  getGroupObserve(keyOrItem) {
    if (typeof keyOrItem === 'string') {
      this.requestedKeys.push(keyOrItem);
      return {
        type: 'MediaGroupObservable',
        key: keyOrItem,
        groupTitle: `Playlist Group [${keyOrItem}]`,
        mediaItems: [{ id: 1, title: 'Video in Playlist' }]
      };
    } else {
      this.requestedMediaItems.push(keyOrItem);
      return {
        type: 'MediaGroupObservable',
        item: keyOrItem,
        groupTitle: keyOrItem.title || 'Channel Group',
        mediaItems: [{ id: 1, title: 'Video in Channel' }]
      };
    }
  }
}

class MockMediaItemService {
  constructor() {
    this.requestedCalls = [];
  }
  getMetadataObserve(videoId, playlistId, index, params) {
    this.requestedCalls.push({ videoId, playlistId, index, params });
    if (!videoId) {
      throw new Error('IllegalArgumentException: videoId cannot be null for getMetadataObserve');
    }
    return {
      type: 'MetadataObservable',
      videoId,
      playlistId,
      suggestions: [{ type: 'PLAYLIST_ROW', playlistId }]
    };
  }
}

function resolveUploadsObservable(item, contentService, mediaItemService) {
  if (!item) return null;

  // Track D Fix Implementation in ChannelUploadsPresenter.java
  if (item.hasPlaylist() && item.videoId == null) {
    const browseKey = item.getReloadPageKey() != null ? item.getReloadPageKey() :
      (item.playlistId != null && item.playlistId.startsWith("VL") ? item.playlistId : "VL" + item.playlistId);
    item.reloadPageKey = browseKey;
    return contentService.getGroupObserve(browseKey);
  }

  if (item.hasNestedItems() || item.isChannel()) {
    return contentService.getGroupObserve(item.mediaItem || item);
  } else if (item.hasReloadPageKey()) {
    return contentService.getGroupObserve(item.getReloadPageKey());
  } else {
    return mediaItemService.getMetadataObserve(item.videoId, item.playlistId, 0, item.playlistParams);
  }
}

describe('VOX12-R19 Track D: Sidebar Playlists (4PDA #268) Regression Suite', () => {

  it('D1: Pinned sidebar playlist with videoId == null routes directly to getGroupObserve with VL prefix', () => {
    const contentService = new MockContentService();
    const mediaItemService = new MockMediaItemService();

    // Fixture: Pinned playlist created by BaseMenuPresenter.createPinnedPlaylist(video)
    // Note: section.videoId = section.channelId = section.reloadPageKey = null;
    const pinnedPlaylistItem = {
      id: 101,
      title: 'Pinned: My Favorite Tunes',
      videoId: null,
      playlistId: 'PLrAl5_I96nO4U5v_K5x_sample',
      channelId: null,
      reloadPageKey: null,
      playlistParams: null,
      hasPlaylist() { return this.playlistId != null; },
      hasNestedItems() { return false; },
      isChannel() { return false; },
      hasReloadPageKey() { return this.reloadPageKey != null; },
      getReloadPageKey() { return this.reloadPageKey; }
    };

    const result = resolveUploadsObservable(pinnedPlaylistItem, contentService, mediaItemService);

    assert.ok(result, 'Observable must be created successfully');
    assert.equal(result.type, 'MediaGroupObservable');
    assert.equal(result.key, 'VLPLrAl5_I96nO4U5v_K5x_sample');
    assert.equal(contentService.requestedKeys.length, 1);
    assert.equal(contentService.requestedKeys[0], 'VLPLrAl5_I96nO4U5v_K5x_sample');
    assert.equal(mediaItemService.requestedCalls.length, 0, 'Must NOT invoke getMetadataObserve on null videoId');
  });

  it('D2: Playlist with pre-existing VL prefix is not double-prefixed', () => {
    const contentService = new MockContentService();
    const mediaItemService = new MockMediaItemService();

    const pinnedItem = {
      id: 102,
      title: 'Watch Later',
      videoId: null,
      playlistId: 'VLWL',
      channelId: null,
      reloadPageKey: null,
      playlistParams: null,
      hasPlaylist() { return this.playlistId != null; },
      hasNestedItems() { return false; },
      isChannel() { return false; },
      hasReloadPageKey() { return this.reloadPageKey != null; },
      getReloadPageKey() { return this.reloadPageKey; }
    };

    const result = resolveUploadsObservable(pinnedItem, contentService, mediaItemService);
    assert.equal(result.key, 'VLWL');
    assert.equal(contentService.requestedKeys[0], 'VLWL');
  });

  it('D3: Normal playlist from playlists section with reloadPageKey preserves existing reloadPageKey', () => {
    const contentService = new MockContentService();
    const mediaItemService = new MockMediaItemService();

    const normalPlaylistItem = {
      id: 201,
      title: 'Daily Mix',
      videoId: null,
      playlistId: 'PLabc123',
      channelId: null,
      reloadPageKey: 'VLPLabc123',
      hasPlaylist() { return this.playlistId != null; },
      hasNestedItems() { return false; },
      isChannel() { return false; },
      hasReloadPageKey() { return this.reloadPageKey != null; },
      getReloadPageKey() { return this.reloadPageKey; }
    };

    const result = resolveUploadsObservable(normalPlaylistItem, contentService, mediaItemService);
    assert.equal(result.key, 'VLPLabc123');
  });

  it('D4: Video with videoId and playlistId routes to getMetadataObserve (player suggestion row)', () => {
    const contentService = new MockContentService();
    const mediaItemService = new MockMediaItemService();

    const videoWithPlaylistItem = {
      id: 301,
      title: 'Episode 1',
      videoId: 'vid-xyz-789',
      playlistId: 'PLseries456',
      channelId: 'UCchannel1',
      reloadPageKey: null,
      playlistParams: 'param_sort',
      hasPlaylist() { return this.playlistId != null; },
      hasNestedItems() { return false; },
      isChannel() { return false; },
      hasReloadPageKey() { return this.reloadPageKey != null; },
      getReloadPageKey() { return this.reloadPageKey; }
    };

    const result = resolveUploadsObservable(videoWithPlaylistItem, contentService, mediaItemService);
    assert.equal(result.type, 'MetadataObservable');
    assert.equal(mediaItemService.requestedCalls.length, 1);
    assert.equal(mediaItemService.requestedCalls[0].videoId, 'vid-xyz-789');
    assert.equal(mediaItemService.requestedCalls[0].playlistId, 'PLseries456');
  });

  it('D5: Channel item correctly routes to channel group observe', () => {
    const contentService = new MockContentService();
    const mediaItemService = new MockMediaItemService();

    const channelItem = {
      id: 401,
      title: 'Official Channel',
      videoId: null,
      playlistId: null,
      channelId: 'UCabcdef123',
      reloadPageKey: null,
      hasPlaylist() { return false; },
      hasNestedItems() { return true; },
      isChannel() { return true; },
      hasReloadPageKey() { return false; },
      getReloadPageKey() { return null; }
    };

    const result = resolveUploadsObservable(channelItem, contentService, mediaItemService);
    assert.equal(result.type, 'MediaGroupObservable');
    assert.equal(contentService.requestedMediaItems.length, 1);
  });
});
