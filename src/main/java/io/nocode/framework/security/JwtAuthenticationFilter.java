package io.nocode.framework.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Reads {@code Authorization: Bearer <jwt>} on every request, validates the token, then
 * reloads the active user, roles and module permissions from PostgreSQL before populating
 * the security context. Invalid or expired tokens get a JSON 401; missing tokens continue
 * unauthenticated so public routes still work and protected routes get the entry point.
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;

    private final AuthService authService;

    private final SecurityErrorWriter errorWriter;

    public JwtAuthenticationFilter(
            JwtService jwtService, AuthService authService, SecurityErrorWriter errorWriter) {
        this.jwtService = jwtService;
        this.authService = authService;
        this.errorWriter = errorWriter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return "/api/auth/login".equals(request.getServletPath());
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }
        if (!header.startsWith(BEARER_PREFIX)) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED, "Unauthorized",
                    "Authorization header must use the Bearer scheme.", request.getRequestURI());
            return;
        }
        String token = header.substring(BEARER_PREFIX.length()).trim();
        if (token.isEmpty()) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED, "Unauthorized",
                    "Bearer token is missing.", request.getRequestURI());
            return;
        }

        try {
            String username = jwtService.parseUsername(token);
            Optional<AuthenticatedUser> account = authService.findActiveByUsername(username);
            if (account.isEmpty()) {
                errorWriter.write(response, HttpStatus.UNAUTHORIZED, "Unauthorized",
                        "The user for this token is inactive or no longer exists.", request.getRequestURI());
                return;
            }
            AuthenticatedUser user = account.get();
            List<SimpleGrantedAuthority> authorities = user.roles().stream()
                    .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                    .toList();
            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(user, null, authorities);
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);
        } catch (JwtAuthenticationException ex) {
            SecurityContextHolder.clearContext();
            errorWriter.write(response, HttpStatus.UNAUTHORIZED, "Unauthorized",
                    ex.getMessage(), request.getRequestURI());
            return;
        }

        filterChain.doFilter(request, response);
    }
}
