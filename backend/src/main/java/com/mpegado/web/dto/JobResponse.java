package com.mpegado.web.dto;

import com.mpegado.model.ConversionJob;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Client-facing view of a job. Hides internal filesystem paths. */
public record JobResponse(
        String id,
        List<String> operations,
        String status,
        int progress,
        String originalFilename,
        String outputFilename,
        String targetFormat,
        String videoCodec,
        String audioCodec,
        Integer scaleHeight,
        Double fps,
        String compression,
        String audioMode,
        Double startSeconds,
        Double endSeconds,
        String errorMessage,
        Instant createdAt
) {
    public static JobResponse from(ConversionJob job) {
        List<String> operations = new ArrayList<>();
        if (job.hasTrim()) {
            operations.add("TRIM");
        }
        if (job.hasVideoEncode() || job.getAudioCodec() != null || formatChanged(job)) {
            operations.add("CONVERT");
        }
        if (job.hasAudioEdit()) {
            operations.add("AUDIO");
        }
        return new JobResponse(
                job.getId(),
                operations,
                job.getStatus().name(),
                job.getProgress(),
                job.getOriginalFilename(),
                job.getOutputFilename(),
                job.getTargetFormat(),
                job.getVideoCodec(),
                job.getAudioCodec(),
                job.getScaleHeight(),
                job.getFps(),
                job.getCompression() == null ? null : job.getCompression().name(),
                job.getAudioMode() == null ? null : job.getAudioMode().name(),
                job.getStartSeconds(),
                job.getEndSeconds(),
                job.getErrorMessage(),
                job.getCreatedAt()
        );
    }

    private static boolean formatChanged(ConversionJob job) {
        String name = job.getOriginalFilename();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        return !ext.equalsIgnoreCase(job.getTargetFormat());
    }
}
