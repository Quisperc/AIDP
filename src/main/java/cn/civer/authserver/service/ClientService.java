package cn.civer.authserver.service;

import cn.civer.authserver.dto.ClientDto;
import cn.civer.authserver.dto.ClientSummaryDto;
import cn.civer.authserver.dto.PageResult;
import cn.civer.authserver.exception.BusinessException;
import cn.civer.authserver.repository.ClientQueryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * 客户端（RegisteredClient）业务逻辑。
 *
 * 支持按客户端覆写：requirePkce（默认 true）、requireConsent（默认 true）、
 * accessTokenTtlMinutes（默认读全局配置）、enableClientCredentials（默认 false）。
 */
@Service
public class ClientService {

	private static final Logger log = LoggerFactory.getLogger(ClientService.class);
	private static final int MIN_TTL_MINUTES = 1;
	private static final int MAX_TTL_MINUTES = 60 * 24 * 30; // 30 天

	private final RegisteredClientRepository registeredClientRepository;
	private final ClientQueryRepository clientQueryRepository;
	private final PasswordEncoder passwordEncoder;
	private final Duration accessTokenTtl;

	public ClientService(RegisteredClientRepository registeredClientRepository,
			ClientQueryRepository clientQueryRepository,
			PasswordEncoder passwordEncoder,
			@Value("${app.auth.access-token-time-to-live:30m}") Duration accessTokenTtl) {
		this.registeredClientRepository = registeredClientRepository;
		this.clientQueryRepository = clientQueryRepository;
		this.passwordEncoder = passwordEncoder;
		this.accessTokenTtl = accessTokenTtl;
	}

	public PageResult<ClientSummaryDto> listClients(int page, int size) {
		return clientQueryRepository.findSummaries(page, size);
	}

	public ClientSummaryDto getClient(String clientId) {
		RegisteredClient client = registeredClientRepository.findByClientId(clientId);
		if (client == null) {
			throw BusinessException.notFound("客户端不存在: " + clientId);
		}
		return toSummary(client);
	}

	public long defaultAccessTokenTtlMinutes() {
		return Math.max(MIN_TTL_MINUTES, accessTokenTtl.toMinutes());
	}

	@Transactional
	public void register(ClientDto dto) {
		if (!StringUtils.hasText(dto.clientId()) || !StringUtils.hasText(dto.clientSecret())) {
			throw BusinessException.badRequest("Client ID 与 Client Secret 均不能为空。");
		}
		if (registeredClientRepository.findByClientId(dto.clientId()) != null) {
			throw BusinessException.conflict("Client ID 已被使用: " + dto.clientId());
		}
		boolean requirePkce = dto.requirePkce() == null || dto.requirePkce();
		boolean requireConsent = dto.requireConsent() == null || dto.requireConsent();
		boolean enableClientCredentials = Boolean.TRUE.equals(dto.enableClientCredentials());
		List<String> redirectUris = parseRedirectUris(dto.redirectUri());
		if (redirectUris.isEmpty() && !enableClientCredentials) {
			throw BusinessException.badRequest("至少需要一个 redirect_uri（或启用 client_credentials 供纯 M2M 服务使用）。");
		}
		boolean includeAuthCodeGrants = !redirectUris.isEmpty();
		Duration tokenTtl = resolveTtl(dto.accessTokenTtlMinutes(), accessTokenTtl);

		RegisteredClient.Builder builder = baseBuilder(UUID.randomUUID().toString(), dto.clientId(),
				passwordEncoder.encode(dto.clientSecret()), displayName(dto),
				includeAuthCodeGrants, enableClientCredentials)
				.clientSettings(clientSettings(requirePkce, requireConsent))
				.tokenSettings(tokenSettings(tokenTtl));
		redirectUris.forEach(builder::redirectUri);
		if (StringUtils.hasText(dto.postLogoutRedirectUri())) {
			builder.postLogoutRedirectUri(dto.postLogoutRedirectUri().trim());
		}
		registeredClientRepository.save(builder.build());

		log.info("[clients] registered: clientId={}, pkce={}, consent={}, ttlMinutes={}, clientCredentials={}",
				dto.clientId(), requirePkce, requireConsent, tokenTtl.toMinutes(), enableClientCredentials);
	}

