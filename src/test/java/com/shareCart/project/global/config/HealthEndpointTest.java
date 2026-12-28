package com.shareCart.project.global.config;

import com.shareCart.project.domain.room.scheduler.SyncScheduler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

// DB·Redis 없이도 돌도록 마이그레이션과 해당 헬스 항목은 끈다
@DisplayName("헬스체크 엔드포인트")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=false", "management.health.db.enabled=false", "management.health.redis.enabled=false"})
class HealthEndpointTest {

    @MockitoBean SyncScheduler syncScheduler;
    @LocalServerPort int port;

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("/actuator/health는 토큰 없이 200과 상태만 반환한다")
    void health_isPublic() throws Exception {
        HttpResponse<String> response = get("/actuator/health");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"").doesNotContain("components");
    }

    @Test
    @DisplayName("/actuator/health/liveness는 토큰 없이 200을 반환한다 (ALB 헬스체크용)")
    void liveness_isPublic() throws Exception {
        HttpResponse<String> response = get("/actuator/health/liveness");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    @Test
    @DisplayName("다른 API와 actuator 경로는 토큰 없이 접근할 수 없다")
    void otherPaths_stayProtected() throws Exception {
        assertThat(get("/api/rooms").statusCode()).isIn(401, 403);
        assertThat(get("/actuator/env").statusCode()).isIn(401, 403);
        assertThat(get("/actuator/health/readiness").statusCode()).isIn(401, 403);
    }
}
