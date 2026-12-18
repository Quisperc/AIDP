package cn.civer.authserver.controller;

import cn.civer.authserver.dto.PageResult;
import cn.civer.authserver.dto.UserResponse;
import cn.civer.authserver.exception.BusinessException;
import cn.civer.authserver.service.AuditService;
import cn.civer.authserver.service.UserAdminService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 管理台 · 用户管理（服务端渲染）。
 *
 * 形状是标准的 PRG：GET 出页面，POST 做事，然后 302 回列表，
 * 避免刷新重复提交。失败不抛到错误页，而是把消息塞进 flash 回到原页面——
 * 管理员填错一个用户名字就被整页错误打断，体验很差。
 *
 * 权限在 SecurityConfig 里按 /admin/** 统一要求 ROLE_ADMIN，
 * 方法上不再逐个加 @PreAuthorize（那是 REST 时代为 URL 粒度不足做的补偿）。
 *
 * 每个写操作都写一条审计（AuditService）：留痕由服务端强制，不依赖前端埋点。
 */
@Controller
@RequestMapping("/admin/users")
public class AdminUserController {

	private final UserAdminService userAdminService;
	private final AuditService auditService;

	public AdminUserController(UserAdminService userAdminService, AuditService auditService) {
		this.userAdminService = userAdminService;
		this.auditService = auditService;
	}

	@GetMapping
	public String list(@RequestParam(defaultValue = "0") int page,
			@RequestParam(required = false) String q,
			@RequestParam(required = false) String enabled,
			@RequestParam(required = false) String role,
			Model model) {
		Boolean enabledFilter = parseEnabled(enabled);
		String roleFilter = StringUtils.hasText(role) ? role.trim() : null;
		String queryFilter = StringUtils.hasText(q) ? q.trim() : null;
		PageResult<UserResponse> pager = userAdminService.listUsers(
				queryFilter, enabledFilter, roleFilter, page, PageResult.DEFAULT_SIZE);
		model.addAttribute("pager", pager);
		model.addAttribute("users", pager.items());
		model.addAttribute("q", queryFilter);
		model.addAttribute("enabled", enabledFilter == null ? "" : enabledFilter.toString());
		model.addAttribute("role", roleFilter == null ? "" : roleFilter);
		model.addAttribute("prevUrl", pagerUrl(pager.page() - 1, queryFilter, enabledFilter, roleFilter));
		model.addAttribute("nextUrl", pagerUrl(pager.page() + 1, queryFilter, enabledFilter, roleFilter));
		model.addAttribute("active", "users");
		return "admin/users";
	}

	private static Boolean parseEnabled(String value) {
		if ("true".equalsIgnoreCase(value)) {
			return Boolean.TRUE;
		}
		if ("false".equalsIgnoreCase(value)) {
			return Boolean.FALSE;
		}
		return null;
	}

	private static String pagerUrl(int page, String q, Boolean enabled, String role) {
		UriComponentsBuilder builder = UriComponentsBuilder.fromPath("/admin/users")
				.queryParam("page", page);
		if (q != null) {
			builder.queryParam("q", q);
		}
		if (enabled != null) {
			builder.queryParam("enabled", enabled);
		}
		if (role != null) {
			builder.queryParam("role", role);
		}
		return builder.toUriString();
	}

	@GetMapping("/new")
	public String newForm(Model model) {
		model.addAttribute("active", "users");
		model.addAttribute("actionPath", "/admin/users");
		return "admin/user-form";
	}

	@PostMapping
	public String create(@RequestParam String username,
			@RequestParam String password,
			@RequestParam(defaultValue = "ROLE_USER") String role,
			@RequestParam(required = false) String email,
			@RequestParam(required = false) String nickname,
			RedirectAttributes ra) {
		try {
			userAdminService.create(username, password, role, email, nickname);
			auditService.record(AuditService.USER_CREATE, username.trim(), "role=" + role);
			ra.addFlashAttribute("ok", "已创建用户「" + username.trim() + "」");
		} catch (BusinessException e) {
			ra.addFlashAttribute("error", e.getMessage());
			ra.addFlashAttribute("username", username);
			ra.addFlashAttribute("role", role);
			ra.addFlashAttribute("email", email);
			ra.addFlashAttribute("nickname", nickname);
		}
		return "redirect:/admin/users";
	}

	@GetMapping("/{id}/edit")
	public String editForm(@PathVariable Long id, Model model, RedirectAttributes ra) {
		try {
			model.addAttribute("user", userAdminService.get(id));
			model.addAttribute("active", "users");
			model.addAttribute("actionPath", "/admin/users/" + id);
			return "admin/user-form";
		} catch (BusinessException e) {
			ra.addFlashAttribute("error", e.getMessage());
			return "redirect:/admin/users";
		}
	}

	@PostMapping("/{id}")
	public String update(@PathVariable Long id,
			@RequestParam(defaultValue = "ROLE_USER") String role,
			@RequestParam(defaultValue = "false") boolean enabled,
			@RequestParam(required = false) String password,
			@RequestParam(required = false) String email,
			@RequestParam(required = false) String nickname,
			RedirectAttributes ra) {
		try {
			userAdminService.update(id, role, enabled, password, email, nickname);
			auditService.record(AuditService.USER_UPDATE, "id=" + id,
					"role=" + role + ", enabled=" + enabled
							+ ", passwordReset=" + (password != null && !password.isBlank()));
			ra.addFlashAttribute("ok", "已保存");
		} catch (BusinessException e) {
			ra.addFlashAttribute("error", e.getMessage());
		}
		return "redirect:/admin/users";
	}

	@PostMapping("/{id}/delete")
	public String disable(@PathVariable Long id, RedirectAttributes ra) {
		try {
			userAdminService.disable(id);
			auditService.record(AuditService.USER_DISABLE, "id=" + id, "reason=admin-console");
			ra.addFlashAttribute("ok", "已停用该用户（保留授权记录，可再次启用）");
		} catch (BusinessException e) {
			ra.addFlashAttribute("error", e.getMessage());
		}
		return "redirect:/admin/users";
	}
}
