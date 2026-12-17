package io.nocode.framework;

import de.codecentric.boot.admin.server.config.EnableAdminServer;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@EnableAdminServer
public class NoCodeFrameworkApplication {

    public static void main(String[] args) {
        SpringApplication.run(NoCodeFrameworkApplication.class, args);
    }
}
