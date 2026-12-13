package com.kavach.dto.request;

import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * An export file plus, for version 2, the password it was made with. The password is a char[]
 * so the service can zero it. No toString on purpose: it must never end up in a log line.
 */
@Getter
@NoArgsConstructor
public class ImportRequest {
    private int version;
    private String kdf;
    private Integer iterations;
    private String salt;
    private String data;
    private char[] password;
}
