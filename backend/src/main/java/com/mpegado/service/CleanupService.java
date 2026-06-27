package com.mpegado.service;

import com.mpegado.model.ConversionJob;
import com.mpegado.model.JobStatus;
import com.mpegado.repository.JobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Periodically deletes the work directory and database row of jobs older than a
 * configurable TTL, so converted files don't accumulate forever. Active
 * (QUEUED/RUNNING) jobs are never touched.
 */
@Service
public class CleanupService {

    private static final Logger log = LoggerFactory.getLogger(CleanupService.class);

    private final JobRepository repository;
    private final long ttlHours;

    public CleanupService(JobRepository repository,
                          @Value("${mpegado.cleanup.ttl-hours:24}") long ttlHours) {
        this.repository = repository;
        this.ttlHours = ttlHours;
    }

    /** Runs on a fixed delay (default: every hour). First run is delayed one interval. */
    @Scheduled(fixedDelayString = "${mpegado.cleanup.interval-ms:3600000}",
            initialDelayString = "${mpegado.cleanup.interval-ms:3600000}")
    public void purgeExpiredJobs() {
        Instant cutoff = Instant.now().minus(Duration.ofHours(ttlHours));
        List<ConversionJob> expired = repository.findByCreatedAtBefore(cutoff).stream()
                .filter(job -> job.getStatus() != JobStatus.QUEUED && job.getStatus() != JobStatus.RUNNING)
                .toList();

        if (expired.isEmpty()) {
            return;
        }
        for (ConversionJob job : expired) {
            deleteJobDirectory(job);
        }
        repository.deleteAll(expired);
        log.info("Cleanup removed {} job(s) older than {}h", expired.size(), ttlHours);
    }

    /** Deletes the job's working directory (input + output) recursively. */
    private void deleteJobDirectory(ConversionJob job) {
        Path jobDir = job.getOutputPath().getParent();
        if (jobDir == null || !Files.exists(jobDir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(jobDir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.warn("Could not delete {}: {}", p, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.warn("Could not walk {} for cleanup: {}", jobDir, e.getMessage());
        }
    }
}
