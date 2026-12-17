package io.nocode.framework.security;

import io.nocode.framework.queue.VirtualQueueFilter;
import io.nocode.framework.queue.VirtualQueueService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Stateless JWT security.
 *
 * <ul>
 *   <li>Public: static workspace assets, {@code /api/auth/login}, Spring Boot Admin and
 *       actuator endpoints (the admin UI is kept reachable as before).</li>
 *   <li>Any signed-in user: {@code /api/auth/me}, {@code /api/system/**}, module metadata
 *       reads ({@code GET /api/sys/modules/**}), dashboard statistics
 *       ({@code GET /api/sys/dashboard-stats}, scoped per user), audit history reads
 *       ({@code GET /api/sys/audit-logs}) and {@code /api/data/**} (further filtered per
 *       module inside {@code UniversalDataController}).</li>
 *   <li>{@code SUPER_ADMIN}: every other method under {@code /api/sys/**}, including
 *       module create/update and AI generation.</li>
 * </ul>
 *
 * <p>When the optional Virtual Waiting Room is enabled ({@code app.queue.enabled=true}),
 * {@link VirtualQueueFilter} runs before the JWT filter: un-admitted browser visitors are
 * redirected to {@code /queue.html} and un-admitted API calls get {@code 429} with a JSON
 * queue payload. The waiting room page, its script, {@code /api/queue/**}, the vendored
 * assets, actuator and the Spring Boot Admin console are always bypassed. The queue is off
 * by default, so these routes simply behave like the rest of the public assets.
 *
 * <p>Every response also gets a Content-Security-Policy limited to same-origin assets,
 * {@code X-Frame-Options: DENY} and {@code X-Content-Type-Options: nosniff}. The policy
 * allows inline style attributes because Bootstrap modals, tabs and Popper position
 * elements with the {@code style} attribute; scripts remain strictly same-origin with no
 * {@code unsafe-inline} or {@code unsafe-eval} and no CDN origins.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class SecurityConfig {

    /** CSP compatible with the vendored Bootstrap 5.3.9 and jQuery 4.1.0 static assets. */
    public static final String CONTENT_SECURITY_POLICY = "default-src 'self'; "
            + "script-src 'self'; "
            + "style-src 'self' 'unsafe-inline'; "
            + "img-src 'self' data: blob:; "
            + "font-src 'self'; "
            + "connect-src 'self'; "
            + "object-src 'none'; "
            + "base-uri 'self'; "
            + "form-action 'self'; "
            + "frame-ancestors 'none'";

    @Bean
    public SecurityFilterChain apiSecurityFilterChain(
            HttpSecurity http,
            JwtAuthenticationFilter jwtAuthenticationFilter,
            VirtualQueueService virtualQueueService,
            ObjectMapper objectMapper,
            SecurityErrorWriter errorWriter) throws Exception {
        http
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                        .frameOptions(frame -> frame.deny())
                        .contentTypeOptions(Customizer.withDefaults()))
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/",
                                "/index.html",
                                "/queue.html",
                                "/favicon.svg",
                                "/app.js",
                                "/js/**",
                                "/css/**",
                                "/vendor/**",
                                "/error").permitAll()
                        // Waiting room status polling stays public (the queue filter bypasses it too).
                        .requestMatchers("/api/queue/status").permitAll()
                        // Keep the existing Spring Boot Admin UI and actuator reachable.
                        .requestMatchers("/admin", "/admin/**", "/actuator/**", "/instances", "/instances/**").permitAll()
                        .requestMatchers("/api/auth/login").permitAll()
                        .requestMatchers("/api/auth/me").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/sys/modules", "/api/sys/modules/**").authenticated()
                        // Audit history is readable by signed-in users for modules they can READ;
                        // AuditLogController enforces that per-module grant (SUPER_ADMIN sees all).
                        .requestMatchers(HttpMethod.GET, "/api/sys/audit-logs").authenticated()
                        // Dashboard figures for signed-in users, scoped in DashboardService to
                        // the modules each user can READ (SUPER_ADMIN sees every module).
                        .requestMatchers(HttpMethod.GET, "/api/sys/dashboard-stats").authenticated()
                        .requestMatchers("/api/sys/**").hasRole("SUPER_ADMIN")
                        .requestMatchers("/api/data/**", "/api/files/**").authenticated()
                        .requestMatchers("/api/system/**").authenticated()
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> errorWriter.write(
                                response,
                                HttpStatus.UNAUTHORIZED,
                                "Unauthorized",
                                "Authentication is required. Send a valid Bearer token.",
                                request.getRequestURI()))
                        .accessDeniedHandler((request, response, accessDeniedException) -> errorWriter.write(
                                response,
                                HttpStatus.FORBIDDEN,
                                "Forbidden",
                                "You do not have permission to perform this action.",
                                request.getRequestURI())))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                // The waiting room runs first: un-admitted API calls are answered 429 before
                // a JWT is even inspected, and un-admitted navigations go to /queue.html.
                .addFilterBefore(new VirtualQueueFilter(virtualQueueService, objectMapper),
                        JwtAuthenticationFilter.class);
        return http.build();
    }
}