	@Transactional
	public void update(String clientId, ClientDto dto) {
		RegisteredClient existing = registeredClientRepository.findByClientId(clientId);
		if (existing == null) {
			throw BusinessException.notFound("客户端不存在: " + clientId);
		}
		boolean pkce = dto.requirePkce() != null
				? dto.requirePkce()
				: existing.getClientSettings().isRequireProofKey();
		boolean consent = dto.requireConsent() != null
				? dto.requireConsent()
				: existing.getClientSettings().isRequireAuthorizationConsent();
		boolean enableClientCredentials = dto.enableClientCredentials() != null
				? dto.enableClientCredentials()
				: existing.getAuthorizationGrantTypes().contains(AuthorizationGrantType.CLIENT_CREDENTIALS);
		List<String> redirectUris = parseRedirectUris(dto.redirectUri());
		if (redirectUris.isEmpty()) {
			if (existing.getRedirectUris() != null && !existing.getRedirectUris().isEmpty()) {
				redirectUris = existing.getRedirectUris().stream().toList();
			} else if (!enableClientCredentials) {
				throw BusinessException.badRequest("至少需要一个 redirect_uri（或启用 client_credentials 供纯 M2M 服务使用）。");
			}
		}
		boolean includeAuthCodeGrants = !redirectUris.isEmpty();
		Duration existingTtl = existing.getTokenSettings().getAccessTokenTimeToLive();
		Duration tokenTtl = resolveTtl(dto.accessTokenTtlMinutes(), existingTtl != null ? existingTtl : accessTokenTtl);

		String secret = StringUtils.hasText(dto.clientSecret())
				? passwordEncoder.encode(dto.clientSecret())
				: existing.getClientSecret();
		String name = StringUtils.hasText(dto.clientName()) ? dto.clientName() : existing.getClientName();

		RegisteredClient.Builder builder = baseBuilder(existing.getId(), existing.getClientId(), secret, name,
				includeAuthCodeGrants, enableClientCredentials)
				.clientSettings(clientSettings(pkce, consent))
				.tokenSettings(tokenSettings(tokenTtl));
		redirectUris.forEach(builder::redirectUri);
		List<String> postLogoutUris = StringUtils.hasText(dto.postLogoutRedirectUri())
				? List.of(dto.postLogoutRedirectUri().trim())
				: new ArrayList<>(existing.getPostLogoutRedirectUris());
		postLogoutUris.stream()
				.filter(StringUtils::hasText)
				.forEach(builder::postLogoutRedirectUri);

		registeredClientRepository.save(builder.build());
		log.info("[clients] updated: clientId={}, pkce={}, consent={}, ttlMinutes={}, clientCredentials={}",
				clientId, pkce, consent, tokenTtl.toMinutes(), enableClientCredentials);
	}

	@Transactional
	public void delete(String clientId) {
		RegisteredClient client = registeredClientRepository.findByClientId(clientId);
		if (client == null) {
			throw BusinessException.notFound("客户端不存在: " + clientId);
		}
		clientQueryRepository.deleteCascade(client.getId());
		log.info("[clients] deleted: clientId={}", clientId);
	}

	private RegisteredClient.Builder baseBuilder(String id, String clientId, String clientSecret, String clientName,
			boolean includeAuthCodeGrants, boolean enableClientCredentials) {
		RegisteredClient.Builder builder = RegisteredClient.withId(id)
				.clientId(clientId)
				.clientSecret(clientSecret)
				.clientName(clientName)
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
				.scope(OidcScopes.OPENID)
				.scope(OidcScopes.PROFILE)
				.scope(OidcScopes.EMAIL);
		if (includeAuthCodeGrants) {
			builder.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
					.authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN);
		}
		if (enableClientCredentials) {
			builder.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS);
		}
		return builder;
	}

	private static Duration resolveTtl(Integer requestedMinutes, Duration fallback) {
		if (requestedMinutes == null) {
			return fallback;
		}
		if (requestedMinutes < MIN_TTL_MINUTES || requestedMinutes > MAX_TTL_MINUTES) {
			throw BusinessException.badRequest(
					"Access Token 有效期必须在 " + MIN_TTL_MINUTES + " 到 " + MAX_TTL_MINUTES + " 分钟之间。");
		}
		return Duration.ofMinutes(requestedMinutes);
	}

	private static String displayName(ClientDto dto) {
		return StringUtils.hasText(dto.clientName()) ? dto.clientName().trim() : dto.clientId().trim();
	}

	private ClientSettings clientSettings(boolean requirePkce, boolean requireConsent) {
		return ClientSettings.builder()
				.requireAuthorizationConsent(requireConsent)
				.requireProofKey(requirePkce)
				.build();
	}

	private TokenSettings tokenSettings(Duration ttl) {
		return TokenSettings.builder().accessTokenTimeToLive(ttl).build();
	}

	private ClientSummaryDto toSummary(RegisteredClient client) {
		Duration ttl = client.getTokenSettings().getAccessTokenTimeToLive();
		return new ClientSummaryDto(
				client.getId(),
				client.getClientId(),
				client.getClientName(),
				client.getRedirectUris() != null && !client.getRedirectUris().isEmpty()
						? String.join(",", client.getRedirectUris())
						: "",
				client.getPostLogoutRedirectUris() != null && !client.getPostLogoutRedirectUris().isEmpty()
						? client.getPostLogoutRedirectUris().iterator().next()
						: null,
				client.getClientSettings().isRequireProofKey(),
				client.getClientSettings().isRequireAuthorizationConsent(),
				ttl == null ? null : ttl.toMinutes(),
				client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.CLIENT_CREDENTIALS));
	}

	private static List<String> parseRedirectUris(String value) {
		if (value == null || value.isBlank()) {
			return List.of();
		}
		return Arrays.stream(value.split(","))
				.map(String::trim)
				.filter(s -> !s.isEmpty())
				.toList();
	}
}
