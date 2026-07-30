package com.kronos.api.infra.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ConsoleEmailService implements EmailService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ConsoleEmailService.class);

    @Override
    public void sendPasswordResetCode(String recipientEmail, String code, int expirationMinutes, int maxAttempts) {
        LOGGER.info(
                "Password reset code for {}: {}. Expires in {} minutes. Attempts available: {}.",
                recipientEmail,
                code,
                expirationMinutes,
                maxAttempts
        );
    }
}
