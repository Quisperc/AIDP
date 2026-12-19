package cn.civer.authserver;

import cn.civer.authserver.config.TokenConfig;
import cn.civer.authserver.repository.UserRepository;
import cn.civer.authserver.security.SigningKeyStore;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 签名密钥持久化与双密钥平滑轮换回归测试。
 */
@ActiveProfiles("test")
@SpringBootTest
class SigningKeyPersistenceTest {

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private JWKSource<SecurityContext> jwkSource;

	@Autowired
	private SigningKeyStore signingKeyStore;

	@Autowired
	private UserRepository userRepository;

	@Test
	@DisplayName("重启后复用同一把签名密钥（kid 不变）")
	void keyIsReusedAfterRestart() throws Exception {
		String kidBefore = firstKeyId(jwkSource);

		// 模拟重启：新的装配实例，同一份数据库
		TokenConfig restarted = new TokenConfig(
				new SigningKeyStore(jdbcTemplate, "primary"), userRepository);
		String kidAfter = firstKeyId(restarted.jwkSource());

		assertEquals(kidBefore, kidAfter,
				"重启后 kid 变了，说明密钥没有真正持久化，已签发令牌会全部失效");
	}

	@Test
	@DisplayName("密钥确实写入了 oauth2_signing_key 表")
	void keyIsPersistedInDatabase() {
		Integer count = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_signing_key WHERE id = ?", Integer.class, "primary");
		assertEquals(1, count, "库里应恰好有一条 primary 签名密钥");

		String publicPem = jdbcTemplate.queryForObject(
				"SELECT public_key FROM oauth2_signing_key WHERE id = ?", String.class, "primary");
		assertFalse(publicPem.isBlank());
	}

	@Test
	@DisplayName("重复启动不会产生多条密钥记录")
	void repeatedStartupDoesNotDuplicateKeys() {
		new TokenConfig(new SigningKeyStore(jdbcTemplate, "primary"), userRepository).jwkSource();
		new TokenConfig(new SigningKeyStore(jdbcTemplate, "primary"), userRepository).jwkSource();

		Integer count = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_signing_key WHERE id = ?", Integer.class, "primary");
		assertEquals(1, count, "多次启动后仍应只有一条密钥");
	}

	@Test
	@Transactional
	@DisplayName("双密钥平滑轮换：新旧 kid 并存、新签发用新 kid、旧令牌可验签、过期后旧公钥自动移除")
	void keyRotationSupportsGracePeriodAndExpiry() throws Exception {
		// 使用独立 SigningKeyStore + TokenConfig 实例验证，避免事务回滚后污染单例 jwkSource 缓存
		SigningKeyStore isolatedStore = new SigningKeyStore(jdbcTemplate, "primary");
		TokenConfig isolatedConfig = new TokenConfig(isolatedStore, userRepository);
		JWKSource<SecurityContext> isolatedSource = isolatedConfig.jwkSource();
		JwtEncoder encoder = isolatedConfig.jwtEncoder(isolatedSource);

		Instant now = Instant.now();
		Jwt oldJwt = encoder.encode(JwtEncoderParameters.from(
				JwtClaimsSet.builder()
						.issuer("https://idp.example.com")
						.subject("user-1")
						.issuedAt(now)
						.expiresAt(now.plusSeconds(300))
						.build()));
		String oldKid = oldJwt.getHeaders().get("kid").toString();

		// 触发轮换
		SigningKeyStore.StoredKey rotated = isolatedStore.rotateKey(Duration.ofHours(24));
		String newKid = rotated.keyId();
		assertThat(newKid).isNotEqualTo(oldKid);

		List<JWK> jwksAfterRotate = allKeys(isolatedSource);
		assertThat(jwksAfterRotate).extracting(JWK::getKeyID).containsExactly(newKid, oldKid);
		// 只有新 ACTIVE 密钥带私钥，旧 VERIFY_ONLY 仅含公钥
		assertThat(jwksAfterRotate.get(0).isPrivate()).isTrue();
		assertThat(jwksAfterRotate.get(1).isPrivate()).isFalse();

		// 新签发令牌必须使用新 kid
		Jwt newJwt = encoder.encode(JwtEncoderParameters.from(
				JwtClaimsSet.builder()
						.issuer("https://idp.example.com")
						.subject("user-1")
						.issuedAt(now)
						.expiresAt(now.plusSeconds(300))
						.build()));
		assertThat(newJwt.getHeaders().get("kid").toString()).isEqualTo(newKid);

		// 旧令牌仍可通过新旧并存的 JWKS 验签
		NimbusJwtDecoder oldDecoder = NimbusJwtDecoder
				.withPublicKey(jwksAfterRotate.get(1).toRSAKey().toRSAPublicKey()).build();
		assertThat(oldDecoder.decode(oldJwt.getTokenValue()).getSubject()).isEqualTo("user-1");

		// 模拟宽限期已过：刷新后旧公钥应从 JWKS 中移除
		jdbcTemplate.update(
				"UPDATE oauth2_signing_key SET expires_at = ? WHERE key_id = ?",
				Timestamp.from(now.minusSeconds(10)), oldKid);
		TokenConfig afterExpiry = new TokenConfig(isolatedStore, userRepository);
		List<JWK> jwksAfterExpiry = allKeys(afterExpiry.jwkSource());
		assertThat(jwksAfterExpiry).extracting(JWK::getKeyID).containsExactly(newKid);

		// 模拟定时清理删除最初的 primary 行后再次重启加载：不应创建第二条 ACTIVE 密钥
		jdbcTemplate.update("DELETE FROM oauth2_signing_key WHERE status = 'VERIFY_ONLY' AND key_id = ?", oldKid);
		List<SigningKeyStore.StoredKey> reloaded = new SigningKeyStore(jdbcTemplate, "primary")
				.loadActiveAndVerifyKeys();
		assertThat(reloaded).hasSize(1);
		assertThat(reloaded.get(0).keyId()).isEqualTo(newKid);
		assertThat(reloaded.get(0).isActive()).isTrue();
		Integer activeCount = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_signing_key WHERE status = 'ACTIVE'", Integer.class);
		assertEquals(1, activeCount, "清理旧 primary 后重新初始化仍应仅有一条 ACTIVE 密钥");
	}

	private static String firstKeyId(JWKSource<SecurityContext> source) throws Exception {
		List<JWK> keys = allKeys(source);
		assertFalse(keys.isEmpty(), "JWKSet 不应为空");
		return keys.get(0).getKeyID();
	}

	private static List<JWK> allKeys(JWKSource<SecurityContext> source) throws Exception {
		return source.get(new JWKSelector(new JWKMatcher.Builder().build()), null);
	}
}
