package com.mpegado.model;

/**
 * Compression level, mapped to a per-codec quality value (CRF / QP).
 * Higher = more compression = smaller file, lower quality.
 */
public enum Compression {
    LOSSLESS(0),
    LOW(18),
    MEDIUM(23),
    HIGH(28),
    ULTRA(34);

    /** Reference CRF/QP value (H.264 scale); reused as QP for hardware encoders. */
    private final int quality;

    Compression(int quality) {
        this.quality = quality;
    }

    public int quality() {
        return quality;
    }
}
