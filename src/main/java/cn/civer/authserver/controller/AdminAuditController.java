package cn.civer.authserver.controller;

import cn.civer.authserver.dto.PageResult;
import cn.civer.authserver.dto.AuditView;
import cn.civer.authserver.service.AuditService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 管理台 · 操作审计。
 *
 * 只读页面：审计记录不提供编辑与删除入口（否则「留痕」这件事就没有意义）。
 * 时间按服务器时区展示，库里统一存 UTC。
 */
@Controller
@RequestMapping("/admin/audit")
public class AdminAuditController {

	private final AuditService auditService;

	public AdminAuditController(AuditService auditService) {
		this.auditService = auditService;
	}

	@GetMapping
	public String list(@RequestParam(defaultValue = "0") int page,
			@RequestParam(required = false) String actor,
			@RequestParam(required = false) String action,
			@RequestParam(required = false) String target,
			Model model) {
		String actorFilter = StringUtils.hasText(actor) ? actor.trim() : null;
		String actionFilter = StringUtils.hasText(action) ? action.trim() : null;
		String targetFilter = StringUtils.hasText(target) ? target.trim() : null;
		PageResult<AuditView> pager = auditService.list(
				actorFilter, actionFilter, targetFilter, page, PageResult.DEFAULT_SIZE);
		model.addAttribute("pager", pager);
		model.addAttribute("logs", pager.items());
		model.addAttribute("actor", actorFilter);
		model.addAttribute("action", actionFilter == null ? "" : actionFilter);
		model.addAttribute("target", targetFilter);
		model.addAttribute("actionOptions", auditService.knownActions());
		model.addAttribute("prevUrl", pagerUrl(pager.page() - 1, actorFilter, actionFilter, targetFilter));
		model.addAttribute("nextUrl", pagerUrl(pager.page() + 1, actorFilter, actionFilter, targetFilter));
		model.addAttribute("active", "audit");
		return "admin/audit";
	}

	private static String pagerUrl(int page, String actor, String action, String target) {
		UriComponentsBuilder builder = UriComponentsBuilder.fromPath("/admin/audit")
				.queryParam("page", page);
		if (actor != null) {
			builder.queryParam("actor", actor);
		}
		if (action != null) {
			builder.queryParam("action", action);
		}
		if (target != null) {
			builder.queryParam("target", target);
		}
		return builder.toUriString();
	}
}
