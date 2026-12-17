package io.nocode.framework.queue;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public waiting-room status endpoint ({@code GET /api/queue/status}).
 *
 * <p>Always reachable without a JWT and never itself gated (bypassed by
 * {@link VirtualQueueFilter}). Each poll registers the caller in the FIFO queue when needed,
 * (re)issues the {@code NCNS_Q_TOKEN} cookie and advertises {@code admitted: true} as soon as
 * a seat is free. While the queue is disabled it simply reports {@code enabled: false}.
 */
@RestController
public class QueueController {

    private final VirtualQueueService queueService;

    public QueueController(VirtualQueueService queueService) {
        this.queueService = queueService;
    }

    @GetMapping("/api/queue/status")
    public ResponseEntity<QueueStatus> status(HttpServletRequest request, HttpServletResponse response) {
        QueueDecision decision = queueService.evaluate(QueueCookie.read(request));
        if (decision.setCookie() && decision.token() != null) {
            QueueCookie.write(response, decision.token(), queueService.getSessionTimeout());
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(decision.status());
    }
}
