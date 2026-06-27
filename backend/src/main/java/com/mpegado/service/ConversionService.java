package com.mpegado.service;

import com.mpegado.model.AudioMode;
import com.mpegado.model.Compression;
import com.mpegado.model.ConversionJob;
import com.mpegado.model.JobStatus;
import com.mpegado.repository.JobRepository;
import com.mpegado.web.dto.ProcessRequest;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Owns the lifecycle of edit jobs: builds one ffmpeg command that may combine a
 * trim and a format/codec conversion, runs it in a background thread pool, tracks
 * progress, and persists every state transition to SQLite via {@link JobRepository}.
 */
@Service
public class ConversionService {

    private static final Logger log = LoggerFactory.getLogger(ConversionService.class);

    private final String ffmpeg;
    private final String ffprobe;
    private final Path workDir;
    private final JobRepository repository;
    private final CodecService codecService;
    private final ExecutorService workers;

    public ConversionService(
            JobRepository repository,
            CodecService codecService,
            @Value("${mpegado.ffmpeg-path:ffmpeg}") String ffmpeg,
            @Value("${mpegado.ffprobe-path:ffprobe}") String ffprobe,
            @Value("${mpegado.work-dir:${java.io.tmpdir}/mpegado}") String workDir,
            @Value("${mpegado.worker-threads:2}") int workerThreads) {
        this.repository = repository;
        this.codecService = codecService;
        this.ffmpeg = ffmpeg;
        this.ffprobe = ffprobe;
        this.workDir = Path.of(workDir);
        this.workers = Executors.newFixedThreadPool(Math.max(1, workerThreads));
    }

    @PostConstruct
    void init() throws IOException {
        Files.createDirectories(workDir);
        log.info("mpegado work dir: {}", workDir.toAbsolutePath());
        recoverOrphanedJobs();
    }

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    private void recoverOrphanedJobs() {
        List<ConversionJob> orphans = repository.findByStatusIn(List.of(JobStatus.QUEUED, JobStatus.RUNNING));
        for (ConversionJob job : orphans) {
            job.setStatus(JobStatus.FAILED);
            job.setErrorMessage("Interrupted by server restart");
            job.setCompletedAt(Instant.now());
        }
        if (!orphans.isEmpty()) {
            repository.saveAll(orphans);
            log.info("Marked {} orphaned job(s) as FAILED after restart", orphans.size());
        }
    }

    public List<ConversionJob> getJobs() {
        return repository.findAllByOrderByCreatedAtDesc();
    }

    public ConversionJob getJob(String id) {
        return repository.findById(id).orElse(null);
    }

