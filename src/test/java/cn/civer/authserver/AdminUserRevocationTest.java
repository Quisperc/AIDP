package cn.civer.authserver;

import cn.civer.authserver.entity.User;
import cn.civer.authserver.repository.UserRepository;
import cn.civer.authserver.service.SessionRevocationService;
import cn.civer.authserver.service.UserAdminService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 管理员生命周期操作联动吊销回归：
 * 停用、重置密码、管理员降级均需同步清空 oauth2_authorization 与 oauth2_authorization_consent，
 * 且在无 Redis 环境下 SessionRevocationService 安全降级不报错。
 */
@ActiveProfiles("test")
@SpringBootTest
class AdminUserRevocationTest {

	@Autowired
	private UserAdminService userAdminService;

	@Autowired
	private SessionRevocationService sessionRevocationService;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Test
	@Transactional
	@DisplayName("停用用户时同步清空授权与同意记录，不影响其他用户")
	void disableUserRevokesTokensAndConsents() {
		User victim = userRepository.save(new User("revoke-disable", passwordEncoder.encode("secret-123"), "ROLE_USER"));
		User bystander = userRepository.save(new User("revoke-keep", passwordEncoder.encode("secret-123"), "ROLE_USER"));

		insertAuthorization("auth-dis-1", victim.getUsername());
		insertConsent(victim.getUsername());
		insertAuthorization("auth-keep-1", bystander.getUsername());
		insertConsent(bystander.getUsername());

		userAdminService.disable(victim.getId());

		assertEquals(0, countAuthorizations(victim.getUsername()));
		assertEquals(0, countConsents(victim.getUsername()));
		assertEquals(1, countAuthorizations(bystander.getUsername()));
		assertEquals(1, countConsents(bystander.getUsername()));
	}

	@Test
	@Transactional
	@DisplayName("管理员重置密码时同步清空授权与同意记录")
	void passwordResetRevokesTokensAndConsents() {
		User user = userRepository.save(new User("revoke-pwd", passwordEncoder.encode("secret-123"), "ROLE_USER"));
		insertAuthorization("auth-pwd-1", user.getUsername());
		insertConsent(user.getUsername());

		userAdminService.update(user.getId(), "ROLE_USER", true, "new-secret-456", null, null);

		assertEquals(0, countAuthorizations(user.getUsername()));
		assertEquals(0, countConsents(user.getUsername()));
	}

	@Test
	@Transactional
	@DisplayName("管理员降级为普通用户时同步清空授权与同意记录")
	void demotingAdminRevokesTokensAndConsents() {
		User demoted = userRepository.save(new User("revoke-admin-a", passwordEncoder.encode("secret-123"), "ROLE_ADMIN"));
		userRepository.save(new User("revoke-admin-b", passwordEncoder.encode("secret-123"), "ROLE_ADMIN"));
		insertAuthorization("auth-adm-1", demoted.getUsername());
		insertConsent(demoted.getUsername());

		userAdminService.update(demoted.getId(), "ROLE_USER", true, null, null, null);

		assertEquals(0, countAuthorizations(demoted.getUsername()));
		assertEquals(0, countConsents(demoted.getUsername()));
	}

	@Test
	@DisplayName("无 Redis 环境下 SessionRevocationService 安全降级返回 0")
	void sessionRevocationNoOpWithoutRedis() {
		assertEquals(0, sessionRevocationService.revokeSessionsByPrincipal("any-user"));
	}

	private void insertAuthorization(String id, String principalName) {
		jdbcTemplate.update("""
				INSERT INTO oauth2_authorization
					(id, registered_client_id, principal_name, authorization_grant_type, authorized_scopes)
				VALUES (?, ?, ?, ?, ?)
				""", id, "it-client", principalName, "authorization_code", "openid");
	}

	private void insertConsent(String principalName) {
		jdbcTemplate.update("""
				INSERT INTO oauth2_authorization_consent (registered_client_id, principal_name, authorities)
				VALUES (?, ?, ?)
				""", "it-client", principalName, "SCOPE_openid");
	}

	private int countAuthorizations(String principalName) {
		return jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_authorization WHERE principal_name = ?",
				Integer.class, principalName);
	}

	private int countConsents(String principalName) {
		return jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_authorization_consent WHERE principal_name = ?",
				Integer.class, principalName);
	}
}
