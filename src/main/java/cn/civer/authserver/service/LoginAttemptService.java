package cn.civer.authserver.service;

import cn.civer.authserver.repository.UserRepository;
import cn.civer.authserver.security.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录失败限流（按用户名计数 + 可选按 IP 宽松兜底）。
 *
 * - 用户名维度：阻止对特定账号的密码猜解；管理员账号豁免（被锁后无自助解锁入口）。
 * - IP 维度：默认宽松（60 次 / 5 分钟，设 0 可关闭），避免误伤公司 NAT 出口，
 *   同时为管理员账号猜解与随机用户名撞库提供速率兜底。
 *
 * 存储策略：
 * - Redis 模式（spring.cache.type=redis 且 StringRedisTemplate 可用）：
 *   单段 Lua 脚本原子执行 INCR + 首次 PEXPIRE，消除并发丢失与永不过期键。
 * - 单机模式（simple）：使用带容量上限（10,000 条）和过期惰性淘汰的本地 ConcurrentHashMap，
 *   通过 compute() 保证单键更新原子性，防止随机用户名撞库打爆堆内存。
 */
@Service
public class LoginAttemptService {

	/** 兼容保留的缓存名常量 */
	public static final String CACHE_NAME = "loginAttempts";

	public static final int MAX_LOCAL_ENTRIES = 10_000;

	private static final Logger log = LoggerFactory.getLogger(LoginAttemptService.class);
	private static final String ADMIN_ROLE = "ROLE_ADMIN";
	private static final String REDIS_USER_PREFIX = "aidp:auth:login-guard:user:";
	private static final String REDIS_IP_PREFIX = "aidp:auth:login-guard:ip:";

	private static final DefaultRedisScript<Long> INCR_WITH_TTL_SCRIPT = new DefaultRedisScript<>("""
			local current = redis.call('INCR', KEYS[1])
			if current == 1 then
			    redis.call('PEXPIRE', KEYS[1], ARGV[1])
			end
			return current
			""", Long.class);

	private final UserRepository userRepository;
	private final StringRedisTemplate redisTemplate;
	private final ObjectProvider<AuditService> auditServiceProvider;
	private final boolean useRedis;
	private final int maxAttempts;
	private final Duration window;
	private final int ipMaxAttempts;
	private final Duration ipWindow;

	private final ConcurrentHashMap<String, Attempt> localUserAttempts = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Attempt> localIpAttempts = new ConcurrentHashMap<>();

	public LoginAttemptService(UserRepository userRepository,
			ObjectProvider<StringRedisTemplate> redisTemplateProvider,
			ObjectProvider<AuditService> auditServiceProvider,
			@Value("${spring.cache.type:simple}") String cacheType,
			@Value("${app.login-guard.max-attempts:10}") int maxAttempts,
			@Value("${app.login-guard.window:15m}") Duration window,
			@Value("${app.login-guard.ip-max-attempts:60}") int ipMaxAttempts,
			@Value("${app.login-guard.ip-window:5m}") Duration ipWindow) {
		this.userRepository = userRepository;
		this.redisTemplate = "redis".equalsIgnoreCase(cacheType) ? redisTemplateProvider.getIfAvailable() : null;
		this.auditServiceProvider = auditServiceProvider;
		this.useRedis = this.redisTemplate != null;
		this.maxAttempts = maxAttempts;
		this.window = window;
		this.ipMaxAttempts = ipMaxAttempts;
		this.ipWindow = ipWindow;
	}

	/** 按用户名判定是否应拒绝本次登录尝试（管理员豁免） */
	public boolean isBlocked(String username) {
		if (!StringUtils.hasText(username) || isAdmin(username) || maxAttempts <= 0) {
			return false;
		}
		return getCount(REDIS_USER_PREFIX + username, localUserAttempts, username, window) >= maxAttempts;
	}

	/** 按客户端 IP 判定是否超过宽松速率兜底阈值（0 或负数表示关闭） */
	public boolean isIpBlocked(String ip) {
		if (!StringUtils.hasText(ip) || ipMaxAttempts <= 0) {
			return false;
		}
		return getCount(REDIS_IP_PREFIX + ip, localIpAttempts, ip, ipWindow) >= ipMaxAttempts;
	}

	public void recordFailure(String username) {
		recordUserFailure(username);
	}

	public void recordFailure(String username, String ip) {
		recordUserFailure(username);
		recordIpFailure(ip);
	}

	/** 登录成功后清零用户名计数（不清 IP 计数，防止用自有账号重置来源 IP 限流） */
	public void clear(String username) {
		if (!StringUtils.hasText(username)) {
			return;
		}
		if (useRedis) {
			try {
				redisTemplate.delete(REDIS_USER_PREFIX + username);
			} catch (Exception e) {
				log.warn("[login-guard] Redis delete 失败: key={}, reason={}", username, e.getMessage());
			}
			return;
		}
		localUserAttempts.remove(username);
	}

	/** 供测试与诊断查看单机本地用户限流条目数 */
	public int localUserEntryCount() {
		return localUserAttempts.size();
	}

