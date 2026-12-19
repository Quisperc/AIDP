package cn.civer.authserver.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 签名密钥的持久化存储：启动时从 {@code oauth2_signing_key} 读取，缺失则生成并落库；
 * 支持双密钥平滑轮换（ACTIVE 签发 + 未过期 VERIFY_ONLY 仅验签）。
 *
 * 为什么必须落库：早先在内存随机生成，重启后已签发令牌全部验签失败（全员掉线），
 * 且多实例各持一把密钥、互相验不了对方的令牌，架构上只能单实例跑。
 */
@Component
public class SigningKeyStore {

	public static final String STATUS_ACTIVE = "ACTIVE";
	public static final String STATUS_VERIFY_ONLY = "VERIFY_ONLY";
	public static final Duration DEFAULT_GRACE_PERIOD = Duration.ofHours(24);

	private static final Logger log = LoggerFactory.getLogger(SigningKeyStore.class);

	private static final String SELECT_BY_ID_SQL =
			"SELECT id, key_id, public_key, private_key, status, activated_at, expires_at "
					+ "FROM oauth2_signing_key WHERE id = ?";
	private static final String SELECT_ACTIVE_AND_VERIFY_SQL =
			"SELECT id, key_id, public_key, private_key, status, activated_at, expires_at "
					+ "FROM oauth2_signing_key "
					+ "WHERE status = 'ACTIVE' "
					+ "   OR (status = 'VERIFY_ONLY' AND (expires_at IS NULL OR expires_at > ?)) "
					+ "ORDER BY CASE WHEN status = 'ACTIVE' THEN 0 ELSE 1 END, activated_at DESC";
	private static final String INSERT_SQL =
			"INSERT INTO oauth2_signing_key "
					+ "(id, key_id, public_key, private_key, status, activated_at, expires_at) "
					+ "VALUES (?, ?, ?, ?, ?, ?, ?)";
	private static final String DEMOTE_ACTIVE_SQL =
			"UPDATE oauth2_signing_key SET status = 'VERIFY_ONLY', expires_at = ? WHERE status = 'ACTIVE'";

	private final JdbcTemplate jdbcTemplate;
	private final String recordId;
	private final AtomicLong version = new AtomicLong(0);

	public SigningKeyStore(JdbcTemplate jdbcTemplate,
			@Value("${app.signing-key.record-id:primary}") String recordId) {
		this.jdbcTemplate = jdbcTemplate;
		this.recordId = recordId;
	}

	/** 兼容原有记录结构：kid 与密钥对必须来自同一行。 */
	public record SigningKey(String keyId, KeyPair keyPair) {
	}

	/** 带轮换状态的密钥记录。VERIFY_ONLY 行不加载私钥（keyPair.getPrivate() 为 null）。 */
	public record StoredKey(String id, String keyId, KeyPair keyPair,
			String status, Instant activatedAt, Instant expiresAt) {
		public boolean isActive() {
			return STATUS_ACTIVE.equals(status);
		}
	}

	/** 本地轮换版本号：同一实例调用 rotateKey() 后立即递增，供 JWKSource 感知刷新。 */
	public long getVersion() {
		return version.get();
	}

	/**
	 * 内部初始空库引导：仅在库中没有任何 ACTIVE 密钥时，按 recordId 创建主签名密钥。
	 *
	 * 收缩为 private 并先校验是否存在任意 ACTIVE 行：防止轮换且过期 primary 行被清理后，
	 * 外部误调或重入引导逻辑插入第二条 ACTIVE 密钥。
	 */
	private SigningKey loadOrCreate() {
		List<StoredKey> active = queryActiveAndVerifyKeys(Instant.now()).stream()
				.filter(StoredKey::isActive)
				.toList();
		if (!active.isEmpty()) {
			StoredKey current = active.get(0);
			return new SigningKey(current.keyId(), current.keyPair());
		}
		Row existing = findById(recordId);
		if (existing != null) {
			StoredKey stored = existing.toStoredKey(true);
			return new SigningKey(stored.keyId(), stored.keyPair());
		}

		Instant now = Instant.now();
		SigningKey generated = new SigningKey(UUID.randomUUID().toString(), generateRsaKey());
		insert(recordId, generated, STATUS_ACTIVE, now, null);

		Row afterInsert = findById(recordId);
		if (afterInsert != null && !afterInsert.keyId().equals(generated.keyId())) {
			log.info("[signing-key] another instance won the race, reusing keyId={}", afterInsert.keyId());
			StoredKey stored = afterInsert.toStoredKey(true);
			return new SigningKey(stored.keyId(), stored.keyPair());
		}
		version.incrementAndGet();
		log.info("[signing-key] generated and persisted new RSA key: recordId={}, keyId={}",
				recordId, generated.keyId());
		return generated;
	}

