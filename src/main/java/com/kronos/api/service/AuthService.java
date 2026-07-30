package com.kronos.api.service;

import com.kronos.api.dto.request.PasswordResetConfirmRequestDTO;
import com.kronos.api.dto.request.PasswordResetRequestDTO;
import com.kronos.api.dto.request.UserLoginRequestDTO;
import com.kronos.api.dto.request.UserRegisterRequestDTO;
import com.kronos.api.dto.response.LoginResponseDTO;
import com.kronos.api.dto.response.UserResponseDTO;
import com.kronos.api.infra.email.EmailService;
import com.kronos.api.infra.exception.PasswordResetException;
import com.kronos.api.infra.security.TokenService;
import com.kronos.api.model.PasswordResetToken;
import com.kronos.api.model.User;
import com.kronos.api.repository.PasswordResetTokenRepository;
import com.kronos.api.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

@Service
public class AuthService {

    private static final int RESET_CODE_LENGTH = 6;
    private static final char[] RESET_CODE_LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray();
    private static final char[] RESET_CODE_DIGITS = "0123456789".toCharArray();
    private static final char[] RESET_CODE_CHARACTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toCharArray();
    private static final String INVALID_PASSWORD_RESET_CODE_MESSAGE = "Invalid or expired password reset code";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final TokenService tokenService;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final EmailService emailService;
    private final Clock clock;
    private final SecureRandom secureRandom;
    private final int passwordResetExpirationMinutes;
    private final int passwordResetMaxAttempts;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            AuthenticationManager authenticationManager,
            TokenService tokenService,
            PasswordResetTokenRepository passwordResetTokenRepository,
            EmailService emailService,
            Clock clock,
            @Value("${api.security.password-reset.expiration-minutes:10}") int passwordResetExpirationMinutes,
            @Value("${api.security.password-reset.max-attempts:5}") int passwordResetMaxAttempts
    ) {
        validatePasswordResetConfig(passwordResetExpirationMinutes, passwordResetMaxAttempts);
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.tokenService = tokenService;
        this.passwordResetTokenRepository = passwordResetTokenRepository;
        this.emailService = emailService;
        this.clock = clock;
        this.secureRandom = new SecureRandom();
        this.passwordResetExpirationMinutes = passwordResetExpirationMinutes;
        this.passwordResetMaxAttempts = passwordResetMaxAttempts;
    }

    @Transactional
    public UserResponseDTO register(UserRegisterRequestDTO request) {
        String email = normalizeEmail(request.email());
        String username = normalizeUsername(request.username());

        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new DataIntegrityViolationException("Email already in use");
        }

        if (userRepository.existsByUsernameIgnoreCase(username)) {
            throw new DataIntegrityViolationException("Username already in use");
        }

        User user = new User();
        user.setName(request.name().trim());
        user.setEmail(email);
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(request.password()));

        return toUserResponse(userRepository.save(user));
    }

    @Transactional(readOnly = true)
    public LoginResponseDTO login(UserLoginRequestDTO request) {
        String loginIdentifier = resolveLoginIdentifier(request);

        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(loginIdentifier, request.password())
        );

        User user = findByLoginIdentifier(loginIdentifier)
                .orElseThrow(() -> new BadCredentialsException("Invalid email or password"));

        String token = tokenService.generateToken(user);

        return new LoginResponseDTO(token, "Bearer", toUserResponse(user));
    }

    @Transactional
    public void requestPasswordReset(PasswordResetRequestDTO request) {
        String email = normalizeEmail(request.email());

        userRepository.findByEmailIgnoreCase(email).ifPresent(user -> {
            Instant now = Instant.now(clock);
            invalidateActivePasswordResetTokens(user, now);

            String code = generatePasswordResetCode();
            PasswordResetToken token = new PasswordResetToken();
            token.setUser(user);
            token.setTokenHash(passwordEncoder.encode(code));
            token.setExpiresAt(now.plus(passwordResetExpirationMinutes, ChronoUnit.MINUTES));
            token.setAttempts(0);
            token.setCreatedAt(now);

            passwordResetTokenRepository.save(token);
            emailService.sendPasswordResetCode(
                    user.getEmail(),
                    code,
                    passwordResetExpirationMinutes,
                    passwordResetMaxAttempts
            );
        });
    }

    @Transactional
    public void confirmPasswordReset(PasswordResetConfirmRequestDTO request) {
        String email = normalizeEmail(request.email());
        String code = normalizePasswordResetCode(request.code());
        Instant now = Instant.now(clock);

        User user = userRepository.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new PasswordResetException(INVALID_PASSWORD_RESET_CODE_MESSAGE));

        PasswordResetToken token = passwordResetTokenRepository
                .findFirstByUserIdAndUsedAtIsNullOrderByCreatedAtDesc(user.getId())
                .orElseThrow(() -> new PasswordResetException(INVALID_PASSWORD_RESET_CODE_MESSAGE));

        ensurePasswordResetTokenCanBeUsed(token, now);

        if (!passwordEncoder.matches(code, token.getTokenHash())) {
            token.incrementAttempts();
            if (token.getAttempts() >= passwordResetMaxAttempts) {
                token.markUsed(now);
            }
            throw new PasswordResetException(INVALID_PASSWORD_RESET_CODE_MESSAGE);
        }

        if (passwordEncoder.matches(request.newPassword(), user.getPassword())) {
            throw new PasswordResetException("New password must be different from current password");
        }

        user.setPassword(passwordEncoder.encode(request.newPassword()));
        token.markUsed(now);
        invalidateOtherActivePasswordResetTokens(user, token, now);
    }

    private UserResponseDTO toUserResponse(User user) {
        return new UserResponseDTO(user.getUuid(), user.getName(), user.getEmail(), user.getUsername());
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeUsername(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizePasswordResetCode(String code) {
        return code.trim().toUpperCase(Locale.ROOT);
    }

    private String resolveLoginIdentifier(UserLoginRequestDTO request) {
        if (hasText(request.email())) {
            return normalizeEmail(request.email());
        }

        return normalizeUsername(request.username());
    }

    private Optional<User> findByLoginIdentifier(String loginIdentifier) {
        if (loginIdentifier.contains("@")) {
            return userRepository.findByEmailIgnoreCase(loginIdentifier);
        }

        return userRepository.findByUsernameIgnoreCase(loginIdentifier);
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private void ensurePasswordResetTokenCanBeUsed(PasswordResetToken token, Instant now) {
        if (token.isUsed() || token.isExpired(now) || token.getAttempts() >= passwordResetMaxAttempts) {
            token.markUsed(now);
            throw new PasswordResetException(INVALID_PASSWORD_RESET_CODE_MESSAGE);
        }
    }

    private void invalidateActivePasswordResetTokens(User user, Instant now) {
        passwordResetTokenRepository.findByUserIdAndUsedAtIsNull(user.getId())
                .forEach(token -> token.markUsed(now));
    }

    private void invalidateOtherActivePasswordResetTokens(User user, PasswordResetToken usedToken, Instant now) {
        passwordResetTokenRepository.findByUserIdAndUsedAtIsNull(user.getId()).stream()
                .filter(token -> !isSamePasswordResetToken(token, usedToken))
                .forEach(token -> token.markUsed(now));
    }

    private boolean isSamePasswordResetToken(PasswordResetToken first, PasswordResetToken second) {
        if (first == second) {
            return true;
        }

        return first.getId() != null
                && second.getId() != null
                && Objects.equals(first.getId(), second.getId());
    }

    private String generatePasswordResetCode() {
        char[] code = new char[RESET_CODE_LENGTH];
        code[0] = randomCharacterFrom(RESET_CODE_LETTERS);
        code[1] = randomCharacterFrom(RESET_CODE_DIGITS);

        for (int i = 2; i < RESET_CODE_LENGTH; i++) {
            code[i] = randomCharacterFrom(RESET_CODE_CHARACTERS);
        }

        shuffle(code);

        return new String(code);
    }

    private char randomCharacterFrom(char[] characters) {
        return characters[secureRandom.nextInt(characters.length)];
    }

    private void shuffle(char[] value) {
        for (int i = value.length - 1; i > 0; i--) {
            int swapIndex = secureRandom.nextInt(i + 1);
            char current = value[i];
            value[i] = value[swapIndex];
            value[swapIndex] = current;
        }
    }

    private void validatePasswordResetConfig(int expirationMinutes, int maxAttempts) {
        if (expirationMinutes <= 0) {
            throw new IllegalArgumentException("Password reset expiration must be greater than zero");
        }

        if (maxAttempts <= 0) {
            throw new IllegalArgumentException("Password reset max attempts must be greater than zero");
        }
    }
}
