package io.nocode.framework.dashboard;

import io.nocode.framework.dashboard.DashboardService.DashboardStats;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dashboard home API: {@code GET /api/sys/dashboard-stats}.
 *
 * <p>Readable by any signed-in user (see {@code SecurityConfig}); the result is scoped inside
 * {@link DashboardService} to the modules the caller can READ.
 */
@RestController
@RequestMapping(path = "/api/sys/dashboard-stats", produces = MediaType.APPLICATION_JSON_VALUE)
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping
    public DashboardStats dashboardStats() {
        return dashboardService.stats();
    }
}
