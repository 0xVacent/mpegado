package com.mpegado.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mpegado.model.Source;
import com.mpegado.model.SourceStatus;
import com.mpegado.web.dto.MediaInfo;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Stores uploaded originals and builds a downscaled H.264 preview proxy for each,
 * so the browser can preview files whose original codec it cannot decode. Sources
 * are in-memory and their files are swept off disk by a scheduled TTL cleanup.
 */
@Service
public class SourceService {

    private static final Logger log = LoggerFactory.getLogger(SourceService.class);

    private final String ffmpeg;
    private final String ffprobe;
    private final Path sourcesDir;
    private final long ttlHours;
    private final ObjectMapper objectMapper;
    private final CodecService codecService;
    private final ConcurrentHashMap<String, Source> sources = new ConcurrentHashMap<>();
    private final ExecutorService workers;

    public SourceService(
            ObjectMapper objectMapper,
            CodecService codecService,
            @Value("${mpegado.ffmpeg-path:ffmpeg}") String ffmpeg,
            @Value("${mpegado.ffprobe-path:ffprobe}") String ffprobe,
            @Value("${mpegado.work-dir:${java.io.tmpdir}/mpegado}") String workDir,
            @Value("${mpegado.cleanup.ttl-hours:24}") long ttlHours,
            @Value("${mpegado.worker-threads:2}") int workerThreads) {
        this.objectMapper = objectMapper;
        this.codecService = codecService;
        this.ffmpeg = ffmpeg;
        this.ffprobe = ffprobe;
        this.sourcesDir = Path.of(workDir).resolve("sources");
        this.ttlHours = ttlHours;
        this.workers = Executors.newFixedThreadPool(Math.max(1, workerThreads));
    }

    @PostConstruct
    void init() throws IOException {
        Files.createDirectories(sourcesDir);
    }

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    public Source get(String id) {
        return sources.get(id);
    }

    /** Saves the upload and probes its metadata (fast, no transcode); returns immediately. */
    public Source create(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("No file uploaded");
        }
        String id = UUID.randomUUID().toString();
        Path dir = sourcesDir.resolve(id);
        Files.createDirectories(dir);

        String original = StringUtils.cleanPath(
                file.getOriginalFilename() == null ? "upload" : file.getOriginalFilename());
        String ext = extensionOf(original);
        Path originalPath = dir.resolve("original" + (ext.isEmpty() ? "" : "." + ext));

        file.transferTo(originalPath);

