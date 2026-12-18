package cn.civer.authserver.service;

import cn.civer.authserver.security.SigningKeyStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * 定时数据治理清理任务：
 * 1. 清理自然过期的 oauth2_authorization 记录（保留仍有有效 refresh_token 或在缓冲期内的行）；
 * 2. 清理宽限期已过的 VERIFY_ONLY 签名密钥（绝不触碰 ACTIVE 或 expires_at 为空的行）；
 * 3. 可选清理超过保留天数的 admin_audit_log（默认 0 = 永久保留，不误删合规留痕）。
 *
 * 多实例部署时建议仅在单一主节点开启 AUTHZ_CLEANUP_ENABLED=true，其余节点设为 false。
 */
@Service
public class AuthorizationCleanupService {

	private static final Logger log = LoggerFactory.getLogger(AuthorizationCleanupService.class);

	private static final String DELETE_EXPIRED_AUTHZ_SQL = """
			DELETE FROM oauth2_authorization
			 WHERE (authorization_code_expires_at IS NOT NULL
			        OR access_token_expires_at IS NOT NULL
			        OR oidc_id_token_expires_at IS NOT NULL
			        OR refresh_token_expires_at IS NOT NULL
			        OR user_code_expires_at IS NOT NULL
			        OR device_code_expires_at IS NOT NULL)
			   AND (authorization_code_expires_at IS NULL OR authorization_code_expires_at < ?)
			   AND (access_token_expires_at IS NULL OR access_token_expires_at < ?)
			   AND (oidc_id_token_expires_at IS NULL OR oidc_id_token_expires_at < ?)
			   AND (refresh_token_expires_at IS NULL OR refresh_token_expires_at < ?)
			   AND (user_code_expires_at IS NULL OR user_code_expires_at < ?)
			   AND (device_code_expires_at IS NULL OR device_code_expires_at < ?)
			""";

	private static final String DELETE_EXPIRED_SIGNING_KEYS_SQL = """
			DELETE FROM oauth2_signing_key
			 WHERE status = ?
			   AND expires_at IS NOT NULL
			   AND expires_at < ?
			""";

	private static final String DELETE_OLD_AUDIT_LOGS_SQL =
			"DELETE FROM admin_audit_log WHERE created_at < ?";

	private final JdbcTemplate jdbcTemplate;
	private final Duration retentionBuffer;
	private final int auditRetentionDays;

	public AuthorizationCleanupService(JdbcTemplate jdbcTemplate,
			@Value("${app.cleanup.retention-buffer:1h}") Duration retentionBuffer,
			@Value("${app.cleanup.audit-retention-days:0}") int auditRetentionDays) {
		this.jdbcTemplate = jdbcTemplate;
		this.retentionBuffer = retentionBuffer;
		this.auditRetentionDays = auditRetentionDays;
	}

	@Scheduled(cron = "${app.cleanup.cron:0 30 3 * * *}")
	@Transactional
	public void runScheduledCleanup() {
		purgeExpiredAuthorizations();
		purgeExpiredVerifyOnlySigningKeys();
		purgeExpiredAuditLogs();
	}

	@Transactional
	public int purgeExpiredAuthorizations() {
		Instant cutoff = Instant.now().minus(retentionBuffer);
		Timestamp ts = Timestamp.from(cutoff);
		int deleted = jdbcTemplate.update(DELETE_EXPIRED_AUTHZ_SQL, ts, ts, ts, ts, ts, ts);
		log.info("[cleanup] purged expired authorizations: count={}, cutoff={}", deleted, cutoff);
		return deleted;
	}

	@Transactional
	public int purgeExpiredVerifyOnlySigningKeys() {
		Instant cutoff = Instant.now().minus(retentionBuffer);
		int deleted = jdbcTemplate.update(
				DELETE_EXPIRED_SIGNING_KEYS_SQL,
				SigningKeyStore.STATUS_VERIFY_ONLY,
				Timestamp.from(cutoff));
		if (deleted > 0) {
			log.info("[cleanup] purged expired verify-only signing keys: count={}, cutoff={}", deleted, cutoff);
		}
		return deleted;
	}

	@Transactional
	public int purgeExpiredAuditLogs() {
		if (auditRetentionDays <= 0) {
			return 0;
		}
		Instant cutoff = Instant.now().minus(Duration.ofDays(auditRetentionDays));
		int deleted = jdbcTemplate.update(
				DELETE_OLD_AUDIT_LOGS_SQL,
				OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC));
		log.info("[cleanup] purged archived audit logs: count={}, retentionDays={}, cutoff={}",
				deleted, auditRetentionDays, cutoff);
		return deleted;
	}
}
