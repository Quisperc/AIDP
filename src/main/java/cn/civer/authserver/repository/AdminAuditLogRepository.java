package cn.civer.authserver.repository;

import cn.civer.authserver.entity.AdminAuditLog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * 审计日志仓储（基于 JdbcTemplate，只追加、按 ID 倒序分页）。
 */
@Repository
public class AdminAuditLogRepository {

	private static final String SELECT_COLS =
			"SELECT id, actor, action, target, detail, ip, created_at FROM admin_audit_log";

	private static final RowMapper<AdminAuditLog> ROW_MAPPER = (rs, rowNum) -> {
		Instant createdAt;
		OffsetDateTime odt = rs.getObject("created_at", OffsetDateTime.class);
		if (odt != null) {
			createdAt = odt.toInstant();
		} else {
			Timestamp ts = rs.getTimestamp("created_at");
			createdAt = ts == null ? null : ts.toInstant();
		}
		return new AdminAuditLog(
				rs.getLong("id"),
				rs.getString("actor"),
				rs.getString("action"),
				rs.getString("target"),
				rs.getString("detail"),
				rs.getString("ip"),
				createdAt);
	};

	private final JdbcTemplate jdbcTemplate;

	public AdminAuditLogRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public AdminAuditLog save(AdminAuditLog logEntry) {
		String sql = "INSERT INTO admin_audit_log (actor, action, target, detail, ip, created_at) "
				+ "VALUES (?, ?, ?, ?, ?, ?)";
		Instant createdAt = logEntry.getCreatedAt() == null ? Instant.now() : logEntry.getCreatedAt();
		KeyHolder keyHolder = new GeneratedKeyHolder();
		jdbcTemplate.update(connection -> {
			PreparedStatement ps = connection.prepareStatement(sql, new String[]{"id"});
			ps.setString(1, logEntry.getActor());
			ps.setString(2, logEntry.getAction());
			ps.setString(3, logEntry.getTarget());
			ps.setString(4, logEntry.getDetail());
			ps.setString(5, logEntry.getIp());
			ps.setObject(6, OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
			return ps;
		}, keyHolder);
		Number key = keyHolder.getKey();
		Long id = key == null ? null : key.longValue();
		return new AdminAuditLog(id, logEntry.getActor(), logEntry.getAction(),
				logEntry.getTarget(), logEntry.getDetail(), logEntry.getIp(), createdAt);
	}

	public long count() {
		Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log", Long.class);
		return count == null ? 0L : count;
	}

	public List<AdminAuditLog> findAllOrderByIdDesc(int page, int size) {
		return findFilteredOrderByIdDesc(null, null, null, page, size);
	}

	public long countFiltered(String actor, String action, String target) {
		List<Object> params = new ArrayList<>();
		String where = buildWhereClause(actor, action, target, params);
		Long count = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM admin_audit_log" + where, Long.class, params.toArray());
		return count == null ? 0L : count;
	}

	public List<AdminAuditLog> findFilteredOrderByIdDesc(String actor, String action, String target,
			int page, int size) {
		List<Object> params = new ArrayList<>();
		String where = buildWhereClause(actor, action, target, params);
		params.add(size);
		params.add((long) page * size);
		return jdbcTemplate.query(
				SELECT_COLS + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
				ROW_MAPPER,
				params.toArray());
	}

	private static String buildWhereClause(String actor, String action, String target, List<Object> params) {
		List<String> clauses = new ArrayList<>();
		if (StringUtils.hasText(actor)) {
			clauses.add("LOWER(actor) LIKE LOWER(?)");
			params.add("%" + actor.trim() + "%");
		}
		if (StringUtils.hasText(action)) {
			clauses.add("action = ?");
			params.add(action.trim());
		}
		if (StringUtils.hasText(target)) {
			clauses.add("LOWER(COALESCE(target, '')) LIKE LOWER(?)");
			params.add("%" + target.trim() + "%");
		}
		return clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
	}
}
