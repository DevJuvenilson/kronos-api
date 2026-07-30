package com.kronos.api.service;

import com.kronos.api.dto.request.PasswordResetConfirmRequestDTO;
import com.kronos.api.dto.request.PasswordResetRequestDTO;
import com.kronos.api.infra.email.EmailService;
import com.kronos.api.infra.exception.PasswordResetException;
import com.kronos.api.infra.security.TokenService;
import com.kronos.api.model.PasswordResetToken;
import com.kronos.api.model.User;
import com.kronos.api.repository.PasswordResetTokenRepository;
import com.kronos.api.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final Long USER_ID = 10L;
    private static final UUID USER_UUID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final String EMAIL = "user@example.com";
    private static final Instant NOW = Instant.parse("2026-07-30T12:00:00Z");
    private static final int EXPIRATION_MINUTES = 10;
    private static final int MAX_ATTEMPTS = 5;

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private AuthenticationManager authenticationManager;

    @Mock
    private TokenService tokenService;

    @Mock
    private PasswordResetTokenRepository passwordResetTokenRepository;

    @Mock
    private EmailService emailService;

    private AuthService authService;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(NOW, ZoneOffset.UTC);
        authService = new AuthService(
                userRepository,
                passwordEncoder,
                authenticationManager,
                tokenService,
                passwordResetTokenRepository,
                emailService,
                fixedClock,
                EXPIRATION_MINUTES,
                MAX_ATTEMPTS
        );
    }

    @Nested
    @DisplayName("Request password reset")
    class RequestPasswordReset {

        @Test
        @DisplayName("given existing user, when requesting reset, then stores hashed code and sends console email")
        void givenExistingUser_whenRequestPasswordReset_thenStoreHashedCodeAndSendEmail() {
            // Arrange
            User user = user();
            PasswordResetToken oldToken = activeToken("OLD123", NOW.plusSeconds(60), 1);
            PasswordResetRequestDTO request = new PasswordResetRequestDTO("  USER@EXAMPLE.COM  ");

            given(userRepository.findByEmailIgnoreCase(EMAIL)).willReturn(Optional.of(user));
            given(passwordResetTokenRepository.findByUserIdAndUsedAtIsNull(USER_ID)).willReturn(List.of(oldToken));
            given(passwordEncoder.encode(anyString())).willAnswer(invocation -> "hashed-" + invocation.getArgument(0));

            // Act
            authService.requestPasswordReset(request);

            // Assert
            assertThat(oldToken.getUsedAt()).isEqualTo(NOW);

            ArgumentCaptor<PasswordResetToken> tokenCaptor = ArgumentCaptor.forClass(PasswordResetToken.class);
            verify(passwordResetTokenRepository).save(tokenCaptor.capture());

            PasswordResetToken savedToken = tokenCaptor.getValue();
            assertThat(savedToken.getUser()).isSameAs(user);
            assertThat(savedToken.getAttempts()).isZero();
            assertThat(savedToken.getCreatedAt()).isEqualTo(NOW);
            assertThat(savedToken.getExpiresAt()).isEqualTo(NOW.plusSeconds(600));

            ArgumentCaptor<String> codeCaptor = ArgumentCaptor.forClass(String.class);
            verify(emailService).sendPasswordResetCode(
                    org.mockito.Mockito.eq(EMAIL),
                    codeCaptor.capture(),
                    org.mockito.Mockito.eq(EXPIRATION_MINUTES),
                    org.mockito.Mockito.eq(MAX_ATTEMPTS)
            );

            String generatedCode = codeCaptor.getValue();
            assertThat(generatedCode).matches("^[A-Z0-9]{6}$");
            assertThat(generatedCode).matches(".*[A-Z].*");
            assertThat(generatedCode).matches(".*\\d.*");
            assertThat(savedToken.getTokenHash()).isEqualTo("hashed-" + generatedCode);
        }

        @Test
        @DisplayName("given unknown user, when requesting reset, then returns silently")
        void givenUnknownUser_whenRequestPasswordReset_thenReturnSilently() {
            // Arrange
            PasswordResetRequestDTO request = new PasswordResetRequestDTO("missing@example.com");
            given(userRepository.findByEmailIgnoreCase("missing@example.com")).willReturn(Optional.empty());

            // Act
            authService.requestPasswordReset(request);

            // Assert
            verifyNoInteractions(passwordResetTokenRepository, emailService);
            verify(passwordEncoder, never()).encode(anyString());
        }
    }

    @Nested
    @DisplayName("Confirm password reset")
    class ConfirmPasswordReset {

        @Test
        @DisplayName("given valid code, when confirming reset, then updates password and consumes token")
        void givenValidCode_whenConfirmPasswordReset_thenUpdatePasswordAndConsumeToken() {
            // Arrange
            User user = user();
            PasswordResetToken token = activeToken("hashed-ABC123", NOW.plusSeconds(600), 0);
            PasswordResetConfirmRequestDTO request = new PasswordResetConfirmRequestDTO(
                    "USER@EXAMPLE.COM",
                    "abc123",
                    "NewPassword123!",
                    "NewPassword123!"
            );

            given(userRepository.findByEmailIgnoreCase(EMAIL)).willReturn(Optional.of(user));
            given(passwordResetTokenRepository.findFirstByUserIdAndUsedAtIsNullOrderByCreatedAtDesc(USER_ID))
                    .willReturn(Optional.of(token));
            given(passwordEncoder.matches("ABC123", "hashed-ABC123")).willReturn(true);
            given(passwordEncoder.matches("NewPassword123!", "encoded-old-password")).willReturn(false);
            given(passwordEncoder.encode("NewPassword123!")).willReturn("encoded-new-password");
            given(passwordResetTokenRepository.findByUserIdAndUsedAtIsNull(USER_ID)).willReturn(List.of(token));

            // Act
            authService.confirmPasswordReset(request);

            // Assert
            assertThat(user.getPassword()).isEqualTo("encoded-new-password");
            assertThat(token.getUsedAt()).isEqualTo(NOW);
            assertThat(token.getAttempts()).isZero();
        }

        @Test
        @DisplayName("given invalid last attempt, when confirming reset, then increments attempts and consumes token")
        void givenInvalidLastAttempt_whenConfirmPasswordReset_thenIncrementAttemptsAndConsumeToken() {
            // Arrange
            User user = user();
            PasswordResetToken token = activeToken("hashed-ABC123", NOW.plusSeconds(600), 4);
            PasswordResetConfirmRequestDTO request = new PasswordResetConfirmRequestDTO(
                    EMAIL,
                    "ZZ9999",
                    "NewPassword123!",
                    "NewPassword123!"
            );

            given(userRepository.findByEmailIgnoreCase(EMAIL)).willReturn(Optional.of(user));
            given(passwordResetTokenRepository.findFirstByUserIdAndUsedAtIsNullOrderByCreatedAtDesc(USER_ID))
                    .willReturn(Optional.of(token));
            given(passwordEncoder.matches("ZZ9999", "hashed-ABC123")).willReturn(false);

            // Act & Assert
            assertThatThrownBy(() -> authService.confirmPasswordReset(request))
                    .isInstanceOf(PasswordResetException.class)
                    .hasMessage("Invalid or expired password reset code");

            assertThat(token.getAttempts()).isEqualTo(MAX_ATTEMPTS);
            assertThat(token.getUsedAt()).isEqualTo(NOW);
            assertThat(user.getPassword()).isEqualTo("encoded-old-password");
            verify(passwordEncoder, never()).encode(anyString());
        }

        @Test
        @DisplayName("given expired code, when confirming reset, then consumes token and denies reset")
        void givenExpiredCode_whenConfirmPasswordReset_thenConsumeTokenAndDenyReset() {
            // Arrange
            User user = user();
            PasswordResetToken token = activeToken("hashed-ABC123", NOW.minusSeconds(1), 0);
            PasswordResetConfirmRequestDTO request = new PasswordResetConfirmRequestDTO(
                    EMAIL,
                    "ABC123",
                    "NewPassword123!",
                    "NewPassword123!"
            );

            given(userRepository.findByEmailIgnoreCase(EMAIL)).willReturn(Optional.of(user));
            given(passwordResetTokenRepository.findFirstByUserIdAndUsedAtIsNullOrderByCreatedAtDesc(USER_ID))
                    .willReturn(Optional.of(token));

            // Act & Assert
            assertThatThrownBy(() -> authService.confirmPasswordReset(request))
                    .isInstanceOf(PasswordResetException.class)
                    .hasMessage("Invalid or expired password reset code");

            assertThat(token.getUsedAt()).isEqualTo(NOW);
            assertThat(user.getPassword()).isEqualTo("encoded-old-password");
            verify(passwordEncoder, never()).matches(anyString(), anyString());
            verify(passwordEncoder, never()).encode(anyString());
        }
    }

    private static User user() {
        User user = new User();
        user.setId(USER_ID);
        user.setUuid(USER_UUID);
        user.setName("Kronos User");
        user.setEmail(EMAIL);
        user.setUsername("kronosuser");
        user.setPassword("encoded-old-password");
        return user;
    }

    private static PasswordResetToken activeToken(String tokenHash, Instant expiresAt, int attempts) {
        PasswordResetToken token = new PasswordResetToken();
        token.setId(99L);
        token.setUser(user());
        token.setTokenHash(tokenHash);
        token.setExpiresAt(expiresAt);
        token.setAttempts(attempts);
        token.setCreatedAt(NOW.minusSeconds(60));
        return token;
    }
}