        Source source = new Source(id, original, originalPath);
        MediaInfo info = probeMediaInfo(originalPath);
        source.setMediaInfo(info);
        if (info != null && info.durationSeconds() != null) {
            source.setDurationSeconds(info.durationSeconds());
        }
        sources.put(id, source);
        return source;
    }

    public Source.Proxy getProxy(String id, int track) {
        Source source = sources.get(id);
        return source == null ? null : source.existingProxy(track);
    }

    /**
     * Lazily builds the preview proxy for a given audio track (only when the browser
     * can't play the original, or to switch tracks). Idempotent per track.
     */
    public void ensureProxy(String id, int track) {
        Source source = sources.get(id);
        if (source == null) {
            throw new IllegalArgumentException("Source not found: " + id);
        }
        Source.Proxy proxy = source.proxyFor(track);
        synchronized (proxy) {
            if (proxy.getStatus() == SourceStatus.NONE) {
                proxy.setStatus(SourceStatus.PREPARING);
                workers.submit(() -> buildProxy(source, proxy));
            }
        }
    }

    private void buildProxy(Source source, Source.Proxy proxy) {
        try {
            boolean hasVideo = source.getMediaInfo() != null && source.getMediaInfo().video() != null;
            String encoder = hasVideo ? codecService.previewVideoEncoder() : "libx264";

            // Try the (possibly hardware) encoder first. If a GPU encoder chokes on this
            // particular input, fall back to libx264 so the preview still gets built.
            Attempt result = runProxyEncode(source, proxy, hasVideo, encoder);
            if (!result.ok() && hasVideo && !"libx264".equals(encoder)) {
                log.warn("Source {} proxy hardware encoder {} failed (track {}); retrying with libx264",
                        source.getId(), encoder, proxy.getTrack());
                result = runProxyEncode(source, proxy, true, "libx264");
            }

            if (result.ok()) {
                proxy.setStatus(SourceStatus.READY);
                log.info("Source {} preview proxy ready (track {}, {})",
                        source.getId(), proxy.getTrack(), result.encoder());
            } else {
                proxy.setErrorMessage("Preview generation failed (ffmpeg exit " + result.exit() + ")");
                proxy.setStatus(SourceStatus.FAILED);
                log.warn("Source {} proxy failed (track {}): {}", source.getId(), proxy.getTrack(),
                        result.tail().substring(Math.max(0, result.tail().length() - 300)));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            proxy.setErrorMessage("Preview generation interrupted");
            proxy.setStatus(SourceStatus.FAILED);
        } catch (Exception e) {
            proxy.setErrorMessage(e.getMessage());
            proxy.setStatus(SourceStatus.FAILED);
            log.warn("Source {} proxy error (track {})", source.getId(), proxy.getTrack(), e);
        }
    }

    private record Attempt(boolean ok, int exit, String encoder, String tail) {}

    /** Runs one ffmpeg proxy encode with the given video encoder; returns the outcome. */
    private Attempt runProxyEncode(Source source, Source.Proxy proxy, boolean hasVideo, String encoder)
            throws IOException, InterruptedException {
        // Downscale to <=480p H.264 + AAC with faststart so the browser can stream & seek it,
        // mapping the requested audio track.
        List<String> cmd = new ArrayList<>(List.of(
                ffmpeg, "-y", "-i", source.getOriginalPath().toString(),
                "-map", "0:v:0?", "-map", "0:a:" + proxy.getTrack() + "?"));
        if (hasVideo) {
            cmd.addAll(List.of("-vf", "scale=-2:480", "-c:v", encoder));
            cmd.addAll(previewQualityArgs(encoder));
        }
        cmd.addAll(List.of("-c:a", "aac", "-ac", "2", "-movflags", "+faststart",
                proxy.getPath().toString()));

        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String tail = drain(p);
        int exit = p.waitFor();
        boolean ok = exit == 0 && Files.exists(proxy.getPath());
        return new Attempt(ok, exit, encoder, tail);
    }

    /** Constant-quality (~CRF/QP 28) args matched to the encoder family, tuned for speed. */
    private static List<String> previewQualityArgs(String encoder) {
        if (encoder.endsWith("_amf")) {
            return List.of("-quality", "speed", "-rc", "cqp", "-qp_i", "28", "-qp_p", "28", "-qp_b", "28");
        } else if (encoder.endsWith("_nvenc")) {
            return List.of("-preset", "p4", "-rc", "constqp", "-qp", "28");
        } else if (encoder.endsWith("_qsv")) {
            return List.of("-global_quality", "28");
        }
        return List.of("-preset", "veryfast", "-crf", "28");
    }

    /** Runs ffprobe with JSON output to extract container + per-stream codec details. */
    private MediaInfo probeMediaInfo(Path input) {
        List<String> cmd = List.of(
                ffprobe, "-v", "error", "-print_format", "json",
                "-show_format", "-show_streams", input.toString());
        try {
            Process p = new ProcessBuilder(cmd).start();
            byte[] json = p.getInputStream().readAllBytes();
            p.waitFor(15, TimeUnit.SECONDS);

            JsonNode root = objectMapper.readTree(json);
            JsonNode fmt = root.path("format");

            MediaInfo.VideoStream video = null;
            List<MediaInfo.AudioStream> audioTracks = new ArrayList<>();
            for (JsonNode s : root.path("streams")) {
                String type = s.path("codec_type").asText("");
                if (video == null && "video".equals(type)) {
                    video = new MediaInfo.VideoStream(
                            text(s, "codec_name"), intg(s, "width"), intg(s, "height"),
                            parseFps(text(s, "r_frame_rate")), text(s, "pix_fmt"), lng(s, "bit_rate"));
                } else if ("audio".equals(type)) {
                    JsonNode tags = s.path("tags");
                    audioTracks.add(new MediaInfo.AudioStream(
                            audioTracks.size(), text(s, "codec_name"), intg(s, "channels"),
                            text(s, "channel_layout"), intg(s, "sample_rate"), lng(s, "bit_rate"),
                            text(tags, "language"), text(tags, "title")));
                }
            }
            MediaInfo.AudioStream first = audioTracks.isEmpty() ? null : audioTracks.get(0);
            return new MediaInfo(text(fmt, "format_name"), dbl(fmt, "duration"),
                    lng(fmt, "size"), lng(fmt, "bit_rate"), video, first, audioTracks);
        } catch (Exception e) {
            log.warn("ffprobe metadata failed for {}: {}", input, e.getMessage());
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return (v == null || v.isNull()) ? null : v.asText();
    }

    private static Long lng(JsonNode node, String field) {
        try {
            String s = text(node, field);
            return s == null ? null : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer intg(JsonNode node, String field) {
        try {
            String s = text(node, field);
            return s == null ? null : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Double dbl(JsonNode node, String field) {
        try {
            String s = text(node, field);
            return s == null ? null : Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Parses ffprobe's "30000/1001" frame-rate fraction into ~29.97. */
    private static Double parseFps(String fraction) {
        if (fraction == null || !fraction.contains("/")) {
            return null;
        }
        try {
            String[] parts = fraction.split("/");
            double num = Double.parseDouble(parts[0]);
            double den = Double.parseDouble(parts[1]);
            return den == 0 ? null : Math.round(num / den * 100) / 100.0;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String drain(Process p) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > 8192) {
                    sb.delete(0, sb.length() - 8192);
                }
            }
        }
        return sb.toString();
    }

    /** Sweeps source directories older than the TTL off disk. */
    @Scheduled(fixedDelayString = "${mpegado.cleanup.interval-ms:3600000}",
            initialDelayString = "${mpegado.cleanup.interval-ms:3600000}")
    public void purgeExpiredSources() {
        Instant cutoff = Instant.now().minus(Duration.ofHours(ttlHours));
        List<Source> expired = sources.values().stream()
                .filter(s -> s.getCreatedAt().isBefore(cutoff))
                .toList();
        for (Source s : expired) {
            deleteDir(s.getOriginalPath().getParent());
            sources.remove(s.getId());
        }
        if (!expired.isEmpty()) {
            log.info("Cleanup removed {} source(s) older than {}h", expired.size(), ttlHours);
        }
    }

    private void deleteDir(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort
                }
            });
        } catch (IOException e) {
            log.warn("Could not delete source dir {}: {}", dir, e.getMessage());
        }
    }

    private static String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot >= 0 && dot < filename.length() - 1
                ? filename.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }
}
