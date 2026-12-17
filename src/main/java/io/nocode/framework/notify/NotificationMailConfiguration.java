package io.nocode.framework.notify;

import java.util.Properties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.util.StringUtils;

/**
 * Creates the optional {@link JavaMailSender} only when an SMTP host is configured.
 *
 * <p>Spring Boot's own mail auto-configuration activates whenever the {@code spring.mail.host}
 * property exists, even when its value is blank. Leaving that key out of
 * {@code application.properties} and gating this bean on a non-blank {@code MAIL_HOST} (or
 * {@code spring.mail.host}) keeps the mail starter truly dormant by default.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationMailProperties.class)
public class NotificationMailConfiguration {

    @Bean
    @ConditionalOnMissingBean(JavaMailSender.class)
    @Conditional(MailHostConfiguredCondition.class)
    public JavaMailSender workflowMailSender(NotificationMailProperties properties, Environment environment) {
        String host = resolveHost(properties, environment);
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(host);
        if (properties.getPort() != null) {
            sender.setPort(properties.getPort());
        }
        if (StringUtils.hasText(properties.getUsername())) {
            sender.setUsername(properties.getUsername());
        }
        if (StringUtils.hasText(properties.getPassword())) {
            sender.setPassword(properties.getPassword());
        }
        if (StringUtils.hasText(properties.getProtocol())) {
            sender.setProtocol(properties.getProtocol());
        }
        if (StringUtils.hasText(properties.getDefaultEncoding())) {
            sender.setDefaultEncoding(properties.getDefaultEncoding());
        }
        if (!properties.getProperties().isEmpty()) {
            Properties javaMailProperties = new Properties();
            javaMailProperties.putAll(properties.getProperties());
            sender.setJavaMailProperties(javaMailProperties);
        }
        return sender;
    }

    static String resolveHost(NotificationMailProperties properties, Environment environment) {
        String fromBootProperty = environment.getProperty("spring.mail.host");
        if (StringUtils.hasText(fromBootProperty)) {
            return fromBootProperty.trim();
        }
        String fromEnv = environment.getProperty("MAIL_HOST");
        if (StringUtils.hasText(fromEnv)) {
            return fromEnv.trim();
        }
        return properties.getHost() == null ? null : properties.getHost().trim();
    }

    static class MailHostConfiguredCondition implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Environment environment = context.getEnvironment();
            return StringUtils.hasText(environment.getProperty("spring.mail.host"))
                    || StringUtils.hasText(environment.getProperty("MAIL_HOST"));
        }
    }
}
