package io.nocode.framework.notify;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds standard {@code spring.mail.*} properties for the optional SMTP sender.
 *
 * <p>{@code spring.mail.host} is intentionally not set in {@code application.properties}: the
 * sender bean is only created when a non-blank host is supplied through {@code MAIL_HOST} or
 * {@code spring.mail.host}. A blank host therefore leaves no mail bean (and no mail health
 * indicator) at all, and workflow email delivery is recorded as skipped.
 */
@ConfigurationProperties(prefix = "spring.mail")
public class NotificationMailProperties {

    private String host;

    private Integer port;

    private String username;

    private String password;

    private String protocol = "smtp";

    private String defaultEncoding = "UTF-8";

    private Map<String, String> properties = new LinkedHashMap<>();

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public Integer getPort() {
        return port;
    }

    public void setPort(Integer port) {
        this.port = port;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getProtocol() {
        return protocol;
    }

    public void setProtocol(String protocol) {
        this.protocol = protocol;
    }

    public String getDefaultEncoding() {
        return defaultEncoding;
    }

    public void setDefaultEncoding(String defaultEncoding) {
        this.defaultEncoding = defaultEncoding;
    }

    public Map<String, String> getProperties() {
        return properties;
    }

    public void setProperties(Map<String, String> properties) {
        this.properties = properties == null ? new LinkedHashMap<>() : properties;
    }
}