    /**
     * Builds and queues one job applying the requested edits to an already-uploaded
     * original (a {@code Source}) — no re-upload. Trim alone uses stream copy; any
     * conversion re-encodes (and makes the trim frame-accurate).
     */
    public ConversionJob submitProcess(Path originalPath, String originalFilename,
                                       ProcessRequest req) throws IOException {
        if (!Files.exists(originalPath)) {
            throw new IllegalArgumentException("Source file is no longer available");
        }
        boolean trim = req.hasTrim();
        boolean convert = req.hasConvert();
        boolean audio = req.hasAudio();
        if (!trim && !convert && !audio) {
            throw new IllegalArgumentException("No edits specified");
        }

        Double start = null;
        Double end = null;
        if (trim) {
            start = req.trim().startSeconds();
            end = req.trim().endSeconds();
            validateTrimTimes(start, end);
        }

        String sourceExt = formatForContainer(originalFilename);
        String format = sourceExt;
        String vCodec = null;
        String aCodec = null;
        Integer scaleHeight = null;
        Double fps = null;
        Compression compression = null;
        Integer videoBitrate = null;
        Integer audioBitrate = null;
        if (convert) {
            ProcessRequest.ConvertSpec c = req.convert();
            format = c.targetFormat() != null ? requireFormat(c.targetFormat()) : sourceExt;
            vCodec = validateCodec(c.videoCodec(), codecService::isVideoCodecAllowed, "videoCodec");
            aCodec = validateCodec(c.audioCodec(), codecService::isAudioCodecAllowed, "audioCodec");
            scaleHeight = validateScaleHeight(c.scaleHeight());
            fps = validateFps(c.fps());
            compression = parseCompression(c.compression());

            if (c.maxSizeMb() != null) {
                // Target-size mode: derive a constrained bitrate from the output length.
                double outputDuration = trim ? (end - start) : probeDuration(originalPath);
                if (outputDuration <= 0) {
                    throw new IllegalArgumentException("Could not determine duration for size targeting");
                }
                if (vCodec == null) {
                    vCodec = defaultVideoCodec(format);
                }
                if (aCodec == null) {
                    aCodec = "aac";
                }
                audioBitrate = (aCodec.toLowerCase(Locale.ROOT).contains("opus")) ? 96_000 : 128_000;
                videoBitrate = computeVideoBitrate(c.maxSizeMb(), outputDuration, audioBitrate);
                compression = null; // bitrate target overrides quality mode
            } else if (compression != null && vCodec == null) {
                // Default to a CRF-capable encoder so the compression value maps correctly.
                vCodec = defaultVideoCodec(format);
            }
        }

        AudioMode audioMode = null;
        List<Integer> tracks = List.of();
        if (audio) {
            audioMode = parseAudioMode(req.audio().mode());
            tracks = req.audio().tracks() != null ? req.audio().tracks() : List.of();
        }

        String id = UUID.randomUUID().toString();
        Path jobDir = workDir.resolve(id);
        Files.createDirectories(jobDir);
        Path outputPath = jobDir.resolve("output." + format);

        ConversionJob job = new ConversionJob(id, originalFilename, format, vCodec, aCodec,
                scaleHeight, fps, compression, videoBitrate, audioBitrate,
                audioMode, tracks, start, end, originalPath, outputPath);
        repository.save(job);
        workers.submit(() -> runConversion(id));
        return job;
    }

