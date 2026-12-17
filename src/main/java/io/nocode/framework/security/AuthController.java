package io.nocode.framework.security;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authentication API.
 *
 * <ul>
 *   <li>{@code POST /api/auth/login} verifies credentials and returns a signed JWT plus the
 *       user profile and allowed module permissions (public). Repeated failures for the same
 *       client IP and username are throttled in memory by {@link LoginRateLimiter}.</li>
 *   <li>{@code GET /api/auth/me} returns the profile and permissions for the bearer token.</li>
 * </ul>
 */
@RestController
@RequestMapping(path = "/api/auth", produces = MediaType.APPLICATION_JSON_VALUE)
public class AuthController {

    private final AuthService authService;

    private final LoginRateLimiter loginRateLimiter;

    private final boolean trustForwardedFor;

    public AuthController(
            AuthService authService,
            LoginRateLimiter loginRateLimiter,
            @Value("${app.security.login.trust-forwarded-for:false}") boolean trustForwardedFor) {
        this.authService = authService;
        this.loginRateLimiter = loginRateLimiter;
        this.trustForwardedFor = trustForwardedFor;
    }

    @PostMapping(path = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AuthService.LoginResponse login(
            HttpServletRequest httpRequest,
            @RequestBody(required = false) LoginRequest request) {
        String clientIp = resolveClientIp(httpRequest);
        String username = request == null ? null : request.username();
        loginRateLimiter.checkAllowed(clientIp, username);
        if (request == null) {
            loginRateLimiter.recordFailure(clientIp, username);
            throw new InvalidCredentialsException();
        }
        try {
            AuthService.LoginResponse response = authService.login(request.username(), request.password());
            loginRateLimiter.reset(clientIp, request.username());
            return response;
        } catch (InvalidCredentialsException ex) {
            loginRateLimiter.recordFailure(clientIp, username);
            throw ex;
        }
    }

    @GetMapping("/me")
    public AuthenticatedUser me(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user)) {
            throw new InvalidCredentialsException();
        }
        return authService.findActiveById(user.id())
                .orElseThrow(InvalidCredentialsException::new);
    }

    @ExceptionHandler(InvalidCredentialsException.class)
    public ResponseEntity<ProblemDetail> handleInvalidCredentials(
            InvalidCredentialsException ex,
            HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.getMessage());
        problem.setTitle("Invalid credentials");
        problem.setInstance(URI.create(request.getRequestURI()));
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(problem);
    }

    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<ProblemDetail> handleTooManyRequests(
            TooManyRequestsException ex,
            HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
        problem.setTitle("Too many login attempts");
        problem.setInstance(URI.create(request.getRequestURI()));
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(ex.getRetryAfterSeconds()))
                .body(problem);
    }

    private String resolveClientIp(HttpServletRequest request) {
        if (trustForwardedFor) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String first = forwarded.split(",", 2)[0].trim();
                if (!first.isEmpty()) {
                    return first;
                }
            }
        }
        String remote = request.getRemoteAddr();
        return remote == null || remote.isBlank() ? "unknown" : remote;
    }

    public record LoginRequest(String username, String password) {}
}
