package com.kavach.dto;

import lombok.Builder;
import lombok.Getter;

/** The export file (version 2). Everything about the contents is inside {@code data}. */
@Getter
@Builder
public class ExportResponse {
    private int version;
    private String kdf;
    private int iterations;
    private String salt;
    private String data;
}
