package com.mpegado.web.dto;

import java.util.List;

/** ffprobe-derived metadata about an uploaded original file. Fields are null when unknown. */
public record MediaInfo(
        String container,
        Double durationSeconds,
        Long sizeBytes,
        Long bitRate,
        VideoStream video,
        AudioStream audio,
        List<AudioStream> audioTracks
) {
    public record VideoStream(
            String codec,
            Integer width,
            Integer height,
            Double fps,
            String pixelFormat,
            Long bitRate
    ) {}

    /** {@code index} is the 0-based ordinal among audio streams (maps to ffmpeg 0:a:index). */
    public record AudioStream(
            Integer index,
            String codec,
            Integer channels,
            String channelLayout,
            Integer sampleRate,
            Long bitRate,
            String language,
            String title
    ) {}
}
