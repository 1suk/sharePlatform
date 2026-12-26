package com.shareCart.project;

import com.shareCart.project.domain.room.scheduler.SyncScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
class ProjectApplicationTests {

	// 실제 스케줄러가 테스트 중 Redis 큐를 건드리지 않도록 차단 (Redis 통합 테스트와 컨텍스트 공유)
	@MockitoBean SyncScheduler syncScheduler;

	@Test
	void contextLoads() {
	}

}
