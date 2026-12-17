package io.nocode.framework.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.URI;
import org.junit.jupiter.api.Test;

class WorkflowNotificationServiceTest {

    @Test
    void privateLoopbackAndReservedAddressesAreNotPublicWebhookTargets() throws Exception {
        for (String blocked : new String[] {
                "127.0.0.1", "10.1.2.3", "172.16.5.4", "172.31.255.254", "192.168.0.10",
                "169.254.169.254", "100.64.0.1", "0.0.0.0", "198.18.0.1", "224.0.0.1",
                "::1", "fd00::1", "fe80::1", "::"}) {
            assertThat(WorkflowNotificationService.isPublicAddress(InetAddress.getByName(blocked)))
                    .as(blocked)
                    .isFalse();
        }
        for (String allowed : new String[] {"8.8.8.8", "1.1.1.1", "172.32.0.1", "100.128.0.1", "2606:4700:4700::1111"}) {
            assertThat(WorkflowNotificationService.isPublicAddress(InetAddress.getByName(allowed)))
                    .as(allowed)
                    .isTrue();
        }
        assertThat(WorkflowNotificationService.isPublicHost("127.0.0.1")).isFalse();
        assertThat(WorkflowNotificationService.isPublicHost("localhost")).isFalse();
        assertThat(WorkflowNotificationService.isPublicHost("8.8.8.8")).isTrue();
    }

    @Test
    void webhookOriginExcludesPathAndQuerySecrets() {
        assertThat(WorkflowNotificationService.originOf(
                URI.create("https://hooks.example.test:8443/services/T1/B2/secret?token=abc")))
                .isEqualTo("https://hooks.example.test:8443");
        assertThat(WorkflowNotificationService.originOf(URI.create("http://127.0.0.1:9000/hook")))
                .isEqualTo("http://127.0.0.1:9000");
    }
}
