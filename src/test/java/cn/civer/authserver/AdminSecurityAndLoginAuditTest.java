package cn.civer.authserver;

import cn.civer.authserver.entity.User;
import cn.civer.authserver.repository.AdminAuditLogRepository;
import cn.civer.authserver.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 覆盖：
 * 1. /admin/security 权限边界与私钥不出圈；
 * 2. 管理员登录写入 ADMIN_LOGIN 审计；
 * 3. 登录连续失败锁定写入 LOGIN_BLOCKED 审计。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
		"app.login-guard.max-attempts=2",
		"app.login-guard.ip-max-attempts=0"
})
class AdminSecurityAndLoginAuditTest {

	@Autowired
	private WebApplicationContext context;

	@Autowired
	private AdminAuditLogRepository auditRepository;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private PasswordEncoder passwordEncoder;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		this.mockMvc = MockMvcBuilders
				.webAppContextSetup(context)
				.apply(SecurityMockMvcConfigurers.springSecurity())
				.build();
	}

	@Test
	@DisplayName("普通用户访问 /admin/security 被拒绝")
	@WithMockUser(username = "plain-user", authorities = {"ROLE_USER"})
	void securityPageForbiddenForNormalUser() throws Exception {
		mockMvc.perform(get("/admin/security")).andExpect(status().isForbidden());
		mockMvc.perform(post("/admin/security/rotate-key").with(csrf())).andExpect(status().isForbidden());
	}

	@Test
	@DisplayName("管理员访问安全页可见密钥状态且不泄露私钥")
	@WithMockUser(username = "sec-admin", authorities = {"ROLE_ADMIN"})
	void securityPageRendersMetadataOnly() throws Exception {
		mockMvc.perform(get("/admin/security"))
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("ACTIVE")))
				.andExpect(content().string(not(containsString("BEGIN PRIVATE KEY"))));
	}

	@Test
	@Transactional
	@DisplayName("管理员登录成功写入 ADMIN_LOGIN 审计")
	void adminLoginWritesAuditLog() throws Exception {
		userRepository.save(new User("login-audit-admin", passwordEncoder.encode("secret-1234"), "ROLE_ADMIN"));

		mockMvc.perform(post("/login").with(csrf())
						.param("username", "login-audit-admin")
						.param("password", "secret-1234"))
				.andExpect(status().is3xxRedirection());

		var matches = auditRepository.findFilteredOrderByIdDesc("login-audit-admin", "ADMIN_LOGIN",
				"login-audit-admin", 0, 5);
		assertThat(matches).isNotEmpty();
	}

	@Test
	@Transactional
	@DisplayName("账号连续失败触发锁定时写入 LOGIN_BLOCKED 审计")
	void loginBlockedWritesAuditLog() throws Exception {
		userRepository.save(new User("block-audit-user", passwordEncoder.encode("secret-1234"), "ROLE_USER"));

		for (int i = 0; i < 2; i++) {
			mockMvc.perform(post("/login").with(csrf())
							.param("username", "block-audit-user")
							.param("password", "wrong-pass"))
					.andExpect(status().is3xxRedirection());
		}

		var matches = auditRepository.findFilteredOrderByIdDesc("system", "LOGIN_BLOCKED",
				"block-audit-user", 0, 5);
		assertThat(matches).isNotEmpty();
	}
}
