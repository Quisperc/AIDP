package cn.civer.authserver.controller;

import cn.civer.authserver.exception.BusinessException;
import cn.civer.authserver.security.SigningKeyStore;
import cn.civer.authserver.service.AuditService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 管理台 · 安全与签名密钥轮换（仅 ROLE_ADMIN，由 SecurityConfig 统一拦截）。
 *
 * 页面仅展示密钥元数据（kid、状态、激活时间、宽限期过期时间），绝不暴露任何私钥内容。
 */
@Controller
@RequestMapping("/admin/security")
public class AdminSecurityController {

	private static final int MIN_GRACE_HOURS = 1;
	private static final int MAX_GRACE_HOURS = 24 * 30;
	private static final DateTimeFormatter TIME_FORMAT =
			DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

	private final SigningKeyStore signingKeyStore;
	private final AuditService auditService;

	public AdminSecurityController(SigningKeyStore signingKeyStore, AuditService auditService) {
		this.signingKeyStore = signingKeyStore;
		this.auditService = auditService;
	}

	public record KeyView(String keyId, String status, String activatedAt, String expiresAt) {
	}

	@GetMapping
	public String index(Model model) {
		List<KeyView> keys = signingKeyStore.loadActiveAndVerifyKeys().stream()
				.map(k -> new KeyView(
						k.keyId(),
						k.status(),
						k.activatedAt() == null ? "—" : TIME_FORMAT.format(k.activatedAt()),
						k.expiresAt() == null ? "—" : TIME_FORMAT.format(k.expiresAt())))
				.toList();
		model.addAttribute("keys", keys);
		model.addAttribute("active", "security");
		return "admin/security";
	}

	@PostMapping("/rotate-key")
	public String rotateKey(@RequestParam(defaultValue = "24") int graceHours, RedirectAttributes ra) {
		try {
			if (graceHours < MIN_GRACE_HOURS || graceHours > MAX_GRACE_HOURS) {
				throw BusinessException.badRequest(
						"宽限期必须在 " + MIN_GRACE_HOURS + " 到 " + MAX_GRACE_HOURS + " 小时之间。");
			}
			SigningKeyStore.StoredKey rotated = signingKeyStore.rotateKey(Duration.ofHours(graceHours));
			auditService.record(AuditService.SIGNING_KEY_ROTATE, rotated.keyId(),
					"graceHours=" + graceHours);
			ra.addFlashAttribute("ok",
					"已生成新签名密钥（kid=" + rotated.keyId() + "），旧公钥将在 " + graceHours + " 小时后自动过期。");
		} catch (BusinessException e) {
			ra.addFlashAttribute("error", e.getMessage());
		}
		return "redirect:/admin/security";
	}
}
