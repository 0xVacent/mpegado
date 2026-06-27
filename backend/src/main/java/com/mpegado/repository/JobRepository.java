package com.mpegado.repository;

import com.mpegado.model.ConversionJob;
import com.mpegado.model.JobStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface JobRepository extends JpaRepository<ConversionJob, String> {

    List<ConversionJob> findAllByOrderByCreatedAtDesc();

    List<ConversionJob> findByStatusIn(Collection<JobStatus> statuses);

    List<ConversionJob> findByCreatedAtBefore(Instant cutoff);
}
