package cn.civer.authserver.entity;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/**
 * 用户实体（普通 POJO，已移除 JPA/Hibernate，统一走 JdbcTemplate）。
 *
 * 注意：这里刻意不用 lombok 的 @Data。
 * @Data 会生成包含 password 的 toString()，任何一处 log.info("user={}", user)
 * 都会把密码哈希写进日志。对外响应一律使用 {@link cn.civer.authserver.dto.UserResponse}（不含 password）。
 *
 * public_id 是 OIDC 的 sub（创建时一次性生成、永不改变）；username 只是可变的登录名，
 * 昵称只用于展示。库内 oauth2_authorization / oauth2_authorization_consent 的
 * principal_name 仍存登录名：改名时 AccountService 会按旧名吊销全部授权并强制重登，
 * 客户端按 (iss, sub) 关联账号，因此改名不会造成账号失配。
 */
@Getter
@Setter
@NoArgsConstructor
public class User {

	private Long id;

	/** 不可变主体标识（UUID），仅作为 OIDC 的 sub；库内 principal_name 仍用登录名 */
	private String publicId;

	private String username;

	// WRITE_ONLY = 只写：请求体里可以传 password，响应时绝不输出。
	@JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
	private String password;

	private String role; // e.g., ROLE_USER, ROLE_ADMIN

	private boolean enabled = true;

	/** email scope 的 claim 来源。自助填写视为未验证，管理员录入视为已验证。 */
	private String email;

	/** profile scope 的 nickname / preferred_username claim 来源。 */
	private String nickname;

	private boolean emailVerified = false;

	public User(String username, String password, String role) {
		this.username = username;
		this.password = password;
		this.role = role;
	}

	/** 落库前补上不可变主体标识（由 UserRepository.save 调用）。 */
	public void ensurePublicId() {
		if (publicId == null || publicId.isBlank()) {
			publicId = UUID.randomUUID().toString();
		}
	}

	/** toString 中不含 password，避免误打日志泄露凭据 */
	@Override
	public String toString() {
		return "User{id=" + id + ", publicId='" + publicId + "', username='" + username
				+ "', role='" + role + "', enabled=" + enabled + "}";
	}
}
