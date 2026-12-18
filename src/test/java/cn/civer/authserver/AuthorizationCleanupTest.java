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
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 数据治理定时清理回归：
 * 1. 仅清理全部过期的 oauth2_authorization（保留仍有有效 refresh_token 或在缓冲期内的记录）；
 * 2. 仅清理宽限期已过（含缓冲期）的 VERIFY_ONLY 签名密钥，绝不触碰 ACTIVE 或未过期密钥；
 * 3. 审计保留天数默认 0 不删除；显式配置正数时仅清理超出保留期的记录。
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
		assertThat(existsAuth("cleanup-expired")).isFalse();
		assertThat(existsAuth("cleanup-refresh-alive")).isTrue();
		assertThat(existsAuth("cleanup-all-alive")).isTrue();
		assertThat(existsAuth("cleanup-boundary-buffer")).isTrue();
	}

	@Test
	@Transactional
	@DisplayName("仅清理超过缓冲期的 VERIFY_ONLY 签名密钥，保留 ACTIVE 与未过期密钥")
	void purgesOnlyExpiredVerifyOnlySigningKeys() {
		Instant now = Instant.now();
		insertKey("key-expired-verify", "VERIFY_ONLY", now.minus(3, ChronoUnit.HOURS));
		insertKey("key-buffer-verify", "VERIFY_ONLY", now.minus(10, ChronoUnit.MINUTES));
		insertKey("key-future-verify", "VERIFY_ONLY", now.plus(2, ChronoUnit.HOURS));
		insertKey("key-active-with-exp", "ACTIVE", now.minus(5, ChronoUnit.HOURS));
		insertKey("key-null-exp-verify", "VERIFY_ONLY", null);

		int deleted = cleanupService.purgeExpiredVerifyOnlySigningKeys();

		assertThat(deleted).isEqualTo(1);
		assertThat(existsKey("key-expired-verify")).isFalse();
		assertThat(existsKey("key-buffer-verify")).isTrue();
		assertThat(existsKey("key-future-verify")).isTrue();
		assertThat(existsKey("key-active-with-exp")).isTrue();
		assertThat(existsKey("key-null-exp-verify")).isTrue();
	}

	@Test
	@Transactional
	@DisplayName("审计保留天数默认 0 永久保留；配置正数时仅清理过期审计记录")
	void auditRetentionRespectsZeroDefaultAndPositiveDays() {
		Instant oldTime = Instant.now().minus(40, ChronoUnit.DAYS);
		Instant recentTime = Instant.now().minus(5, ChronoUnit.DAYS);
		insertAudit("audit-old-keep-default", oldTime);
		insertAudit("audit-recent", recentTime);

		// 默认 bean 的 auditRetentionDays=0，不应删除任何记录
		assertThat(cleanupService.purgeExpiredAuditLogs()).isZero();
		assertThat(existsAudit("audit-old-keep-default")).isTrue();

		// 显式 30 天保留策略时仅删除 40 天前的记录
		AuthorizationCleanupService withRetention =
				new AuthorizationCleanupService(jdbcTemplate, Duration.ofHours(1), 30);
		assertThat(withRetention.purgeExpiredAuditLogs()).isGreaterThanOrEqualTo(1);
		assertThat(existsAudit("audit-old-keep-default")).isFalse();
		assertThat(existsAudit("audit-recent")).isTrue();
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

	private void insertKey(String id, String status, Instant expiresAt) {
		jdbcTemplate.update("""
				INSERT INTO oauth2_signing_key (id, key_id, public_key, private_key, status, expires_at)
				VALUES (?, ?, 'pub', 'priv', ?, ?)
				""",
				id, "kid-" + id, status,
				expiresAt == null ? null : Timestamp.from(expiresAt));
	}

	private void insertAudit(String target, Instant createdAt) {
		jdbcTemplate.update("""
				INSERT INTO admin_audit_log (actor, action, target, detail, ip, created_at)
				VALUES ('cleanup-test', 'USER_CREATE', ?, 'd', '127.0.0.1', ?)
				""",
				target, OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
	}

	private boolean existsAuth(String id) {
		Integer count = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_authorization WHERE id = ?", Integer.class, id);
		return count != null && count > 0;
	}

	private boolean existsKey(String id) {
		Integer count = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_signing_key WHERE id = ?", Integer.class, id);
		return count != null && count > 0;
	}

	private boolean existsAudit(String target) {
		Integer count = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM admin_audit_log WHERE target = ?", Integer.class, target);
		return count != null && count > 0;
	}
}
