package cn.civer.authserver.handler;

import cn.civer.authserver.service.AuditService;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.SavedRequest;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 登录成功后：
 * 1. 若具备 ROLE_ADMIN 权限，写入 ADMIN_LOGIN 审计记录；
 * 2. 若保存的请求是 /error（或 /error?*），改为重定向到 /，避免出现“登录成功却跳到错误页”。
 */
@Component
public class LoginSuccessHandler extends SavedRequestAwareAuthenticationSuccessHandler {

	private static final String ADMIN_ROLE = "ROLE_ADMIN";

	/** 缓存对象是线程安全且可复用的，原先每次登录都 new 一个 */
	private final HttpSessionRequestCache requestCache = new HttpSessionRequestCache();
	private final AuditService auditService;

	public LoginSuccessHandler(AuditService auditService) {
		this.auditService = auditService;
	}

	@Override
	public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
			Authentication authentication) throws ServletException, IOException {
		if (isAdmin(authentication)) {
			auditService.recordSystem(authentication.getName(), AuditService.ADMIN_LOGIN,
					authentication.getName(), "form-login");
		}
		SavedRequest savedRequest = requestCache.getRequest(request, response);
		if (savedRequest != null) {
			String redirectUrl = savedRequest.getRedirectUrl();
			// 若保存的请求是 /error 或 /error?*，登录成功后直接回首页，避免误入错误页
			if (redirectUrl != null && (redirectUrl.contains("/error?") || redirectUrl.replaceFirst("\\?.*", "").endsWith("/error"))) {
				getRedirectStrategy().sendRedirect(request, response, "/");
				return;
			}
		}
		super.onAuthenticationSuccess(request, response, authentication);
	}

	private static boolean isAdmin(Authentication authentication) {
		if (authentication == null || authentication.getAuthorities() == null) {
			return false;
		}
		for (GrantedAuthority authority : authentication.getAuthorities()) {
			if (ADMIN_ROLE.equals(authority.getAuthority())) {
				return true;
			}
		}
		return false;
	}
}
