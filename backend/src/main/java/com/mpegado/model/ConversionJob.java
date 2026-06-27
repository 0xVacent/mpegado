package com.mpegado.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Persistent record of a single ffmpeg job that may combine several edits (trim,
 * resize, fps, compression, codec/format conversion, audio selection) applied in
 * one pass. The {@code FfmpegCommandBuilder} derives copy-vs-reencode per stream.
 */
@Entity
@Table(name = "jobs")
public class ConversionJob {

    @Id
    private String id;

    private String originalFilename;
    private String targetFormat;   // output container/extension
    private String videoCodec;     // null = container default / not re-specified
    private String audioCodec;

    private Integer scaleHeight;   // null = keep source resolution
    private Double fps;            // null = keep source fps

    @Enumerated(EnumType.STRING)
    private Compression compression;   // null = encoder default quality

    private Integer videoBitrate;      // bits/s for target-size mode; null = quality (CRF) mode
    private Integer audioBitrate;      // bits/s for target-size mode

    @Enumerated(EnumType.STRING)
    private AudioMode audioMode;       // null = ALL (ffmpeg default mapping)

    private String audioTracks;        // CSV of audio stream ordinals for SELECT/MERGE

    // Trim window (null when no trim is applied).
    private Double startSeconds;
    private Double endSeconds;

    private String inputPath;
    private String outputPath;
    private Instant createdAt;
    private Instant completedAt;

    @Enumerated(EnumType.STRING)
    private JobStatus status = JobStatus.QUEUED;

    private int progress = 0;          // 0..100
    private double durationSeconds = 0; // total output duration, 0 if unknown

    @Column(length = 2000)
    private String errorMessage;

    @Column(length = 2000)
    private String command;

    protected ConversionJob() {
        // for JPA
    }

    public ConversionJob(String id, String originalFilename, String targetFormat,
                         String videoCodec, String audioCodec,
                         Integer scaleHeight, Double fps, Compression compression,
                         Integer videoBitrate, Integer audioBitrate,
                         AudioMode audioMode, List<Integer> audioTracks,
                         Double startSeconds, Double endSeconds,
                         Path inputPath, Path outputPath) {
        this.id = id;
        this.originalFilename = originalFilename;
        this.targetFormat = targetFormat;
        this.videoCodec = videoCodec;
        this.audioCodec = audioCodec;
        this.scaleHeight = scaleHeight;
        this.fps = fps;
        this.compression = compression;
        this.videoBitrate = videoBitrate;
        this.audioBitrate = audioBitrate;
        this.audioMode = audioMode;
        this.audioTracks = (audioTracks == null || audioTracks.isEmpty()) ? null
                : audioTracks.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse(null);
        this.startSeconds = startSeconds;
        this.endSeconds = endSeconds;
        this.inputPath = inputPath.toString();
        this.outputPath = outputPath.toString();
        this.createdAt = Instant.now();
    }

    public String getId() { return id; }
    public String getOriginalFilename() { return originalFilename; }
    public String getTargetFormat() { return targetFormat; }
    public String getVideoCodec() { return videoCodec; }
    public String getAudioCodec() { return audioCodec; }
    public Integer getScaleHeight() { return scaleHeight; }
    public Double getFps() { return fps; }
    public Compression getCompression() { return compression; }
    public Integer getVideoBitrate() { return videoBitrate; }
    public Integer getAudioBitrate() { return audioBitrate; }
    public AudioMode getAudioMode() { return audioMode; }
    public Double getStartSeconds() { return startSeconds; }
    public Double getEndSeconds() { return endSeconds; }
    public Instant getCreatedAt() { return createdAt; }

    public List<Integer> getAudioTrackList() {
        List<Integer> tracks = new ArrayList<>();
        if (audioTracks != null && !audioTracks.isBlank()) {
            for (String s : audioTracks.split(",")) {
                tracks.add(Integer.parseInt(s.trim()));
            }
        }
        return tracks;
    }

    public boolean hasTrim() { return startSeconds != null && endSeconds != null; }

    public boolean hasVideoEncode() {
        return videoCodec != null || scaleHeight != null || fps != null
                || compression != null || videoBitrate != null;
    }

    public boolean hasAudioEdit() {
        return audioMode == AudioMode.SELECT || audioMode == AudioMode.MERGE;
    }

    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public Path getInputPath() { return Path.of(inputPath); }
    public Path getOutputPath() { return Path.of(outputPath); }

    public JobStatus getStatus() { return status; }
    public void setStatus(JobStatus status) { this.status = status; }

    public int getProgress() { return progress; }
    public void setProgress(int progress) { this.progress = progress; }

    public double getDurationSeconds() { return durationSeconds; }
    public void setDurationSeconds(double durationSeconds) { this.durationSeconds = durationSeconds; }

    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }

    public String getCommand() { return command; }
    public void setCommand(String command) { this.command = command; }

    /** The download filename presented to the user: original base name (+ suffix) + new extension. */
    public String getOutputFilename() {
        String base = originalFilename;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        String suffix = hasTrim() ? "-clip" : "-edited";
        return base + suffix + "." + targetFormat;
    }
}
