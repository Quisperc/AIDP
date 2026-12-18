package cn.civer.authserver.service;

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

/**
 * 清理自然过期的 oauth2_authorization 记录。
 *
 * 仅删除「至少有一个过期时间字段非空，且所有非空令牌/授权码均已超过缓冲期」的记录，
 * 避免误删仍有有效 refresh_token 的授权行或边界时钟偏移下的有效记录。
 */
@Service
public class AuthorizationCleanupService {

	private static final Logger log = LoggerFactory.getLogger(AuthorizationCleanupService.class);

	private static final String DELETE_EXPIRED_SQL = """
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

	private final JdbcTemplate jdbcTemplate;
	private final Duration retentionBuffer;

	public AuthorizationCleanupService(JdbcTemplate jdbcTemplate,
			@Value("${app.cleanup.retention-buffer:1h}") Duration retentionBuffer) {
		this.jdbcTemplate = jdbcTemplate;
		this.retentionBuffer = retentionBuffer;
	}

	@Scheduled(cron = "${app.cleanup.cron:0 30 3 * * *}")
	@Transactional
	public int purgeExpiredAuthorizations() {
		Instant cutoff = Instant.now().minus(retentionBuffer);
		Timestamp ts = Timestamp.from(cutoff);
		int deleted = jdbcTemplate.update(DELETE_EXPIRED_SQL, ts, ts, ts, ts, ts, ts);
		log.info("[cleanup] purged expired authorizations: count={}, cutoff={}", deleted, cutoff);
		return deleted;
	}
}
