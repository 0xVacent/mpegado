package com.mpegado.web;

import com.mpegado.model.Source;
import com.mpegado.model.SourceStatus;
import com.mpegado.service.SourceService;
import com.mpegado.web.dto.SourceResponse;
import org.springframework.core.io.PathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourceRegion;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/sources")
public class SourceController {

    private static final long CHUNK = 1024 * 1024; // 1 MB per range response

    private final SourceService sourceService;

    public SourceController(SourceService sourceService) {
        this.sourceService = sourceService;
    }

    @PostMapping
    public ResponseEntity<SourceResponse> create(@RequestParam("file") MultipartFile file)
            throws IOException {
        Source source = sourceService.create(file);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(SourceResponse.from(source, 0));
    }

    @GetMapping("/{id}")
    public SourceResponse get(@PathVariable String id,
                              @RequestParam(value = "track", defaultValue = "0") int track) {
        return SourceResponse.from(requireSource(id), track);
    }

    /** Lazily triggers preview-proxy generation for an audio track. */
    @PostMapping("/{id}/proxy")
    public SourceResponse buildProxy(@PathVariable String id,
                                     @RequestParam(value = "track", defaultValue = "0") int track) {
        requireSource(id);
        sourceService.ensureProxy(id, track);
        return SourceResponse.from(requireSource(id), track);
    }

    /** Streams a preview proxy (for the given audio track) with HTTP range support. */
    @GetMapping("/{id}/preview")
    public ResponseEntity<ResourceRegion> preview(
            @PathVariable String id,
            @RequestParam(value = "track", defaultValue = "0") int track,
            @RequestHeader HttpHeaders headers) throws IOException {
        requireSource(id);
        Source.Proxy proxy = sourceService.getProxy(id, track);
        if (proxy == null || proxy.getStatus() != SourceStatus.READY) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Preview not ready");
        }
        Resource video = new PathResource(proxy.getPath());
        long length = video.contentLength();
        List<HttpRange> ranges = headers.getRange();

        ResourceRegion region;
        HttpStatus status;
        if (ranges.isEmpty()) {
            region = new ResourceRegion(video, 0, length);
            status = HttpStatus.OK;
        } else {
            HttpRange range = ranges.get(0);
            long start = range.getRangeStart(length);
            long end = range.getRangeEnd(length);
            region = new ResourceRegion(video, start, Math.min(CHUNK, end - start + 1));
            status = HttpStatus.PARTIAL_CONTENT;
        }
        return ResponseEntity.status(status)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .contentType(MediaType.valueOf("video/mp4"))
                .body(region);
    }

    private Source requireSource(String id) {
        Source source = sourceService.get(id);
        if (source == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Source not found: " + id);
        }
        return source;
    }
}
