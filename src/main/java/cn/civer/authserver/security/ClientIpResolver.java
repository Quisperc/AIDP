package cn.civer.authserver.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;

/**
 * 解析客户端来源 IP。
 *
 * 安全原则：
 * - 不直接信任可被客户端伪造的 {@code X-Forwarded-For}（若反代使用默认
 *   {@code $proxy_add_x_forwarded_for} 追加模式，攻击者可每次伪造首地址绕过 IP 限流）。
 * - 优先使用经容器 {@code server.forward-headers-strategy=native} 解析后的
 *   {@link HttpServletRequest#getRemoteAddr()}。
 * - 仅当 {@code remoteAddr} 为回环/私网代理地址时，才回退读取由反代覆写的单值头 {@code X-Real-IP}
 *   （Nginx 侧须配置 {@code proxy_set_header X-Real-IP $remote_addr;}）。
 *
 * 仅用于审计留痕与宽松的 IP 速率兜底，不作鉴权依据。
 */
public final class ClientIpResolver {

	private static final int MAX_IP_LENGTH = 64;

	private ClientIpResolver() {
	}

	public static String resolve(HttpServletRequest request) {
		if (request == null) {
			return null;
		}
		String remoteAddr = request.getRemoteAddr();
		if (isLoopbackOrPrivate(remoteAddr)) {
			String realIp = sanitizeSingleIp(request.getHeader("X-Real-IP"));
			if (realIp != null) {
				return realIp;
			}
		}
		return truncate(remoteAddr);
	}

	private static String sanitizeSingleIp(String header) {
		if (!StringUtils.hasText(header)) {
			return null;
		}
		String trimmed = header.trim();
		// X-Real-IP 应为单值；含逗号或空白视作异常/多值头，忽略
		if (trimmed.indexOf(',') >= 0 || trimmed.indexOf(' ') >= 0
				|| trimmed.indexOf('\r') >= 0 || trimmed.indexOf('\n') >= 0) {
			return null;
		}
		return truncate(trimmed);
	}

	/** 仅做字面量前缀判断，避免触发 DNS 解析 */
	static boolean isLoopbackOrPrivate(String ip) {
		if (!StringUtils.hasText(ip)) {
			return false;
		}
		String s = ip.trim().toLowerCase();
		if (s.equals("::1") || s.equals("0:0:0:0:0:0:0:1")
				|| s.startsWith("fc") || s.startsWith("fd") || s.startsWith("fe80:")) {
			return true;
		}
		if (s.startsWith("127.") || s.startsWith("10.")
				|| s.startsWith("192.168.") || s.startsWith("169.254.")) {
			return true;
		}
		if (s.startsWith("172.")) {
			int secondDot = s.indexOf('.', 4);
			if (secondDot > 4) {
				try {
					int secondOctet = Integer.parseInt(s.substring(4, secondDot));
					return secondOctet >= 16 && secondOctet <= 31;
				} catch (NumberFormatException ignored) {
					return false;
				}
			}
		}
		return false;
	}

	private static String truncate(String value) {
		if (value == null) {
			return null;
		}
		return value.length() <= MAX_IP_LENGTH ? value : value.substring(0, MAX_IP_LENGTH);
	}
}
