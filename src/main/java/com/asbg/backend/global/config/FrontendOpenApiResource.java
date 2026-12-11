package com.asbg.backend.global.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

@RestController
@Profile("prod & !queue")
@ConditionalOnProperty(name = "springdoc.swagger-ui.enabled", havingValue = "true")
public class FrontendOpenApiResource {
    public static final String PATH = "/openapi/frontend.json";

    @GetMapping(value = PATH, produces = APPLICATION_JSON_VALUE)
    public Resource frontendOpenApi() {
        return new ClassPathResource("openapi/frontend.json");
    }
}
