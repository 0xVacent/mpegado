package com.mpegado.web.dto;

import com.mpegado.model.Source;

/** Client-facing view of an uploaded source and its preview-proxy state. */
public record SourceResponse(
        String id,
        String status,
        double durationSeconds,
        boolean hasProxy,
        String errorMessage,
        MediaInfo mediaInfo
) {
    /** {@code track} selects which audio track's preview proxy state to report. */
    public static SourceResponse from(Source source, int track) {
        Source.Proxy proxy = source.existingProxy(track);
        return new SourceResponse(
                source.getId(),
                proxy == null ? "NONE" : proxy.getStatus().name(),
                source.getDurationSeconds(),
                proxy != null && proxy.isReady(),
                proxy == null ? null : proxy.getErrorMessage(),
                source.getMediaInfo()
        );
    }
}
