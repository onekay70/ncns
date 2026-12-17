package io.nocode.framework.notify;

import io.nocode.framework.audit.AuditService;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.StringUtils;
import tools.jackson.databind.ObjectMapper;

/**
 * Delivers workflow transition notifications (email to role holders and an optional JSON
 * webhook) after the transition transaction commits, and appends the delivery status to
 * {@code _sys_audit_logs} as a {@code NOTIFICATION} entry.
 *
 * <p>Delivery problems are recorded in the audit entry and never propagated, so a transition
 * that already committed always reports success to the caller.
 */
@Service
public class WorkflowNotificationService {

    private static final Logger log = LoggerFactory.getLogger(WorkflowNotificationService.class);

    static final String STATUS_SENT = "SENT";

    static final String STATUS_DELIVERED = "DELIVERED";

    static final String STATUS_SKIPPED = "SKIPPED";

    static final String STATUS_FAILED = "FAILED";

    private static final int MAX_ERROR_LENGTH = 500;

    private static final String DEFAULT_FROM = "no-reply@nocode.local";

    private final JdbcClient jdbcClient;

    private final ObjectProvider<JavaMailSender> mailSenderProvider;

    private final AuditService auditService;

    private final ObjectMapper objectMapper;

    private final String fromAddress;

    private final Duration webhookTimeout;

    private final boolean allowPrivateWebhookHosts;

    private final HttpClient webhookClient;

    public WorkflowNotificationService(
            JdbcClient jdbcClient,
            ObjectProvider<JavaMailSender> mailSenderProvider,
            AuditService auditService,
            ObjectMapper objectMapper,
            @Value("${app.notifications.from:no-reply@nocode.local}") String fromAddress,
            @Value("${app.notifications.webhook-timeout:5s}") Duration webhookTimeout,
            @Value("${app.notifications.allow-private-webhook-hosts:false}") boolean allowPrivateWebhookHosts) {
        this.jdbcClient = jdbcClient;
        this.mailSenderProvider = mailSenderProvider;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.fromAddress = StringUtils.hasText(fromAddress) ? fromAddress.trim() : DEFAULT_FROM;
        this.webhookTimeout = webhookTimeout == null || webhookTimeout.isNegative() || webhookTimeout.isZero()
                ? Duration.ofSeconds(5)
                : webhookTimeout;
        this.allowPrivateWebhookHosts = allowPrivateWebhookHosts;
        this.webhookClient = HttpClient.newBuilder()
                .connectTimeout(this.webhookTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * Runs after the transition transaction commits (or immediately when called outside a
     * transaction, such as from tests). Any failure is logged and swallowed.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onWorkflowTransitioned(WorkflowTransitionedEvent event) {
        if (event == null || !event.hasNotifications()) {
            return;
        }
        try {
            dispatch(event);
        } catch (RuntimeException ex) {
            log.warn("Workflow notification dispatch failed for {}/{} action {}: {}",
                    event.moduleName(), event.recordId(), event.action(), summarizeError(ex));
        }
    }

    /** Delivers configured channels and records one NOTIFICATION audit entry with the result. */
    public void dispatch(WorkflowTransitionedEvent event) {
        if (event == null || !event.hasNotifications()) {
            return;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("action", event.action());
        details.put("transitionLabel", event.transitionLabel());
        details.put("fromStatus", event.fromStatus());
        details.put("toStatus", event.toStatus());
        if (event.remarks() != null) {
            details.put("remarks", event.remarks());
        }
        details.put("performedBy", event.performedBy());
        Instant occurredAt = event.occurredAt() == null ? Instant.now() : event.occurredAt();
        details.put("occurredAt", occurredAt.toString());

        if (!event.notifyRoles().isEmpty()) {
            details.put("email", deliverEmail(event));
        }
        if (StringUtils.hasText(event.webhookUrl())) {
            details.put("webhook", deliverWebhook(event));
        }

        try {
            auditService.recordIndependent(
                    event.moduleName(),
                    event.recordId(),
                    AuditService.ACTION_NOTIFICATION,
                    event.performedBy(),
                    event.ipAddress(),
                    null,
                    details);
        } catch (RuntimeException ex) {
            log.warn("Could not append NOTIFICATION audit entry for {}/{}: {}",
                    event.moduleName(), event.recordId(), summarizeError(ex));
        }
    }

    private Map<String, Object> deliverEmail(WorkflowTransitionedEvent event) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("roles", event.notifyRoles());
        List<Recipient> recipients = findRecipients(event.notifyRoles());
        result.put("recipientCount", recipients.size());

        JavaMailSender sender = mailSenderProvider.getIfAvailable();
        if (sender == null) {
            result.put("status", STATUS_SKIPPED);
            result.put("reason", "SMTP is not configured (set MAIL_HOST to enable email alerts)");
            return result;
        }
        if (recipients.isEmpty()) {
            result.put("status", STATUS_SKIPPED);
            result.put("reason", "No active users with an email address hold the configured roles");
            return result;
        }
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(fromAddress);
            helper.setTo(fromAddress);
            helper.setBcc(recipients.stream().map(Recipient::email).toArray(String[]::new));
            helper.setSubject(sanitizeHeader(emailSubject(event)));
            helper.setText(emailBody(event), false);
            sender.send(message);
            result.put("status", STATUS_SENT);
        } catch (Exception ex) {
            result.put("status", STATUS_FAILED);
            result.put("error", summarizeError(ex));
        }
        return result;
    }

    private List<Recipient> findRecipients(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return List.of();
        }
        Map<String, Object> params = new LinkedHashMap<>();
        StringBuilder placeholders = new StringBuilder();
        for (int i = 0; i < roles.size(); i++) {
            if (i > 0) {
                placeholders.append(", ");
            }
            String key = "role" + i;
            placeholders.append(':').append(key);
            params.put(key, roles.get(i));
        }
        String sql = """
                SELECT DISTINCT u.username, u.email
                FROM _sys_users u
                JOIN _sys_user_roles ur ON ur.user_id = u.id
                JOIN _sys_roles r ON r.id = ur.role_id
                WHERE u.active = true
                  AND r.role_code IN (%s)
                  AND u.email IS NOT NULL
                  AND btrim(u.email) <> ''
                ORDER BY u.username
                """.formatted(placeholders);
        List<Recipient> recipients = jdbcClient.sql(sql)
                .params(params)
                .query((rs, rowNum) -> new Recipient(
                        rs.getString("username"), rs.getString("email").trim()))
                .list();
        return recipients;
    }

