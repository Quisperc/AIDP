package cn.civer.authserver.entity;

import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * 操作审计记录（管理台与账号自助）：只追加，不修改、不删除。
 * 普通 POJO，已移除 JPA/Hibernate，统一走 JdbcTemplate。
 */
@Getter
@NoArgsConstructor
public class AdminAuditLog {

	private Long id;

	/** 操作者用户名（来自登录会话） */
	private String actor;

	/** 动作码，如 USER_CREATE / CLIENT_DELETE / ACCOUNT_UPDATE / AUTHZ_REVOKE */
	private String action;

	/** 操作对象，如被创建的用户名、被删除的 client_id */
	private String target;

	/** 该动作的上下文，如 "role=ROLE_ADMIN, enabled=true" */
	private String detail;

	/** 来源 IP（经 ClientIpResolver 解析：优先 remoteAddr，回环/私网代理时回退单值 X-Real-IP） */
	private String ip;

	private Instant createdAt;

	public AdminAuditLog(String actor, String action, String target, String detail, String ip, Instant createdAt) {
		this(null, actor, action, target, detail, ip, createdAt);
	}

	public AdminAuditLog(Long id, String actor, String action, String target, String detail, String ip,
			Instant createdAt) {
		this.id = id;
		this.actor = actor;
		this.action = action;
		this.target = target;
		this.detail = detail;
		this.ip = ip;
		this.createdAt = createdAt;
	}
}