	/**
	 * 返回当前 ACTIVE 密钥及所有未过期的 VERIFY_ONLY 密钥（ACTIVE 排首位）。
	 * 若库中尚无 ACTIVE 密钥，会自动走并发安全的初始化逻辑创建主密钥。
	 */
	public List<StoredKey> loadActiveAndVerifyKeys() {
		List<StoredKey> keys = queryActiveAndVerifyKeys(Instant.now());
		boolean hasActive = keys.stream().anyMatch(StoredKey::isActive);
		if (!hasActive) {
			loadOrCreate();
			keys = queryActiveAndVerifyKeys(Instant.now());
		}
		return keys;
	}

	/** 以默认 24 小时宽限期轮换签名密钥。 */
	@Transactional
	public StoredKey rotateKey() {
		return rotateKey(DEFAULT_GRACE_PERIOD);
	}

	/**
	 * 平滑轮换签名密钥：在单事务内生成新 ACTIVE 密钥，并将原 ACTIVE 密钥降级为 VERIFY_ONLY。
	 *
	 * @param gracePeriod 旧公钥保留在 JWKS 中的宽限期（应大于 access-token-time-to-live）
	 */
	@Transactional
	public StoredKey rotateKey(Duration gracePeriod) {
		Duration effectiveGrace = (gracePeriod == null || gracePeriod.isZero() || gracePeriod.isNegative())
				? DEFAULT_GRACE_PERIOD
				: gracePeriod;
		// 确保初始密钥已落库（避免空表轮换时跳过 primary 初始化）
		if (queryActiveAndVerifyKeys(Instant.now()).stream().noneMatch(StoredKey::isActive)) {
			loadOrCreate();
		}
		Instant now = Instant.now();
		Instant expiresAt = now.plus(effectiveGrace);
		int demoted = jdbcTemplate.update(DEMOTE_ACTIVE_SQL, Timestamp.from(expiresAt));

		String newId = UUID.randomUUID().toString();
		String newKeyId = UUID.randomUUID().toString();
		KeyPair newKeyPair = generateRsaKey();
		jdbcTemplate.update(INSERT_SQL,
				newId,
				newKeyId,
				toPem("PUBLIC KEY", newKeyPair.getPublic().getEncoded()),
				toPem("PRIVATE KEY", newKeyPair.getPrivate().getEncoded()),
				STATUS_ACTIVE,
				Timestamp.from(now),
				null);
		version.incrementAndGet();
		log.info("[signing-key] rotated RSA key: newKeyId={}, demotedCount={}, gracePeriod={}",
				newKeyId, demoted, effectiveGrace);
		return new StoredKey(newId, newKeyId, newKeyPair, STATUS_ACTIVE, now, null);
	}

	private List<StoredKey> queryActiveAndVerifyKeys(Instant now) {
		List<Map<String, Object>> rows = jdbcTemplate.queryForList(
				SELECT_ACTIVE_AND_VERIFY_SQL, Timestamp.from(now));
		List<StoredKey> result = new ArrayList<>(rows.size());
		for (Map<String, Object> rowMap : rows) {
			Row row = toRow(rowMap);
			// VERIFY_ONLY 仅加载公钥，避免旧私钥常驻内存，并确保签发时仅有一把私钥可选
			boolean includePrivate = STATUS_ACTIVE.equals(row.status());
			result.add(row.toStoredKey(includePrivate));
		}
		return result;
	}