    private Map<String, Object> deliverWebhook(WorkflowTransitionedEvent event) {
        Map<String, Object> result = new LinkedHashMap<>();
        URI uri;
        try {
            uri = URI.create(event.webhookUrl().trim());
        } catch (IllegalArgumentException ex) {
            result.put("status", STATUS_FAILED);
            result.put("error", "Webhook URL is invalid");
            return result;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ((!"http".equals(scheme) && !"https".equals(scheme))
                || !StringUtils.hasText(uri.getHost())) {
            result.put("status", STATUS_FAILED);
            result.put("error", "Webhook URL must be an absolute http(s) URL");
            return result;
        }
        result.put("target", originOf(uri));

        if (!allowPrivateWebhookHosts && !isPublicHost(uri.getHost())) {
            result.put("status", STATUS_FAILED);
            result.put("error", "Webhook host resolves to a private, loopback or link-local address"
                    + " (set app.notifications.allow-private-webhook-hosts=true to allow internal targets)");
            return result;
        }

        String payload;
        try {
            payload = objectMapper.writeValueAsString(webhookPayload(event));
        } catch (RuntimeException ex) {
            result.put("status", STATUS_FAILED);
            result.put("error", "Could not serialize webhook payload: " + summarizeError(ex));
            return result;
        }

        try {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(webhookTimeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("User-Agent", "NoCode-Framework-Workflow-Webhook/1.0")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<Void> response = webhookClient.send(request, HttpResponse.BodyHandlers.discarding());
            int status = response.statusCode();
            result.put("httpStatus", status);
            if (status >= 200 && status < 300) {
                result.put("status", STATUS_DELIVERED);
            } else {
                result.put("status", STATUS_FAILED);
                result.put("error", "Webhook returned HTTP " + status);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            result.put("status", STATUS_FAILED);
            result.put("error", "Webhook delivery was interrupted");
        } catch (IOException | RuntimeException ex) {
            result.put("status", STATUS_FAILED);
            result.put("error", summarizeError(ex));
        }
        return result;
    }

    private Map<String, Object> webhookPayload(WorkflowTransitionedEvent event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", "workflow.transition");
        payload.put("moduleName", event.moduleName());
        payload.put("moduleLabel", event.moduleLabel());
        payload.put("recordId", event.recordId());
        payload.put("action", event.action());
        payload.put("transitionLabel", event.transitionLabel());
        payload.put("fromStatus", event.fromStatus());
        payload.put("toStatus", event.toStatus());
        payload.put("remarks", event.remarks());
        payload.put("performedBy", event.performedBy());
        payload.put("occurredAt", (event.occurredAt() == null ? Instant.now() : event.occurredAt()).toString());
        return payload;
    }

    private String emailSubject(WorkflowTransitionedEvent event) {
        String module = StringUtils.hasText(event.moduleLabel()) ? event.moduleLabel() : event.moduleName();
        return "[Workflow] " + module + " #" + event.recordId() + ": "
                + event.transitionLabel() + " (" + event.action() + ") -> " + event.toStatus();
    }

    private String emailBody(WorkflowTransitionedEvent event) {
        String module = StringUtils.hasText(event.moduleLabel())
                ? event.moduleLabel() + " (" + event.moduleName() + ")"
                : event.moduleName();
        Instant occurredAt = event.occurredAt() == null ? Instant.now() : event.occurredAt();
        StringBuilder body = new StringBuilder();
        body.append("A workflow transition was completed.\n\n");
        body.append("Module:        ").append(module).append('\n');
        body.append("Record:        #").append(event.recordId()).append('\n');
        body.append("Transition:    ").append(event.transitionLabel())
                .append(" (").append(event.action()).append(")\n");
        body.append("Status:        ").append(event.fromStatus())
                .append(" -> ").append(event.toStatus()).append('\n');
        body.append("Remarks:       ")
                .append(event.remarks() == null || event.remarks().isBlank() ? "-" : event.remarks())
                .append('\n');
        body.append("Performed by:  ").append(event.performedBy()).append('\n');
        body.append("Time:          ").append(occurredAt).append('\n');
        body.append("\nThis is an automated notification from NoCode Framework.\n");
        return body.toString();
    }

    /** True when every resolved address for the host is public (not loopback/private/local). */
    static boolean isPublicHost(String host) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                return false;
            }
            for (InetAddress address : addresses) {
                if (!isPublicAddress(address)) {
                    return false;
                }
            }
            return true;
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            int first = raw[0] & 0xff;
            int second = raw[1] & 0xff;
            if (first == 0 || first == 10 || first == 127) {
                return false;
            }
            if (first == 100 && second >= 64 && second <= 127) {
                return false; // 100.64.0.0/10 carrier-grade NAT
            }
            if (first == 169 && second == 254) {
                return false;
            }
            if (first == 172 && second >= 16 && second <= 31) {
                return false;
            }
            if (first == 192 && second == 168) {
                return false;
            }
            if (first == 198 && (second == 18 || second == 19)) {
                return false; // benchmarking range
            }
            return first < 224; // multicast and reserved ranges are not public targets
        }
        if (raw.length == 16) {
            int first = raw[0] & 0xff;
            if ((first & 0xfe) == 0xfc) {
                return false; // fc00::/7 unique local
            }
            return true;
        }
        return false;
    }

    static String originOf(URI uri) {
        StringBuilder origin = new StringBuilder();
        origin.append(uri.getScheme().toLowerCase(Locale.ROOT)).append("://");
        String host = uri.getHost();
        origin.append(host);
        if (uri.getPort() != -1) {
            origin.append(':').append(uri.getPort());
        }
        return origin.toString();
    }

    private static String sanitizeHeader(String value) {
        if (value == null) {
            return "";
        }
        String cleaned = value.replaceAll("[\\r\\n]+", " ").trim();
        return cleaned.length() <= 200 ? cleaned : cleaned.substring(0, 200);
    }

    private static String summarizeError(Throwable ex) {
        Throwable current = ex;
        String message = current.getMessage();
        int guard = 0;
        while (current.getCause() != null && current.getCause() != current && guard++ < 5) {
            current = current.getCause();
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                message = current.getMessage();
            }
        }
        String summary = current.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
        summary = summary.replaceAll("[\\r\\n]+", " ").trim();
        return summary.length() <= MAX_ERROR_LENGTH ? summary : summary.substring(0, MAX_ERROR_LENGTH);
    }

    private record Recipient(String username, String email) {}
}
