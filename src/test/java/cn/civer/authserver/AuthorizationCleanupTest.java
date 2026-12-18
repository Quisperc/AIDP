package cn.civer.authserver;

import cn.civer.authserver.service.AuthorizationCleanupService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 过期 oauth2_authorization 定时清理回归：
 * 仅删除所有非空令牌均已过期（含缓冲期）的记录。
 */
@ActiveProfiles("test")
@SpringBootTest
class AuthorizationCleanupTest {

	@Autowired
	private AuthorizationCleanupService cleanupService;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Test
	@Transactional
	@DisplayName("仅清理全部过期的记录，保留仍有有效 refresh_token 或有效 access_token 的记录")
	void purgesOnlyFullyExpiredAuthorizations() {
		Instant expired = Instant.now().minus(3, ChronoUnit.HOURS);
		Instant valid = Instant.now().plus(2, ChronoUnit.HOURS);

		insertAuth("cleanup-expired", expired, expired, expired);
		insertAuth("cleanup-refresh-alive", expired, expired, valid);
		insertAuth("cleanup-all-alive", valid, valid, valid);
		insertAuth("cleanup-boundary-buffer", Instant.now().minus(10, ChronoUnit.MINUTES), null, null);

		int deleted = cleanupService.purgeExpiredAuthorizations();

		assertThat(deleted).isGreaterThanOrEqualTo(1);
		assertThat(exists("cleanup-expired")).isFalse();
		assertThat(exists("cleanup-refresh-alive")).isTrue();
		assertThat(exists("cleanup-all-alive")).isTrue();
		assertThat(exists("cleanup-boundary-buffer")).isTrue();
	}

	private void insertAuth(String id, Instant codeExp, Instant accessExp, Instant refreshExp) {
		jdbcTemplate.update("""
				INSERT INTO oauth2_authorization (
					id, registered_client_id, principal_name, authorization_grant_type,
					authorization_code_expires_at, access_token_expires_at, refresh_token_expires_at
				) VALUES (?, 'it-client', 'cleanup-user', 'authorization_code', ?, ?, ?)
				""",
				id,
				codeExp == null ? null : Timestamp.from(codeExp),
				accessExp == null ? null : Timestamp.from(accessExp),
				refreshExp == null ? null : Timestamp.from(refreshExp));
	}

	private boolean exists(String id) {
		Integer count = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_authorization WHERE id = ?", Integer.class, id);
		return count != null && count > 0;
	}
}
