package cn.civer.authserver.repository;

import cn.civer.authserver.dto.ClientSummaryDto;
import cn.civer.authserver.dto.PageResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 客户端注册表的只读投影与级联删除。
 */
@Repository
public class ClientQueryRepository {

	private static final Logger log = LoggerFactory.getLogger(ClientQueryRepository.class);

	private static final String LIST_SQL =
			"SELECT id, client_id, client_name, redirect_uris, post_logout_redirect_uris, "
					+ "authorization_grant_types, client_settings "
					+ "FROM oauth2_registered_client ORDER BY client_id";

	private static final String REQUIRE_PROOF_KEY = "settings.client.require-proof-key";
	private static final String REQUIRE_CONSENT = "settings.client.require-authorization-consent";

	private final JdbcTemplate jdbcTemplate;
	private final ObjectMapper objectMapper;

	public ClientQueryRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
		this.jdbcTemplate = jdbcTemplate;
		this.objectMapper = objectMapper;
	}

	public PageResult<ClientSummaryDto> findSummaries(int page, int size) {
		long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM oauth2_registered_client", Long.class);
		int totalPages = size <= 0 ? 0 : (int) ((total + size - 1) / size);
		int safePage = total == 0 ? 0 : Math.min(Math.max(page, 0), totalPages - 1);
		List<ClientSummaryDto> items = jdbcTemplate.query(
				LIST_SQL + " LIMIT ? OFFSET ?",
				(rs, rowNum) -> mapRow(rs),
				size, (long) safePage * size);
		return PageResult.of(items, safePage, size, total);
	}

	private ClientSummaryDto mapRow(ResultSet rs) throws SQLException {
		String redirectUris = rs.getString("redirect_uris");
		String settingsJson = rs.getString("client_settings");
		Map<String, Object> settings = parseSettings(settingsJson);
		boolean requirePkce = Boolean.TRUE.equals(settings.get(REQUIRE_PROOF_KEY));
		// 缺省按安全默认值 true 处理
		boolean requireConsent = !Boolean.FALSE.equals(settings.get(REQUIRE_CONSENT));
		boolean enableClientCredentials = hasGrantType(rs.getString("authorization_grant_types"), "client_credentials");
		return new ClientSummaryDto(
				rs.getString("id"),
				rs.getString("client_id"),
				rs.getString("client_name"),
				redirectUris == null ? "" : redirectUris,
				rs.getString("post_logout_redirect_uris"),
				requirePkce,
				requireConsent,
				null,
				enableClientCredentials);
	}

	/**
	 * 授权、同意、客户端三张表必须一起清掉，否则会留下孤儿授权记录。
	 *
	 * @param registeredClientId 主键（UUID），不是 client_id
	 */
	public void deleteCascade(String registeredClientId) {
		jdbcTemplate.update("DELETE FROM oauth2_authorization WHERE registered_client_id = ?", registeredClientId);
		jdbcTemplate.update("DELETE FROM oauth2_authorization_consent WHERE registered_client_id = ?",
				registeredClientId);
		jdbcTemplate.update("DELETE FROM oauth2_registered_client WHERE id = ?", registeredClientId);
	}

	private Map<String, Object> parseSettings(String settingsJson) {
		if (!StringUtils.hasText(settingsJson)) {
			return Map.of();
		}
		try {
			return objectMapper.readValue(settingsJson, new TypeReference<Map<String, Object>>() {
			});
		} catch (Exception e) {
			log.warn("[clients] client_settings 解析失败，按默认值处理: {}", e.getMessage());
			return Map.of();
		}
	}

	private static boolean hasGrantType(String grantTypes, String target) {
		if (!StringUtils.hasText(grantTypes)) {
			return false;
		}
		return Arrays.stream(grantTypes.split(","))
				.map(String::trim)
				.anyMatch(target::equals);
	}
}
