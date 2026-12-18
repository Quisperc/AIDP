package cn.civer.authserver.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;

/**
 * 解析客户端来源 IP。
 *
 * 反代（Nginx / 1Panel）后 remoteAddr 恒为网关地址，优先取 X-Forwarded-For 的第一个地址
 * （最靠近客户端），否则回退到 remoteAddr。仅用于审计留痕与宽松的 IP 速率兜底，不作鉴权依据。
 */
public final class ClientIpResolver {

	private static final int MAX_IP_LENGTH = 64;

	private ClientIpResolver() {
	}

	public static String resolve(HttpServletRequest request) {
		if (request == null) {
			return null;
		}
		String forwarded = request.getHeader("X-Forwarded-For");
		if (StringUtils.hasText(forwarded)) {
			String first = forwarded.split(",")[0].trim();
			if (StringUtils.hasText(first)) {
				return truncate(first);
			}
		}
		return truncate(request.getRemoteAddr());
	}

	private static String truncate(String value) {
		if (value == null) {
			return null;
		}
		return value.length() <= MAX_IP_LENGTH ? value : value.substring(0, MAX_IP_LENGTH);
	}
}
