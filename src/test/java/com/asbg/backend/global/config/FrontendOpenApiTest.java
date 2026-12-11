package com.asbg.backend.global.config;

import io.swagger.v3.oas.models.servers.Server;
import org.junit.jupiter.api.Test;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=false",
        "springdoc.writer-with-order-by-keys=true",
        "spring.datasource.url=jdbc:h2:mem:openapi;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "app.valkey.iam.enabled=false",
        "app.queue.scheduler.enabled=false"
})
// The existing security tests exercise the real filter chain.
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles({"test", "valkey-test"})
@Import(FrontendOpenApiTest.ExportConfiguration.class)
class FrontendOpenApiTest {
    @Autowired MockMvc mvc;
    @Autowired JsonMapper mapper;
    @Autowired RequestMappingHandlerMapping requestMappingHandlerMapping;
    @MockitoBean LettuceConnectionFactory redisConnectionFactory;

    @Test
    void generatesCompleteFrontendContract() throws Exception {
        byte[] document = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        var spec = mapper.readTree(document);
        var paths = spec.path("paths");
        assertThat(paths.propertyNames()).contains(
                "/api/auth/csrf", "/api/auth/login", "/api/auth/logout", "/api/members", "/api/members/me",
                "/api/queue", "/api/slots/dates", "/api/slots", "/api/slots/",
                "/api/reservations", "/api/reservations/me", "/api/reservations/{reservationId}");

        var mappedOperations = new HashSet<String>();
        requestMappingHandlerMapping.getHandlerMethods().forEach((mapping, handler) -> {
            if (handler.getBeanType().getPackageName().startsWith("com.asbg.backend.domain.")) {
                mapping.getPatternValues().forEach(path -> mapping.getMethodsCondition().getMethods()
                        .forEach(method -> mappedOperations.add(method.name().toLowerCase(Locale.ROOT) + " " + path)));
            }
        });
        var documentedOperations = new HashSet<String>();
        for (Map.Entry<String, JsonNode> path : paths.properties()) {
            for (String method : path.getValue().propertyNames()) {
                if (List.of("get", "post", "put", "patch", "delete", "head", "options", "trace").contains(method)) {
                    documentedOperations.add(method + " " + path.getKey());
                }
            }
        }
        assertThat(documentedOperations).isEqualTo(mappedOperations);
        assertLocalReferences(spec, spec);
        assertThat(spec.at("/servers/0/url").asString()).isEqualTo("/");
        assertMemberContract(spec);
        var queue = paths.path("/api/queue");
        assertThat(spec.at("/components/responses/ServiceUnavailable/content/application~1json/schema/$ref").asString())
                .isEqualTo("#/components/schemas/BaseResponse");
        assertThat(spec.at("/components/responses/ServiceUnavailable/content/application~1json/example/code").asString())
                .isEqualTo("COMMON_503");
        for (String method : List.of("get", "post", "delete")) {
            assertThat(queue.path(method).at("/responses/503/$ref").asString())
                    .isEqualTo("#/components/responses/ServiceUnavailable");
            assertThat(queue.path(method).path("parameters")).anySatisfy(
                    parameter -> assertRequiredHeader(parameter, "X-Browser-Id"));
        }
        for (String method : List.of("post", "delete")) {
            assertThat(queue.path(method).path("parameters")).anySatisfy(
                    parameter -> assertRequiredHeader(parameter, "X-CSRF-TOKEN"));
        }
        var reservation = paths.path("/api/reservations").path("post").path("parameters");
        assertThat(reservation).anySatisfy(parameter -> assertRequiredHeader(parameter, "X-CSRF-TOKEN"));

        for (String path : List.of("/api/slots", "/api/slots/", "/api/slots/dates", "/api/reservations")) {
            String method = path.equals("/api/reservations") ? "post" : "get";
            var operation = paths.path(path).path(method);
            assertThat(operation.path("parameters"))
                    .anySatisfy(parameter -> assertRequiredHeader(parameter, "X-Admission-Token"));
            assertThat(operation.at("/security/0").has("sessionCookie")).isTrue();
        }
        verify(redisConnectionFactory, never()).getConnection();
        verify(redisConnectionFactory, never()).getReactiveConnection();

        String output = System.getProperty("frontend.openapi.output", System.getenv("FRONTEND_OPENAPI_OUTPUT"));
        if (output != null && !output.isBlank()) {
            Path destination = Path.of(output);
            Files.createDirectories(destination.toAbsolutePath().getParent());
            Files.write(destination, document);
        }
    }

