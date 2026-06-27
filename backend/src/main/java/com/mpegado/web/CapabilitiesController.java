package com.mpegado.web;

import com.mpegado.service.CodecService;
import com.mpegado.web.dto.CapabilitiesResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/capabilities")
public class CapabilitiesController {

    private final CodecService codecService;

    public CapabilitiesController(CodecService codecService) {
        this.codecService = codecService;
    }

    @GetMapping
    public CapabilitiesResponse get() {
        return codecService.capabilities();
    }
}
