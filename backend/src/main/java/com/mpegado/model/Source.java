package com.mpegado.model;

import com.mpegado.web.dto.MediaInfo;

import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An uploaded original file kept server-side. The browser previews a generated
 * H.264 proxy of it (used when it can't decode the original codec, or to switch
 * audio tracks — which browsers can't do natively). Proxies are built per audio
 * track on demand and cached. In-memory only.
 */
public class Source {

    private final String id;
    private final String originalFilename;
    private final Path originalPath;
    private final Path dir;
    private final Instant createdAt = Instant.now();

    private volatile double durationSeconds = 0;
    private volatile MediaInfo mediaInfo;

    /** Preview proxies keyed by audio track ordinal (0-based). */
    private final ConcurrentHashMap<Integer, Proxy> proxies = new ConcurrentHashMap<>();

    public Source(String id, String originalFilename, Path originalPath) {
        this.id = id;
        this.originalFilename = originalFilename;
        this.originalPath = originalPath;
        this.dir = originalPath.getParent();
    }

    public String getId() { return id; }
    public String getOriginalFilename() { return originalFilename; }
    public Path getOriginalPath() { return originalPath; }
    public Instant getCreatedAt() { return createdAt; }

    public double getDurationSeconds() { return durationSeconds; }
    public void setDurationSeconds(double durationSeconds) { this.durationSeconds = durationSeconds; }

    public MediaInfo getMediaInfo() { return mediaInfo; }
    public void setMediaInfo(MediaInfo mediaInfo) { this.mediaInfo = mediaInfo; }

    /** Returns (creating if needed) the proxy slot for an audio track. */
    public Proxy proxyFor(int track) {
        return proxies.computeIfAbsent(track,
                t -> new Proxy(t, dir.resolve("preview-a" + t + ".mp4")));
    }

    /** Returns the proxy slot if it already exists, else null. */
    public Proxy existingProxy(int track) {
        return proxies.get(track);
    }

    /** Per-track preview proxy state. */
    public static class Proxy {
        private final int track;
        private final Path path;
        private volatile SourceStatus status = SourceStatus.NONE;
        private volatile String errorMessage;

        Proxy(int track, Path path) {
            this.track = track;
            this.path = path;
        }

        public int getTrack() { return track; }
        public Path getPath() { return path; }
        public SourceStatus getStatus() { return status; }
        public void setStatus(SourceStatus status) { this.status = status; }
        public String getErrorMessage() { return errorMessage; }
        public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
        public boolean isReady() { return status == SourceStatus.READY; }
    }
}
