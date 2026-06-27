package com.mpegado.service;

import com.mpegado.web.dto.CapabilitiesResponse;
import com.mpegado.web.dto.CapabilitiesResponse.CodecOption;
import com.mpegado.web.dto.CapabilitiesResponse.FormatOption;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Probes {@code ffmpeg -encoders} once at startup to discover which encoders are
 * actually installed (including hardware AMF/NVENC/QSV). Exposes the resulting
 * capability set both for the UI ({@code /api/capabilities}) and for validating
 * incoming conversion requests.
 */
@Service
public class CodecService {

    private static final Logger log = LoggerFactory.getLogger(CodecService.class);
    private static final Pattern ENCODER_LINE = Pattern.compile("^\\s*[VAS]\\S{5}\\s+(\\S+)");

    /** Curated catalog; only entries whose encoder is present are exposed. "copy" is always allowed. */
    private static final List<CodecOption> VIDEO_CATALOG = List.of(
            new CodecOption("copy", "Copy (no re-encode)", false),
            new CodecOption("libx264", "H.264 (libx264, CPU)", false),
            new CodecOption("libx265", "H.265 / HEVC (libx265, CPU)", false),
            new CodecOption("libvpx-vp9", "VP9 (libvpx, CPU)", false),
            new CodecOption("libaom-av1", "AV1 (libaom, CPU — slow)", false),
            new CodecOption("h264_amf", "H.264 (AMD GPU)", true),
            new CodecOption("hevc_amf", "H.265 / HEVC (AMD GPU)", true),
            new CodecOption("av1_amf", "AV1 (AMD GPU)", true),
            new CodecOption("h264_nvenc", "H.264 (NVIDIA GPU)", true),
            new CodecOption("hevc_nvenc", "H.265 / HEVC (NVIDIA GPU)", true),
            new CodecOption("av1_nvenc", "AV1 (NVIDIA GPU)", true)
    );

    private static final List<CodecOption> AUDIO_CATALOG = List.of(
            new CodecOption("copy", "Copy (no re-encode)", false),
            new CodecOption("aac", "AAC", false),
            new CodecOption("libmp3lame", "MP3 (libmp3lame)", false),
            new CodecOption("libopus", "Opus (libopus)", false),
            new CodecOption("flac", "FLAC", false)
    );

    private static final List<FormatOption> FORMATS = List.of(
            new FormatOption("mp4", "MP4"),
            new FormatOption("mkv", "MKV (Matroska)"),
            new FormatOption("webm", "WebM"),
            new FormatOption("mov", "QuickTime MOV"),
            new FormatOption("avi", "AVI"),
            new FormatOption("gif", "Animated GIF"),
            new FormatOption("mp3", "MP3 (audio)"),
            new FormatOption("m4a", "M4A (audio)"),
            new FormatOption("wav", "WAV (audio)"),
            new FormatOption("flac", "FLAC (audio)")
    );

    private final String ffmpeg;

    /** Hardware H.264 encoders, in preference order, used to accelerate preview proxies. */
    private static final List<String> PREVIEW_HW_ENCODERS = List.of("h264_amf", "h264_nvenc", "h264_qsv");

    private List<CodecOption> videoCodecs = List.of();
    private List<CodecOption> audioCodecs = List.of();
    private Set<String> allowedVideo = Set.of();
    private Set<String> allowedAudio = Set.of();
    private final Set<String> allowedFormats = new HashSet<>();
    private volatile String previewVideoEncoder = "libx264";

    public CodecService(@Value("${mpegado.ffmpeg-path:ffmpeg}") String ffmpeg) {
        this.ffmpeg = ffmpeg;
    }

    @PostConstruct
    void probe() {
        Set<String> present = readAvailableEncoders();
        // Software/copy: trust the -encoders listing. Hardware: only keep encoders that
        // pass a trial encode, since -encoders lists all *compiled* encoders regardless of
        // whether the matching GPU/driver is actually present on this machine.
        videoCodecs = VIDEO_CATALOG.stream()
                .filter(c -> "copy".equals(c.value()) || present.contains(c.value()))
                .filter(c -> !c.hardware() || encoderWorks(c.value()))
                .toList();
        audioCodecs = AUDIO_CATALOG.stream()
                .filter(c -> "copy".equals(c.value()) || present.contains(c.value()))
                .toList();
        allowedVideo = videoCodecs.stream().map(CodecOption::value).collect(java.util.stream.Collectors.toSet());
        allowedAudio = audioCodecs.stream().map(CodecOption::value).collect(java.util.stream.Collectors.toSet());
        FORMATS.forEach(f -> allowedFormats.add(f.value()));

        previewVideoEncoder = PREVIEW_HW_ENCODERS.stream()
                .filter(allowedVideo::contains)
                .findFirst()
                .orElse("libx264");

        long hw = videoCodecs.stream().filter(CodecOption::hardware).count();
        log.info("Codec probe: {} video ({} hardware), {} audio encoders available; preview encoder: {}",
                videoCodecs.size(), hw, audioCodecs.size(), previewVideoEncoder);
    }

    public CapabilitiesResponse capabilities() {
        return new CapabilitiesResponse(FORMATS, videoCodecs, audioCodecs);
    }

    /**
     * The H.264 encoder to use for preview proxies — a working hardware encoder
     * (AMF/NVENC/QSV) when one is present, otherwise {@code libx264}.
     */
    public String previewVideoEncoder() { return previewVideoEncoder; }

    public boolean isVideoCodecAllowed(String value) { return allowedVideo.contains(value); }
    public boolean isAudioCodecAllowed(String value) { return allowedAudio.contains(value); }
    public boolean isFormatAllowed(String value) { return allowedFormats.contains(value); }

    /** Trial-encodes one frame of a synthetic source to confirm the GPU/driver can use this encoder. */
    private boolean encoderWorks(String encoder) {
        try {
            Process p = new ProcessBuilder(
                    ffmpeg, "-hide_banner", "-loglevel", "error",
                    "-f", "lavfi", "-i", "color=c=black:s=256x256:r=5:d=1",
                    "-frames:v", "5", "-c:v", encoder, "-f", "null", "-")
                    .redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();   // drain so the process can exit
            if (!p.waitFor(15, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            boolean ok = p.exitValue() == 0;
            log.debug("Hardware encoder {} trial: {}", encoder, ok ? "OK" : "unavailable");
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    private Set<String> readAvailableEncoders() {
        Set<String> names = new HashSet<>();
        try {
            Process p = new ProcessBuilder(ffmpeg, "-hide_banner", "-encoders")
                    .redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    Matcher m = ENCODER_LINE.matcher(line);
                    if (m.find()) {
                        names.add(m.group(1));
                    }
                }
            }
            p.waitFor(15, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("Could not probe ffmpeg encoders ({}). Falling back to software codecs only.",
                    e.getMessage());
        }
        return names;
    }
}
