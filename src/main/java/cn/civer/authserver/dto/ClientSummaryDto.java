package cn.civer.authserver.dto;

/**
 * 客户端列表项与详情响应体，不含 clientSecret。
 */
public record ClientSummaryDto(
		String id,
		String clientId,
		String clientName,
		String redirectUri,
		String postLogoutRedirectUri,
		boolean requirePkce,
		boolean requireConsent,
		Long accessTokenTtlMinutes,
		boolean enableClientCredentials) {
}
