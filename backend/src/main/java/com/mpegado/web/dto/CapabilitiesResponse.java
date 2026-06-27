package com.mpegado.web.dto;

import java.util.List;

/** Server-reported conversion capabilities, used to populate the UI dropdowns. */
public record CapabilitiesResponse(
        List<FormatOption> formats,
        List<CodecOption> videoCodecs,
        List<CodecOption> audioCodecs
) {
    public record FormatOption(String value, String label) {}

    /** {@code hardware} flags GPU-accelerated encoders (e.g. AMD AMF). */
    public record CodecOption(String value, String label, boolean hardware) {}
}
