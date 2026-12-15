package org.example.app.web;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Start the backend: run this class (or mvn spring-boot:run).
 * Component scanning covers org.example.app.web only, the engine classes are not Spring beans.
 */
@SpringBootApplication
public class EConsentApplication {

    public static void main(String[] args) {
        SpringApplication.run(EConsentApplication.class, args);
    }
}
