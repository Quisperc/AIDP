package cn.civer.authserver.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Map;

/**
 * 按主体名（principalName）吊销在线 HTTP 会话。
 *
 * 依赖 Spring Session 的 {@link FindByIndexNameSessionRepository}（Redis 模式下需配置
 * {@code spring.session.data.redis.repository-type=indexed}）。
 * 无 Redis 或测试环境排除了 Redis Session 自动配置时，通过 {@link ObjectProvider}
 * 可选注入并安全降级，保证应用与集成测试均可离线运行。
 */
@Service
public class SessionRevocationService {

	private static final Logger log = LoggerFactory.getLogger(SessionRevocationService.class);

	private final ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessionRepositoryProvider;

	public SessionRevocationService(
			ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessionRepositoryProvider) {
		this.sessionRepositoryProvider = sessionRepositoryProvider;
	}

	/**
	 * 删除指定用户的全部已索引会话，返回删除数量。
	 * 若当前未启用索引会话仓储，记录 debug 日志并返回 0。
	 */
	public int revokeSessionsByPrincipal(String username) {
		if (!StringUtils.hasText(username)) {
			return 0;
		}
		FindByIndexNameSessionRepository<? extends Session> repository = sessionRepositoryProvider.getIfAvailable();
		if (repository == null) {
			log.debug("[session-revocation] 未启用 FindByIndexNameSessionRepository，跳过在线会话踢出: username={}",
					username);
			return 0;
		}
		Map<String, ? extends Session> sessions = repository.findByPrincipalName(username);
		if (sessions == null || sessions.isEmpty()) {
			return 0;
		}
		sessions.keySet().forEach(repository::deleteById);
		log.info("[session-revocation] revoked sessions: username={}, count={}", username, sessions.size());
		return sessions.size();
	}
}
