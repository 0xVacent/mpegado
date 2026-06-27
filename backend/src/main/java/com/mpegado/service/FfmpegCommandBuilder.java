package com.mpegado.service;

import com.mpegado.model.AudioMode;
import com.mpegado.model.Compression;
import com.mpegado.model.ConversionJob;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Translates a {@link ConversionJob} into a single ffmpeg command line, combining
 * trim, resize, fps, compression, codec/format conversion and audio selection in
 * one pass. Deciding copy vs re-encode per stream lives here.
 */
final class FfmpegCommandBuilder {

    private FfmpegCommandBuilder() {}

    static List<String> build(String ffmpeg, ConversionJob job) {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpeg);
        cmd.add("-y");

        if (job.hasTrim()) {
            cmd.add("-ss");
            cmd.add(seconds(job.getStartSeconds()));
        }
        cmd.add("-i");
        cmd.add(job.getInputPath().toString());
        if (job.hasTrim()) {
            cmd.add("-t");
            cmd.add(seconds(job.getEndSeconds() - job.getStartSeconds()));
        }

        List<String> videoFilters = videoFilters(job);
        boolean merge = job.getAudioMode() == AudioMode.MERGE;

        if (merge) {
            buildMerge(cmd, job, videoFilters);
        } else {
            buildSimple(cmd, job, videoFilters);
        }

        cmd.add("-progress");
        cmd.add("pipe:1");
        cmd.add("-nostats");
        cmd.add(job.getOutputPath().toString());
        return cmd;
    }

    // --- the common case: -vf for video, -map for audio selection ---
    private static void buildSimple(List<String> cmd, ConversionJob job, List<String> videoFilters) {
        if (!videoFilters.isEmpty()) {
            cmd.add("-vf");
            cmd.add(String.join(",", videoFilters));
        }

        cmd.add("-map");
        cmd.add("0:v:0");
        if (job.getAudioMode() == AudioMode.SELECT) {
            for (Integer t : job.getAudioTrackList()) {
                cmd.add("-map");
                cmd.add("0:a:" + t);
            }
        } else {
            cmd.add("-map");
            cmd.add("0:a?");   // keep all audio (optional, ignored if none)
        }

        boolean videoReencode = job.hasVideoEncode() || !videoFilters.isEmpty();
        addVideoCodec(cmd, job, videoReencode);

        if (job.getAudioCodec() != null || job.getAudioBitrate() != null) {
            addAudioCodec(cmd, job, "aac");
        } else {
            cmd.add("-c:a");
            cmd.add("copy");
        }
    }

    // --- merge: amix the selected audio tracks; video filters fold into filter_complex ---
    private static void buildMerge(List<String> cmd, ConversionJob job, List<String> videoFilters) {
        List<Integer> tracks = job.getAudioTrackList();
        if (tracks.isEmpty()) {
            tracks = List.of(0); // nothing selected: fall back to the first track
        }

        StringBuilder fc = new StringBuilder();
        boolean filteredVideo = !videoFilters.isEmpty();
        if (filteredVideo) {
            fc.append("[0:v]").append(String.join(",", videoFilters)).append("[v];");
        }
        for (Integer t : tracks) {
            fc.append("[0:a:").append(t).append("]");
        }
        fc.append("amix=inputs=").append(tracks.size()).append(":duration=longest[a]");

        cmd.add("-filter_complex");
        cmd.add(fc.toString());
        cmd.add("-map");
        cmd.add(filteredVideo ? "[v]" : "0:v:0");
        cmd.add("-map");
        cmd.add("[a]");

        addVideoCodec(cmd, job, job.hasVideoEncode() || filteredVideo);

        addAudioCodec(cmd, job, "aac");
    }

    private static void addVideoCodec(List<String> cmd, ConversionJob job, boolean reencode) {
        if (!reencode) {
            cmd.add("-c:v");
            cmd.add("copy");
            return;
        }
        if (job.getVideoCodec() != null) {
            cmd.add("-c:v");
            cmd.add(job.getVideoCodec());
        }
        if (job.getVideoBitrate() != null) {
            // Target-size mode: constrain the bitrate so the file lands under the cap.
            String vb = job.getVideoBitrate().toString();
            cmd.add("-b:v");
            cmd.add(vb);
            cmd.add("-maxrate");
            cmd.add(vb);
            cmd.add("-bufsize");
            cmd.add(Integer.toString(job.getVideoBitrate() * 2));
        } else if (job.getCompression() != null) {
            cmd.addAll(qualityArgs(job.getVideoCodec(), job.getCompression()));
        }
    }

    private static void addAudioCodec(List<String> cmd, ConversionJob job, String fallback) {
        cmd.add("-c:a");
        cmd.add(job.getAudioCodec() != null ? job.getAudioCodec() : fallback);
        if (job.getAudioBitrate() != null) {
            cmd.add("-b:a");
            cmd.add(job.getAudioBitrate().toString());
        }
    }

    private static List<String> videoFilters(ConversionJob job) {
        List<String> filters = new ArrayList<>();
        if (job.getScaleHeight() != null) {
            filters.add("scale=-2:" + job.getScaleHeight());
        }
        if (job.getFps() != null) {
            filters.add("fps=" + trimNumber(job.getFps()));
        }
        return filters;
    }

    /** Maps a compression level to the right quality flag for the encoder family. */
    static List<String> qualityArgs(String videoCodec, Compression compression) {
        int q = compression.quality();
        String codec = videoCodec == null ? "" : videoCodec.toLowerCase(Locale.ROOT);
        if (codec.contains("amf")) {
            return List.of("-rc", "cqp", "-qp_i", str(q), "-qp_p", str(q), "-qp_b", str(q));
        }
        if (codec.contains("nvenc")) {
            return List.of("-rc", "constqp", "-qp", str(q));
        }
        if (codec.contains("qsv")) {
            return List.of("-global_quality", str(q));
        }
        if (codec.equals("libvpx-vp9")) {
            return List.of("-b:v", "0", "-crf", str(q));
        }
        // libx264 / libx265 / libaom-av1 / default container encoder
        return List.of("-crf", str(q));
    }

    private static String seconds(double s) {
        return String.format(Locale.ROOT, "%.3f", s);
    }

    private static String str(int v) {
        return Integer.toString(v);
    }

    private static String trimNumber(double v) {
        if (v == Math.floor(v)) {
            return Long.toString((long) v);
        }
        return String.format(Locale.ROOT, "%.3f", v);
    }
}
