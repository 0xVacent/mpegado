package com.mpegado.model;

/** Preview-proxy generation state for an uploaded source file. */
public enum SourceStatus {
    /** Uploaded and probed, but no preview proxy requested yet. */
    NONE,
    PREPARING,
    READY,
    FAILED
}
