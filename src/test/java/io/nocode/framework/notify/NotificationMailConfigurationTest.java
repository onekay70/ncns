package io.nocode.framework.notify;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class NotificationMailConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(NotificationMailConfiguration.class);

    @Test
    void noMailSenderBeanExistsWhenHostIsMissingOrBlank() {
        runner.run(context -> {
            assertThat(context.getStartupFailure()).isNull();
            assertThat(context.getBeansOfType(JavaMailSender.class)).isEmpty();
        });
        runner.withPropertyValues("spring.mail.host=   ").run(context -> {
            assertThat(context.getStartupFailure()).isNull();
            assertThat(context.getBeansOfType(JavaMailSender.class)).isEmpty();
        });
    }

    @Test
    void createsMailSenderWhenHostIsConfigured() {
        runner.withPropertyValues(
                        "spring.mail.host=smtp.example.test",
                        "spring.mail.port=2525",
                        "spring.mail.username=mailer",
                        "spring.mail.password=secret",
                        "spring.mail.properties.mail.smtp.auth=true",
                        "spring.mail.properties.mail.smtp.connectiontimeout=1500")
                .run(context -> {
                    assertThat(context.getStartupFailure()).isNull();
                    JavaMailSender sender = context.getBean(JavaMailSender.class);
                    assertThat(sender).isInstanceOf(JavaMailSenderImpl.class);
                    JavaMailSenderImpl impl = (JavaMailSenderImpl) sender;
                    assertThat(impl.getHost()).isEqualTo("smtp.example.test");
                    assertThat(impl.getPort()).isEqualTo(2525);
                    assertThat(impl.getUsername()).isEqualTo("mailer");
                    assertThat(impl.getPassword()).isEqualTo("secret");
                    assertThat(impl.getJavaMailProperties().getProperty("mail.smtp.auth")).isEqualTo("true");
                    assertThat(impl.getJavaMailProperties().getProperty("mail.smtp.connectiontimeout"))
                            .isEqualTo("1500");
                });
    }
}
