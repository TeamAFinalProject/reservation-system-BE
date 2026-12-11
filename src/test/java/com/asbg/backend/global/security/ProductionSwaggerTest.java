package com.asbg.backend.global.security;

import com.asbg.backend.domain.queue.controller.QueueController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.LOCATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "SWAGGER_ENABLED=true",
        "app.valkey.iam.enabled=false",
        "app.queue.scheduler.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:prod-swagger;MODE=PostgreSQL",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
abstract class ProductionSwaggerTest {
    @Autowired MockMvc mvc;
    @Autowired Environment environment;
    @Autowired ObjectProvider<QueueController> queueController;
    @MockitoBean LettuceConnectionFactory redisConnectionFactory;

    @Test
    void exposesOnlyThePackagedDocumentation() throws Exception {
        mvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection())
                .andExpect(header().string(LOCATION, "/swagger-ui/index.html"));
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        mvc.perform(get("/swagger-ui/swagger-ui-bundle.js")).andExpect(status().isOk());
        mvc.perform(get("/swagger-ui/swagger-initializer.js")).andExpect(status().isOk())
                .andExpect(content().string(containsString("/v3/api-docs/swagger-config")))
                .andExpect(content().string(not(containsString("petstore.swagger.io"))));
        mvc.perform(get("/v3/api-docs/swagger-config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("/openapi/frontend.json"));
        mvc.perform(get("/openapi/frontend.json")).andExpect(status().isOk())
                .andExpect(jsonPath("$.servers[0].url").value("/"))
                .andExpect(jsonPath("$.paths['/api/queue'].post").exists())
                .andExpect(jsonPath("$.paths['/api/reservations'].post").exists());
        mvc.perform(head("/openapi/frontend.json")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"));
        mvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
        assertThat(queueController.getIfAvailable() != null).isEqualTo(!environment.matchesProfiles("booking"));
    }

    @Test
    void documentsDoNotOpenProtectedApiOrActuator() throws Exception {
        mvc.perform(get("/api/reservations/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/env")).andExpect(status().isUnauthorized());
        var connection = mock(RedisConnection.class, RETURNS_DEEP_STUBS);
        when(connection.keyCommands().exists(any(byte[].class))).thenReturn(true);
        when(redisConnectionFactory.getConnection()).thenReturn(connection);
        mvc.perform(post("/api/auth/login")).andExpect(status().isForbidden());
    }
}

@ActiveProfiles({"prod", "test", "valkey-test"})
class IntegratedProductionSwaggerTest extends ProductionSwaggerTest {
}

@ActiveProfiles({"prod", "booking", "test", "valkey-test"})
class BookingProductionSwaggerTest extends ProductionSwaggerTest {
}