	/**
	 * 只统计 BadCredentials：用户名不存在与密码错误都会走到这里，正是要防的猜解行为。
	 * 账号停用（DisabledException）不计入——那不是「有人在猜密码」。
	 */
	@EventListener
	public void onFailure(AuthenticationFailureBadCredentialsEvent event) {
		String username = event.getAuthentication().getName();
		String ip = resolveClientIp(event);
		recordFailure(username, ip);
	}

	@EventListener
	public void onSuccess(AuthenticationSuccessEvent event) {
		clear(event.getAuthentication().getName());
	}

	private void recordUserFailure(String username) {
		if (!StringUtils.hasText(username) || isAdmin(username) || maxAttempts <= 0) {
			return;
		}
		long count = increment(REDIS_USER_PREFIX + username, localUserAttempts, username, window);
		if (count == maxAttempts) {
			log.warn("[login-guard] username={} 连续失败 {} 次，已临时锁定 {} 分钟",
					username, count, window.toMinutes());
			recordAudit(username, "dimension=user, attempts=" + count + ", windowMinutes=" + window.toMinutes());
		}
	}

	private void recordIpFailure(String ip) {
		if (!StringUtils.hasText(ip) || ipMaxAttempts <= 0) {
			return;
		}
		long count = increment(REDIS_IP_PREFIX + ip, localIpAttempts, ip, ipWindow);
		if (count == ipMaxAttempts) {
			log.warn("[login-guard] ip={} 连续失败 {} 次，已触发 IP 速率限制 {} 分钟",
					ip, count, ipWindow.toMinutes());
			recordAudit(ip, "dimension=ip, attempts=" + count + ", windowMinutes=" + ipWindow.toMinutes());
		}
	}

	private void recordAudit(String target, String detail) {
		if (auditServiceProvider == null) {
			return;
		}
		AuditService auditService = auditServiceProvider.getIfAvailable();
		if (auditService != null) {
			auditService.recordSystem("system", AuditService.LOGIN_BLOCKED, target, detail);
		}
	}

	private long getCount(String redisKey, ConcurrentHashMap<String, Attempt> localStore,
			String localKey, Duration ttl) {
		if (useRedis) {
			try {
				String value = redisTemplate.opsForValue().get(redisKey);
				return value == null ? 0L : Long.parseLong(value);
			} catch (Exception e) {
				log.warn("[login-guard] Redis get 失败（本次放行）: key={}, reason={}", redisKey, e.getMessage());
				return 0L;
			}
		}
		Attempt attempt = localStore.get(localKey);
		if (attempt == null) {
			return 0L;
		}
		if (isExpired(attempt, ttl)) {
			localStore.remove(localKey, attempt);
			return 0L;
		}
		return attempt.count();
	}

	private long increment(String redisKey, ConcurrentHashMap<String, Attempt> localStore,
			String localKey, Duration ttl) {
		long ttlMillis = Math.max(1L, ttl.toMillis());
		if (useRedis) {
			try {
				Long result = redisTemplate.execute(INCR_WITH_TTL_SCRIPT,
						List.of(redisKey), String.valueOf(ttlMillis));
				return result == null ? 0L : result;
			} catch (Exception e) {
				log.warn("[login-guard] Redis Lua INCR 失败（本次跳过）: key={}, reason={}", redisKey, e.getMessage());
				return 0L;
			}
		}
		long now = System.currentTimeMillis();
		if (!localStore.containsKey(localKey) && localStore.size() >= MAX_LOCAL_ENTRIES) {
			evictExpiredOrOldest(localStore, ttl, now);
		}
		Attempt updated = localStore.compute(localKey, (k, current) -> {
			if (current == null || now - current.windowStartMillis() > ttlMillis) {
				return new Attempt(1, now);
			}
			return new Attempt(current.count() + 1, current.windowStartMillis());
		});
		return updated.count();
	}

	private static void evictExpiredOrOldest(ConcurrentHashMap<String, Attempt> store,
			Duration ttl, long now) {
		long ttlMillis = Math.max(1L, ttl.toMillis());
		store.entrySet().removeIf(entry -> now - entry.getValue().windowStartMillis() > ttlMillis);
		if (store.size() < MAX_LOCAL_ENTRIES) {
			return;
		}
		// 仍满容量（例如海量活跃随机用户名撞库）：淘汰最旧的条目以守住内存上限
		store.entrySet().stream()
				.min(Comparator.comparingLong(e -> e.getValue().windowStartMillis()))
				.map(Map.Entry::getKey)
				.ifPresent(store::remove);
	}

	private boolean isAdmin(String username) {
		return userRepository.findByUsername(username)
				.map(user -> ADMIN_ROLE.equals(user.getRole()))
				.orElse(false);
	}

	private static boolean isExpired(Attempt attempt, Duration ttl) {
		return System.currentTimeMillis() - attempt.windowStartMillis() > Math.max(1L, ttl.toMillis());
	}

	private static String resolveClientIp(AuthenticationFailureBadCredentialsEvent event) {
		if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
			HttpServletRequest request = attrs.getRequest();
			String resolved = ClientIpResolver.resolve(request);
			if (StringUtils.hasText(resolved)) {
				return resolved;
			}
		}
		if (event.getAuthentication().getDetails() instanceof WebAuthenticationDetails details) {
			return details.getRemoteAddress();
		}
		return null;
	}

	private record Attempt(int count, long windowStartMillis) {
	}
}
