package cn.civer.authserver;

import cn.civer.authserver.entity.User;
import cn.civer.authserver.repository.UserRepository;
import cn.civer.authserver.service.LoginAttemptService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * LoginAttemptService 单机模式单元测试：
 * 并发计数原子性、窗口过期自动重置、容量上限保护、IP 速率兜底与开关。
 */
class LoginAttemptServiceUnitTest {

	@SuppressWarnings("unchecked")
	private LoginAttemptService newService(int maxAttempts, Duration window, int ipMaxAttempts, Duration ipWindow) {
		UserRepository userRepository = mock(UserRepository.class);
		when(userRepository.findByUsername(anyString())).thenReturn(Optional.empty());
		User admin = new User("admin", "hash", "ROLE_ADMIN");
		when(userRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
		ObjectProvider provider = mock(ObjectProvider.class);
		ObjectProvider auditProvider = mock(ObjectProvider.class);
		return new LoginAttemptService(userRepository, provider, auditProvider, "simple",
				maxAttempts, window, ipMaxAttempts, ipWindow);
	}

	@Test
	@DisplayName("并发失败计数不丢失")
	void concurrentFailuresDoNotLoseCounts() throws Exception {
		int threads = 16;
		int perThread = 25;
		int total = threads * perThread;
		LoginAttemptService service = newService(total, Duration.ofMinutes(5), 0, Duration.ofMinutes(5));

		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		for (int i = 0; i < threads; i++) {
			pool.submit(() -> {
				ready.countDown();
				try {
					go.await();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				for (int j = 0; j < perThread; j++) {
					service.recordFailure("concurrent-user");
				}
			});
		}
		ready.await(5, TimeUnit.SECONDS);
		go.countDown();
		pool.shutdown();
		assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
		assertThat(service.isBlocked("concurrent-user")).isTrue();
	}

	@Test
	@DisplayName("过期窗口自动重置计数")
	void expiredWindowResetsAttempt() throws Exception {
		LoginAttemptService service = newService(2, Duration.ofMillis(60), 0, Duration.ofMinutes(5));
		service.recordFailure("ttl-user");
		service.recordFailure("ttl-user");
		assertThat(service.isBlocked("ttl-user")).isTrue();

		Thread.sleep(90);
		assertThat(service.isBlocked("ttl-user")).isFalse();
	}

	@Test
	@DisplayName("IP 维度限流拦截超限来源，且不锁死管理员账号本身")
	void ipLimitBlocksSourceWithoutLockingAdmin() {
		LoginAttemptService service = newService(5, Duration.ofMinutes(5), 3, Duration.ofMinutes(5));
		service.recordFailure("admin", "203.0.113.9");
		service.recordFailure("admin", "203.0.113.9");
		service.recordFailure("admin", "203.0.113.9");

		assertThat(service.isBlocked("admin")).isFalse();
		assertThat(service.isIpBlocked("203.0.113.9")).isTrue();
		assertThat(service.isIpBlocked("203.0.113.10")).isFalse();
	}

	@Test
	@DisplayName("ip-max-attempts=0 时关闭 IP 维度限流")
	void ipLimitDisabledWhenZero() {
		LoginAttemptService service = newService(5, Duration.ofMinutes(5), 0, Duration.ofMinutes(5));
		for (int i = 0; i < 10; i++) {
			service.recordFailure("u" + i, "198.51.100.1");
		}
		assertThat(service.isIpBlocked("198.51.100.1")).isFalse();
	}

	@Test
	@DisplayName("单机模式本地缓存有容量上限，防止随机用户名撞库打爆堆内存")
	void localCacheIsBounded() {
		LoginAttemptService service = newService(5, Duration.ofMinutes(5), 0, Duration.ofMinutes(5));
		for (int i = 0; i < 10_050; i++) {
			service.recordFailure("random-user-" + i);
		}
		assertThat(service.localUserEntryCount()).isLessThanOrEqualTo(LoginAttemptService.MAX_LOCAL_ENTRIES);
	}
}
