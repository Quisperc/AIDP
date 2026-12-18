package cn.civer.authserver.config;

import cn.civer.authserver.entity.User;
import cn.civer.authserver.repository.UserRepository;
import cn.civer.authserver.security.SigningKeyStore;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.StandardClaimNames;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.util.StringUtils;

import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 令牌相关装配：动态 JWKSource（支持双密钥平滑轮换）、授权服务器设置、JWT 自定义 claim。
 *
 * 密钥的读写与 PEM 编解码在 {@link SigningKeyStore}，这里只做装配：
 * - 唯一的 ACTIVE 密钥携带私钥，用于签发 JWT；
 * - 未过期的 VERIFY_ONLY 密钥仅携带公钥，随 /oauth2/jwks 暴露给下游继续验签；
 * - 本地缓存 60 秒，且在同实例调用 rotateKey() 后通过版本号立即失效刷新。
 *
 * @DependsOn("flyway")：jwkSource 会查 oauth2_signing_key，必须等 Flyway 建好表。
 */
@Configuration
@DependsOn("flyway")
public class TokenConfig {

	private static final long JWK_CACHE_TTL_MILLIS = 60_000L;

	private final SigningKeyStore signingKeyStore;
	private final UserRepository userRepository;

	@Value("${spring.security.oauth2.authorizationserver.issuer:${app.base-url:}}")
	private String issuer;

	public TokenConfig(SigningKeyStore signingKeyStore, UserRepository userRepository) {
		this.signingKeyStore = signingKeyStore;
		this.userRepository = userRepository;
	}

	@Bean
	public JWKSource<SecurityContext> jwkSource() {
		// 启动即加载/初始化，保持「启动期失败早暴露」的行为
		RotatingJWKSource source = new RotatingJWKSource(signingKeyStore, JWK_CACHE_TTL_MILLIS);
		source.refreshNow();
		return source;
	}

	/**
	 * 双密钥平滑轮换期间 JWKSet 同时包含新 ACTIVE（含私钥）与旧 VERIFY_ONLY（仅公钥）。
	 * Spring Security 的 NimbusJwtEncoder 默认要求算法匹配结果唯一，故显式选择唯一带私钥的密钥签发。
	 */
	@Bean
	public JwtEncoder jwtEncoder(JWKSource<SecurityContext> jwkSource) {
		NimbusJwtEncoder encoder = new NimbusJwtEncoder(jwkSource);
		encoder.setJwkSelector(jwks -> jwks.stream()
				.filter(JWK::isPrivate)
				.findFirst()
				.orElse(null));
		return encoder;
	}

	@Bean
	public AuthorizationServerSettings authorizationServerSettings() {
		var builder = AuthorizationServerSettings.builder();
		if (issuer != null && !issuer.isBlank()) {
			builder.issuer(issuer);
		}
		return builder.build();
	}

	@Bean
	public OAuth2TokenCustomizer<JwtEncodingContext> jwtTokenCustomizer() {
		return context -> {
			Object principal = context.getPrincipal().getPrincipal();

			// roles 沿用原语义，对 access token 与 id token 都有效
			if (principal instanceof UserDetails user) {
				Set<String> authorities = user.getAuthorities().stream()
						.map(GrantedAuthority::getAuthority)
						.collect(Collectors.toSet());
				context.getClaims().claim("roles", authorities);
			}

			if (!OidcParameterNames.ID_TOKEN.equals(context.getTokenType().getValue())) {
				return;
			}

			Optional<User> account = userRepository.findByUsername(context.getPrincipal().getName());
			if (account.isEmpty()) {
				return;
			}
			User user = account.get();

			// 覆写框架默认填入的 username，改用永不变的主体标识
			if (StringUtils.hasText(user.getPublicId())) {
				context.getClaims().subject(user.getPublicId());
			}

			Set<String> scopes = context.getAuthorizedScopes();
			if (scopes == null) {
				return;
			}
			if (scopes.contains(OidcScopes.EMAIL) && StringUtils.hasText(user.getEmail())) {
				context.getClaims()
						.claim(StandardClaimNames.EMAIL, user.getEmail())
						// 自助填写的邮箱未经验证，绝不能声明为已验证：
						// 下游若拿 email_verified 做账号合并会造成账号接管。
						.claim(StandardClaimNames.EMAIL_VERIFIED, user.isEmailVerified());
			}
			if (scopes.contains(OidcScopes.PROFILE)) {
				String nickname = StringUtils.hasText(user.getNickname())
						? user.getNickname() : user.getUsername();
				context.getClaims()
						.claim(StandardClaimNames.NICKNAME, nickname)
						.claim(StandardClaimNames.PREFERRED_USERNAME, user.getUsername());
			}
		};
	}

	/** 带轻量 TTL 缓存与版本号即时刷新的动态 JWKSource。 */
	static final class RotatingJWKSource implements JWKSource<SecurityContext> {

		private final SigningKeyStore signingKeyStore;
		private final long cacheTtlMillis;
		private volatile CachedJwkSet cached;

		RotatingJWKSource(SigningKeyStore signingKeyStore, long cacheTtlMillis) {
			this.signingKeyStore = signingKeyStore;
			this.cacheTtlMillis = cacheTtlMillis;
		}

		@Override
		public List<JWK> get(JWKSelector jwkSelector, SecurityContext context) {
			return jwkSelector.select(currentJwkSet());
		}

		private JWKSet currentJwkSet() {
			long now = System.currentTimeMillis();
			long storeVersion = signingKeyStore.getVersion();
			CachedJwkSet snapshot = this.cached;
			if (snapshot != null && snapshot.version() == storeVersion
					&& now - snapshot.loadedAtMillis() < cacheTtlMillis) {
				return snapshot.jwkSet();
			}
			return refreshNow();
		}

		synchronized JWKSet refreshNow() {
			long storeVersion = signingKeyStore.getVersion();
			long now = System.currentTimeMillis();
			List<SigningKeyStore.StoredKey> keys = signingKeyStore.loadActiveAndVerifyKeys();
			List<JWK> jwks = new ArrayList<>(keys.size());
			boolean privateAssigned = false;
			for (SigningKeyStore.StoredKey key : keys) {
				RSAKey.Builder builder = new RSAKey.Builder((RSAPublicKey) key.keyPair().getPublic())
						.keyID(key.keyId());
				// 仅首个 ACTIVE 密钥附带私钥，避免出现多把签名私钥导致 NimbusJwtEncoder 报错
				if (!privateAssigned && key.isActive() && key.keyPair().getPrivate() != null) {
					builder.privateKey((RSAPrivateKey) key.keyPair().getPrivate());
					privateAssigned = true;
				}
				jwks.add(builder.build());
			}
			JWKSet jwkSet = new JWKSet(jwks);
			this.cached = new CachedJwkSet(jwkSet, signingKeyStore.getVersion(), now);
			if (storeVersion != this.cached.version()) {
				// 初始化期间发生了并发写入，保持最新版本号
				return jwkSet;
			}
			return jwkSet;
		}

		private record CachedJwkSet(JWKSet jwkSet, long version, long loadedAtMillis) {
		}
	}
}
