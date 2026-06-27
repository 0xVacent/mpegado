package com.mpegado.model;

/** How to handle the source's audio tracks. */
public enum AudioMode {
    /** Keep all audio tracks. */
    ALL,
    /** Keep only the selected track indices. */
    SELECT,
    /** Mix the selected tracks down into a single track. */
    MERGE
}