	private Row findById(String id) {
		List<Map<String, Object>> rows = jdbcTemplate.queryForList(SELECT_BY_ID_SQL, id);
		if (rows.isEmpty()) {
			return null;
		}
		return toRow(rows.get(0));
	}

	private void insert(String id, SigningKey key, String status, Instant activatedAt, Instant expiresAt) {
		try {
			jdbcTemplate.update(INSERT_SQL,
					id,
					key.keyId(),
					toPem("PUBLIC KEY", key.keyPair().getPublic().getEncoded()),
					toPem("PRIVATE KEY", key.keyPair().getPrivate().getEncoded()),
					status,
					Timestamp.from(activatedAt),
					expiresAt == null ? null : Timestamp.from(expiresAt));
		} catch (DataIntegrityViolationException e) {
			log.debug("[signing-key] concurrent insert detected, will reuse existing key");
		}
	}

	private static Row toRow(Map<String, Object> row) {
		return new Row(
				(String) row.get("id"),
				(String) row.get("key_id"),
				(String) row.get("public_key"),
				(String) row.get("private_key"),
				(String) row.get("status"),
				toInstant(row.get("activated_at")),
				toInstant(row.get("expires_at")));
	}

	private static Instant toInstant(Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof Instant instant) {
			return instant;
		}
		if (value instanceof Timestamp ts) {
			return ts.toInstant();
		}
		if (value instanceof OffsetDateTime odt) {
			return odt.toInstant();
		}
		if (value instanceof LocalDateTime ldt) {
			return ldt.toInstant(ZoneOffset.UTC);
		}
		throw new IllegalStateException("不支持的时间列类型: " + value.getClass());
	}

	private record Row(String id, String keyId, String publicPem, String privatePem,
			String status, Instant activatedAt, Instant expiresAt) {

		StoredKey toStoredKey(boolean includePrivate) {
			try {
				KeyPair pair = includePrivate ? fromPem(publicPem, privatePem) : fromPublicPem(publicPem);
				return new StoredKey(id, keyId, pair, status, activatedAt, expiresAt);
			} catch (Exception e) {
				// 密钥损坏时不能静默重建：重建会让已签发的令牌全部失效
				throw new IllegalStateException("持久化签名密钥无法解析，请检查 oauth2_signing_key 记录 id=" + id, e);
			}
		}
	}

	private static KeyPair generateRsaKey() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			return generator.generateKeyPair();
		} catch (Exception ex) {
			throw new IllegalStateException("无法生成 RSA 签名密钥", ex);
		}
	}

	private static KeyPair fromPem(String publicPem, String privatePem) throws Exception {
		KeyFactory factory = KeyFactory.getInstance("RSA");
		PublicKey publicKey = factory.generatePublic(new X509EncodedKeySpec(decodePem(publicPem)));
		PrivateKey privateKey = factory.generatePrivate(new PKCS8EncodedKeySpec(decodePem(privatePem)));
		return new KeyPair(publicKey, privateKey);
	}

	private static KeyPair fromPublicPem(String publicPem) throws Exception {
		KeyFactory factory = KeyFactory.getInstance("RSA");
		PublicKey publicKey = factory.generatePublic(new X509EncodedKeySpec(decodePem(publicPem)));
		return new KeyPair(publicKey, null);
	}

	private static byte[] decodePem(String pem) {
		return Base64.getDecoder().decode(pem
				.replace("-----BEGIN PUBLIC KEY-----", "")
				.replace("-----END PUBLIC KEY-----", "")
				.replace("-----BEGIN PRIVATE KEY-----", "")
				.replace("-----END PRIVATE KEY-----", "")
				.replaceAll("\\s", ""));
	}

	private static String toPem(String label, byte[] encoded) {
		String base64 = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(encoded);
		return "-----BEGIN " + label + "-----\n" + base64 + "\n-----END " + label + "-----\n";
	}
}
