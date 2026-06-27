package com.mpegado.web;

import com.mpegado.model.ConversionJob;
import com.mpegado.model.JobStatus;
import com.mpegado.model.Source;
import com.mpegado.service.ConversionService;
import com.mpegado.service.SourceService;
import com.mpegado.web.dto.JobResponse;
import com.mpegado.web.dto.ProcessRequest;
import org.springframework.core.io.PathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/jobs")
public class JobController {

    private final ConversionService conversionService;
    private final SourceService sourceService;

    public JobController(ConversionService conversionService, SourceService sourceService) {
        this.conversionService = conversionService;
        this.sourceService = sourceService;
    }

    /** Applies the requested edits (trim and/or convert) to a source in a single ffmpeg job. */
    @PostMapping("/process")
    public ResponseEntity<JobResponse> process(@RequestBody ProcessRequest request) throws IOException {
        if (request.sourceId() == null || request.sourceId().isBlank()) {
            throw new IllegalArgumentException("sourceId is required");
        }
        Source source = sourceService.get(request.sourceId());
        if (source == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Source not found: " + request.sourceId());
        }
        ConversionJob job = conversionService.submitProcess(
                source.getOriginalPath(), source.getOriginalFilename(), request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(JobResponse.from(job));
    }

    @GetMapping
    public List<JobResponse> list() {
        return conversionService.getJobs().stream().map(JobResponse::from).toList();
    }

    @GetMapping("/{id}")
    public JobResponse get(@PathVariable String id) {
        return JobResponse.from(requireJob(id));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable String id) {
        ConversionJob job = requireJob(id);
        if (job.getStatus() != JobStatus.COMPLETED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Job is not completed");
        }
        Resource resource = new PathResource(job.getOutputPath());
        if (!resource.exists()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Output file missing");
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + job.getOutputFilename() + "\"")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(resource);
    }

    private ConversionJob requireJob(String id) {
        ConversionJob job = conversionService.getJob(id);
        if (job == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found: " + id);
        }
        return job;
    }
}
