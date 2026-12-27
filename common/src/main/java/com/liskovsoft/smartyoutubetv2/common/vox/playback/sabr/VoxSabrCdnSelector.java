/*
 * Adapted from VOX exoplayer-amzn-2.10.6/library/sabr SabrCdnSelector.java (Apache-2.0).
 */
package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr;

import androidx.annotation.Nullable;

import com.newtube.sabr.SabrStreamInfo;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Selects equivalent validated Googlevideo media networks advertised by a signed SABR URL. */
public final class VoxSabrCdnSelector {
    private static final String GOOGLEVIDEO_SUFFIX = ".googlevideo.com";
    private static final long FAILED_NETWORK_TTL_MS = 30 * 60 * 1_000L;
    private static final Map<String, Long> sFailedNetworks = new HashMap<>();
    private final List<String> candidateUrls = new ArrayList<>();
    private int selectedIndex;

    public VoxSabrCdnSelector(@Nullable String initialUrl) {
        if (initialUrl == null) {
            return;
        }
        SabrStreamInfo.validateEndpoint(initialUrl);
        candidateUrls.add(initialUrl);
        addAlternateUrls(initialUrl);
        skipFailedNetworks();
    }

    @Nullable
    public synchronized String getCurrentUrl() {
        return candidateUrls.isEmpty() ? null : candidateUrls.get(selectedIndex);
    }

    public synchronized int getCandidateCount() {
        return candidateUrls.size();
    }

    public synchronized boolean maybeAdvance(@Nullable String failedUrl) {
        int failedIndex = findCandidateIndex(failedUrl);
        if (failedIndex < 0 || failedIndex > selectedIndex) {
            return false;
        }
        if (failedIndex < selectedIndex) {
            return true;
        }
        if (selectedIndex + 1 >= candidateUrls.size()) {
            return false;
        }
        markFailed(getHost(failedUrl));
        selectedIndex++;
        return true;
    }

    public static void clearFailedNetworks() {
        synchronized (sFailedNetworks) {
            sFailedNetworks.clear();
        }
    }

    private void skipFailedNetworks() {
        while (selectedIndex + 1 < candidateUrls.size()
                && isFailed(extractNetwork(getHost(candidateUrls.get(selectedIndex))))) {
            selectedIndex++;
        }
    }

    private static void markFailed(@Nullable String host) {
        String network = extractNetwork(host);
        if (network == null) {
            return;
        }
        synchronized (sFailedNetworks) {
            sFailedNetworks.put(network, nowMs() + FAILED_NETWORK_TTL_MS);
        }
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }

    private static boolean isFailed(@Nullable String network) {
        if (network == null) {
            return false;
        }
        synchronized (sFailedNetworks) {
            Long expiresAt = sFailedNetworks.get(network);
            if (expiresAt == null) {
                return false;
            }
            if (expiresAt <= nowMs()) {
                sFailedNetworks.remove(network);
                return false;
            }
            return true;
        }
    }

    private void addAlternateUrls(String initialUrl) {
        URI initialUri;
        try {
            initialUri = URI.create(initialUrl);
        } catch (IllegalArgumentException e) {
            return;
        }
        String initialHost = initialUri.getHost();
        String currentNetwork = extractNetwork(initialHost);
        String networksValue = getQueryParameter(initialUri.getRawQuery(), "mn");
        if (initialHost == null || currentNetwork == null || networksValue == null) {
            return;
        }
        String[] networks = networksValue.split(",");
        int currentNetworkIndex = -1;
        for (int i = 0; i < networks.length; i++) {
            if (currentNetwork.equals(networks[i])) {
                currentNetworkIndex = i;
                break;
            }
        }
        if (currentNetworkIndex < 0) {
            return;
        }
        for (int i = currentNetworkIndex + 1; i < networks.length; i++) {
            if (!networks[i].matches("[A-Za-z0-9-]+")) {
                continue;
            }
            String host = "rr" + (i + 1) + "---" + networks[i] + GOOGLEVIDEO_SUFFIX;
            String alternateUrl = replaceAuthority(initialUrl, initialUri, host);
            if (alternateUrl != null) {
                SabrStreamInfo.validateEndpoint(alternateUrl);
                candidateUrls.add(alternateUrl);
            }
        }
    }

    private int findCandidateIndex(@Nullable String url) {
        String failedHost = getHost(url);
        if (failedHost == null) {
            return -1;
        }
        for (int i = 0; i < candidateUrls.size(); i++) {
            String candidateHost = getHost(candidateUrls.get(i));
            if (candidateHost != null && candidateHost.equalsIgnoreCase(failedHost)) {
                return i;
            }
        }
        return -1;
    }

    @Nullable
    private static String getHost(@Nullable String url) {
        if (url == null) {
            return null;
        }
        try {
            return URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Nullable
    private static String extractNetwork(@Nullable String host) {
        if (host == null || !host.endsWith(GOOGLEVIDEO_SUFFIX)) {
            return null;
        }
        int networkStart = host.indexOf("---");
        int networkEnd = host.length() - GOOGLEVIDEO_SUFFIX.length();
        if (networkStart < 0 || networkStart + 3 >= networkEnd) {
            return null;
        }
        return host.substring(networkStart + 3, networkEnd);
    }

    @Nullable
    private static String getQueryParameter(@Nullable String rawQuery, String key) {
        if (rawQuery == null) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int separator = pair.indexOf('=');
            String rawKey = separator >= 0 ? pair.substring(0, separator) : pair;
            if (key.equals(decode(rawKey))) {
                return decode(separator >= 0 ? pair.substring(separator + 1) : "");
            }
        }
        return null;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Nullable
    private static String replaceAuthority(String url, URI uri, String host) {
        String oldAuthority = uri.getRawAuthority();
        if (oldAuthority == null) {
            return null;
        }
        String newAuthority = uri.getPort() >= 0 ? host + ":" + uri.getPort() : host;
        int authorityStart = url.indexOf(oldAuthority);
        if (authorityStart < 0) {
            return null;
        }
        return url.substring(0, authorityStart) + newAuthority
                + url.substring(authorityStart + oldAuthority.length());
    }
}
