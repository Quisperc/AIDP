package cn.civer.authserver.dto;

/**
 * 客户端新增/修改的入参（管理台表单构造，不再经过 JSON 绑定）。
 *
 * 布尔字段为 null 时：注册按安全默认值（requirePkce=true, requireConsent=true,
 * enableClientCredentials=false），更新则沿用该客户端原值。
 * accessTokenTtlMinutes 为 null 时：注册用全局默认有效期，更新则沿用原值。
 */
public record ClientDto(
		String clientId,
		String clientSecret,
		String redirectUri,
		String postLogoutRedirectUri,
		String clientName,
		Boolean requirePkce,
		Boolean requireConsent,
		Integer accessTokenTtlMinutes,
		Boolean enableClientCredentials) {

	/** 兼容旧 6 参构造器（新选项按 null 默认语义处理） */
	public ClientDto(String clientId, String clientSecret, String redirectUri,
			String postLogoutRedirectUri, String clientName, Boolean requirePkce) {
		this(clientId, clientSecret, redirectUri, postLogoutRedirectUri, clientName,
				requirePkce, null, null, null);
	}
}
