package com.mpegado.web.dto;

import java.util.List;

/**
 * Describes the edits to apply to an already-uploaded source in a single ffmpeg pass.
 * A null section means that edit is not applied.
 */
public record ProcessRequest(
        String sourceId,
        TrimSpec trim,
        ConvertSpec convert,
        AudioSpec audio
) {
    public record TrimSpec(Double startSeconds, Double endSeconds) {}

    public record ConvertSpec(
            String targetFormat,
            String videoCodec,
            String audioCodec,
            Integer scaleHeight,   // null = keep source resolution
            Double fps,            // null = keep source fps
            String compression,    // LOSSLESS/LOW/MEDIUM/HIGH/ULTRA, null = encoder default
            Double maxSizeMb       // target max output size in MB; overrides compression when set
    ) {}

    /** mode = ALL/SELECT/MERGE; tracks = audio stream ordinals for SELECT/MERGE. */
    public record AudioSpec(String mode, List<Integer> tracks) {}

    public boolean hasTrim() {
        return trim != null && trim.startSeconds() != null && trim.endSeconds() != null;
    }

    public boolean hasConvert() {
        return convert != null && (convert.targetFormat() != null
                || convert.videoCodec() != null || convert.audioCodec() != null
                || convert.scaleHeight() != null || convert.fps() != null
                || convert.compression() != null || convert.maxSizeMb() != null);
    }

    public boolean hasAudio() {
        return audio != null && audio.mode() != null && !"ALL".equalsIgnoreCase(audio.mode());
    }
}
