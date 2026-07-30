package com.kronos.api.dto.request;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record PasswordResetConfirmRequestDTO(
        @NotBlank(message = "Email cannot be empty")
        @Email(message = "Invalid email format")
        @Size(max = 150, message = "Email must not exceed 150 characters")
        String email,

        @NotBlank(message = "Reset code cannot be empty")
        @Pattern(regexp = "^[A-Za-z0-9]{6}$", message = "Reset code must contain exactly 6 letters or digits")
        String code,

        @NotBlank(message = "New password cannot be empty")
        @Size(min = 8, max = 72, message = "New password must be between 8 and 72 characters")
        String newPassword,

        @NotBlank(message = "Password confirmation cannot be empty")
        String confirmNewPassword
) {

    @AssertTrue(message = "Password confirmation does not match")
    public boolean isPasswordConfirmationValid() {
        return newPassword != null && newPassword.equals(confirmNewPassword);
    }
}
