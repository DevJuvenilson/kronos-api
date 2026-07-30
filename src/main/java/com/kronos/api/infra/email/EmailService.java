package com.kronos.api.infra.email;

public interface EmailService {

    void sendPasswordResetCode(String recipientEmail, String code, int expirationMinutes, int maxAttempts);
}