    private static void assertLocalReferences(JsonNode spec, JsonNode node) {
        if (node.isObject()) {
            var reference = node.path("$ref").asString("");
            if (reference.startsWith("#/")) {
                assertThat(spec.at(reference.substring(1)).isMissingNode())
                        .as("Local OpenAPI reference %s", reference).isFalse();
            }
        }
        for (JsonNode child : node) {
            assertLocalReferences(spec, child);
        }
    }

    private static void assertMemberContract(JsonNode spec) {
        var paths = spec.path("paths");
        var csrf = paths.path("/api/auth/csrf").path("get");
        assertThat(csrf.path("parameters").size()).isZero();
        assertThat(csrf.at("/responses/200/content/*~1*/schema/$ref").asString())
                .isEqualTo("#/components/schemas/BaseResponseCsrfResponse");
        assertThat(csrf.at("/responses/503/$ref").asString())
                .isEqualTo("#/components/responses/ServiceUnavailable");
        assertThat(spec.at("/components/schemas/CsrfResponse/properties").propertyNames())
                .containsExactlyInAnyOrder("headerName", "token");

        var components = spec.path("components");
        assertThat(components.at("/securitySchemes/sessionCookie/in").asString()).isEqualTo("cookie");
        assertThat(components.at("/securitySchemes/sessionCookie/name").asString()).isEqualTo("ASBG_SESSION");
        assertThat(components.at("/schemas/BaseResponse/properties").propertyNames())
                .containsExactlyInAnyOrder("success", "code", "message", "data");
        assertThat(components.at("/schemas/BaseResponseMemberResponse/properties/data/$ref").asString())
                .isEqualTo("#/components/schemas/MemberResponse");

        var credentials = components.at("/schemas/CredentialsRequest");
        assertThat(credentials.path("required")).anySatisfy(field -> assertThat(field.asString()).isEqualTo("username"))
                .anySatisfy(field -> assertThat(field.asString()).isEqualTo("password"));
        assertThat(credentials.at("/properties/username/pattern").asString()).isEqualTo("[A-Za-z0-9_]{4,50}");
        assertThat(credentials.at("/properties/password/writeOnly").asBoolean()).isTrue();
        assertThat(components.at("/schemas/WithdrawalRequest/required/0").asString()).isEqualTo("password");

        var login = paths.path("/api/auth/login").path("post");
        var register = paths.path("/api/members").path("post");
        for (JsonNode operation : List.of(login, register)) {
            assertThat(operation.path("parameters")).anySatisfy(
                    parameter -> assertRequiredHeader(parameter, "X-CSRF-TOKEN"));
            assertThat(operation.at("/responses/400/$ref").asString()).isEqualTo("#/components/responses/InvalidInput");
            assertThat(operation.at("/responses/403/$ref").asString()).isEqualTo("#/components/responses/Forbidden");
            assertThat(operation.has("security")).isFalse();
        }
        assertThat(login.at("/responses/200/headers/Set-Cookie").isObject()).isTrue();
        assertThat(login.at("/responses/401/content/application~1json/schema/$ref").asString())
                .isEqualTo("#/components/schemas/BaseResponse");
        assertThat(register.at("/responses/201/content/*~1*/schema/$ref").asString())
                .isEqualTo("#/components/schemas/BaseResponseMemberResponse");

        var logout = paths.path("/api/auth/logout").path("post");
        var withdraw = paths.path("/api/members/me").path("delete");
        for (JsonNode operation : List.of(logout, withdraw)) {
            assertThat(operation.path("parameters")).anySatisfy(
                    parameter -> assertRequiredHeader(parameter, "X-CSRF-TOKEN"));
            assertThat(operation.at("/security/0").has("sessionCookie")).isTrue();
            assertThat(operation.at("/responses/204").isObject()).isTrue();
            assertThat(operation.at("/responses/204").has("content")).isFalse();
        }
        assertThat(logout.at("/responses/401/$ref").asString()).isEqualTo("#/components/responses/Unauthorized");
    }

    private static void assertRequiredHeader(JsonNode parameter, String name) {
        assertHeader(parameter, name);
        assertThat(parameter.path("required").asBoolean()).isTrue();
    }

    private static void assertHeader(JsonNode parameter, String name) {
        assertThat(parameter.path("in").asString()).isEqualTo("header");
        assertThat(parameter.path("name").asString()).isEqualTo(name);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ExportConfiguration {
        @Bean
        OpenApiCustomizer relativeServer() {
            return spec -> spec.setServers(List.of(new Server().url("/")));
        }
    }
}
