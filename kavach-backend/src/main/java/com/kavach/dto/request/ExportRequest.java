package com.kavach.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * The password is a char[] so the service can zero it. No toString on purpose: the password
 * and the code must never end up in a log line.
 */
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class ExportRequest {

    @NotNull(message = "Export password is required")
    // Strength is checked in VaultExportService, whose message reaches the user.
    private char[] password;

    @NotBlank(message = "OTP is required")
    private String otp;
}
