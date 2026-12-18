package cn.civer.authserver.service;

import cn.civer.authserver.exception.BusinessException;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;

/**
 * 统一密码策略：账号自助（AccountService）与管理台（UserAdminService）共用同一套规则。
 *
 * - 最小长度 8 位：避免弱口令；
 * - 最大 72 字节（UTF-8）：BCrypt 仅处理前 72 字节，超过会静默截断，显式拒绝更安全。
 */
public final class PasswordPolicy {

	public static final int MIN_LENGTH = 8;
	public static final int MAX_UTF8_BYTES = 72;

	private PasswordPolicy() {
	}

	public static void requireValid(String rawPassword) {
		if (!StringUtils.hasText(rawPassword) || rawPassword.length() < MIN_LENGTH) {
			throw BusinessException.badRequest("密码至少需要 " + MIN_LENGTH + " 位。");
		}
		if (rawPassword.getBytes(StandardCharsets.UTF_8).length > MAX_UTF8_BYTES) {
			throw BusinessException.badRequest("密码长度不能超过 " + MAX_UTF8_BYTES + " 字节。");
		}
	}
}