    private void runConversion(String jobId) {
        Optional<ConversionJob> loaded = repository.findById(jobId);
        if (loaded.isEmpty()) {
            return;
        }
        ConversionJob job = loaded.get();
        try {
            job.setStatus(JobStatus.RUNNING);
            // Output length is the trimmed window if trimming, otherwise the full source.
            double total = job.hasTrim()
                    ? job.getEndSeconds() - job.getStartSeconds()
                    : probeDuration(job.getInputPath());
            job.setDurationSeconds(total);

            List<String> cmd = FfmpegCommandBuilder.build(ffmpeg, job);
            job.setCommand(String.join(" ", cmd));
            repository.save(job);
            log.info("Job {} running: {}", job.getId(), job.getCommand());

            ProcessBuilder pb = new ProcessBuilder(cmd);
            Process process = pb.start();

            StringBuilder errTail = new StringBuilder();
            Thread errReader = new Thread(() -> drainStderr(process.getErrorStream(), errTail));
            errReader.setDaemon(true);
            errReader.start();

            parseProgress(process.getInputStream(), job);

            int exit = process.waitFor();
            errReader.join(2000);

            if (exit == 0 && Files.exists(job.getOutputPath())) {
                job.setProgress(100);
                job.setStatus(JobStatus.COMPLETED);
                log.info("Job {} completed", job.getId());
            } else {
                fail(job, "ffmpeg exited with code " + exit + tail(errTail));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(job, "Conversion interrupted");
        } catch (Exception e) {
            log.error("Job {} failed", job.getId(), e);
            fail(job, e.getMessage());
        } finally {
            job.setCompletedAt(Instant.now());
            repository.save(job);
        }
    }

    private void parseProgress(InputStream stdout, ConversionJob job) throws IOException {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stdout, StandardCharsets.UTF_8))) {
            String line;
            int lastSaved = -1;
            while ((line = reader.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq < 0) continue;
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                if ("out_time_us".equals(key) && job.getDurationSeconds() > 0) {
                    try {
                        double seconds = Long.parseLong(value) / 1_000_000.0;
                        int pct = (int) Math.floor(seconds / job.getDurationSeconds() * 100);
                        pct = Math.max(0, Math.min(99, pct));
                        job.setProgress(pct);
                        if (pct != lastSaved) {
                            repository.save(job);
                            lastSaved = pct;
                        }
                    } catch (NumberFormatException ignored) {
                        // ffmpeg emits "N/A" before the first frame; skip it.
                    }
                }
            }
        }
    }

    private double probeDuration(Path input) {
        List<String> cmd = List.of(
                ffprobe, "-v", "error",
                "-show_entries", "format=duration",
                "-of", "default=noprint_wrappers=1:nokey=1",
                input.toString());
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out;
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                out = r.readLine();
            }
            p.waitFor(10, TimeUnit.SECONDS);
            return (out == null || out.isBlank()) ? 0 : Double.parseDouble(out.trim());
        } catch (Exception e) {
            log.warn("Could not probe duration for {}: {}", input, e.getMessage());
            return 0;
        }
    }

    private void drainStderr(InputStream stderr, StringBuilder tail) {
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(stderr, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                tail.append(line).append('\n');
                if (tail.length() > 8192) {
                    tail.delete(0, tail.length() - 8192);
                }
            }
        } catch (IOException ignored) {
            // Process ended; nothing more to read.
        }
    }

    private void fail(ConversionJob job, String message) {
        job.setStatus(JobStatus.FAILED);
        job.setErrorMessage(message == null ? "Unknown error" : message);
    }

    private static String tail(StringBuilder errTail) {
        String t = errTail.toString().trim();
        return t.isEmpty() ? "" : ": " + t.substring(Math.max(0, t.length() - 500));
    }

    /**
     * Bits/s for the video stream so the whole file fits under {@code maxSizeMb}
     * (90% of the limit as headroom for container overhead), after reserving audio.
     */
    private static int computeVideoBitrate(double maxSizeMb, double durationSeconds, int audioBitrate) {
        double budgetBits = maxSizeMb * 1_000_000.0 * 8.0 * 0.90;
        double audioBits = (double) audioBitrate * durationSeconds;
        double videoBps = (budgetBits - audioBits) / durationSeconds;
        if (videoBps < 50_000) {
            throw new IllegalArgumentException(
                    "Target size is too small for this clip length — raise the size limit or trim shorter");
        }
        return (int) Math.floor(videoBps);
    }

    private static Integer validateScaleHeight(Integer height) {
        if (height == null) {
            return null;
        }
        if (height < 16 || height > 4320) {
            throw new IllegalArgumentException("scaleHeight must be between 16 and 4320");
        }
        return height;
    }

    private static Double validateFps(Double fps) {
        if (fps == null) {
            return null;
        }
        if (fps <= 0 || fps > 240) {
            throw new IllegalArgumentException("fps must be between 0 and 240");
        }
        return fps;
    }

    private static Compression parseCompression(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Compression.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid compression: " + value);
        }
    }

    private static AudioMode parseAudioMode(String value) {
        try {
            return AudioMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid audio mode: " + value);
        }
    }

    /** WebM requires VP9; everything else defaults to H.264 so CRF applies. */
    private static String defaultVideoCodec(String format) {
        return "webm".equalsIgnoreCase(format) ? "libvpx-vp9" : "libx264";
    }

    private static void validateTrimTimes(double startSeconds, double endSeconds) {
        if (startSeconds < 0) {
            throw new IllegalArgumentException("startSeconds must be >= 0");
        }
        if (endSeconds <= startSeconds) {
            throw new IllegalArgumentException("endSeconds must be greater than startSeconds");
        }
    }

    private static String formatForContainer(String filename) {
        String ext = extensionOf(filename);
        return ext.isEmpty() ? "mp4" : ext;
    }

    private static String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot >= 0 && dot < filename.length() - 1
                ? filename.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    private String requireFormat(String value) {
        String trimmed = value.trim();
        if (!codecService.isFormatAllowed(trimmed)) {
            throw new IllegalArgumentException("Unsupported targetFormat: " + value);
        }
        return trimmed;
    }

    /** Returns null when no codec was requested (auto), else the validated value. */
    private static String validateCodec(String value, Predicate<String> allowed, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!allowed.test(trimmed)) {
            throw new IllegalArgumentException("Unsupported " + field + ": " + value);
        }
        return trimmed;
    }
}
