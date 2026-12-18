package cn.civer.authserver.repository;

import cn.civer.authserver.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 用户表仓储（基于 JdbcTemplate，替代 Spring Data JPA / Hibernate）。
 *
 * 与仓库其余仓储（ClientQueryRepository / AuthorizationQueryRepository）保持一致，
 * 零 ORM 魔法，兼顾 PostgreSQL 与 H2(MODE=PostgreSQL)。
 */
@Repository
public class UserRepository {

	private static final String SELECT_COLS =
			"SELECT id, public_id, username, password, role, enabled, email, nickname, email_verified FROM users";

	private static final RowMapper<User> ROW_MAPPER = (rs, rowNum) -> {
		User user = new User();
		user.setId(rs.getLong("id"));
		user.setPublicId(rs.getString("public_id"));
		user.setUsername(rs.getString("username"));
		user.setPassword(rs.getString("password"));
		user.setRole(rs.getString("role"));
		user.setEnabled(rs.getBoolean("enabled"));
		user.setEmail(rs.getString("email"));
		user.setNickname(rs.getString("nickname"));
		user.setEmailVerified(rs.getBoolean("email_verified"));
		return user;
	};

	private final JdbcTemplate jdbcTemplate;

	public UserRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public Optional<User> findById(Long id) {
		if (id == null) {
			return Optional.empty();
		}
		List<User> rows = jdbcTemplate.query(SELECT_COLS + " WHERE id = ?", ROW_MAPPER, id);
		return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
	}

	public Optional<User> findByUsername(String username) {
		if (username == null) {
			return Optional.empty();
		}
		List<User> rows = jdbcTemplate.query(SELECT_COLS + " WHERE username = ?", ROW_MAPPER, username);
		return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
	}

	/** 忽略大小写查重，保证大小写不同的同一邮箱不能登记到两个账号。 */
	public Optional<User> findByEmailIgnoreCase(String email) {
		if (email == null) {
			return Optional.empty();
		}
		List<User> rows = jdbcTemplate.query(
				SELECT_COLS + " WHERE LOWER(email) = LOWER(?)", ROW_MAPPER, email);
		return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
	}

	/** 存量账号回填 public_id（V3 迁移只加列，UUID 由应用层生成以兼容 H2 与 PostgreSQL）。 */
	public List<User> findByPublicIdIsNull() {
		return jdbcTemplate.query(SELECT_COLS + " WHERE public_id IS NULL", ROW_MAPPER);
	}

	/** 统计「指定角色且已启用」的账号数，用于保护最后一个启用中的管理员。 */
	public long countByRoleAndEnabledTrue(String role) {
		Long count = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM users WHERE role = ? AND enabled = true", Long.class, role);
		return count == null ? 0L : count;
	}

	public long count() {
		Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users", Long.class);
		return count == null ? 0L : count;
	}

	public List<User> findAll(int page, int size) {
		return findFiltered(null, null, null, page, size);
	}

	public long countFiltered(String query, Boolean enabled, String role) {
		List<Object> params = new ArrayList<>();
		String where = buildWhereClause(query, enabled, role, params);
		Long count = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM users" + where, Long.class, params.toArray());
		return count == null ? 0L : count;
	}

	public List<User> findFiltered(String query, Boolean enabled, String role, int page, int size) {
		List<Object> params = new ArrayList<>();
		String where = buildWhereClause(query, enabled, role, params);
		params.add(size);
		params.add((long) page * size);
		return jdbcTemplate.query(
				SELECT_COLS + where + " ORDER BY id ASC LIMIT ? OFFSET ?",
				ROW_MAPPER,
				params.toArray());
	}

	private static String buildWhereClause(String query, Boolean enabled, String role, List<Object> params) {
		List<String> clauses = new ArrayList<>();
		if (StringUtils.hasText(query)) {
			String like = "%" + query.trim() + "%";
			clauses.add("(LOWER(username) LIKE LOWER(?) "
					+ "OR LOWER(COALESCE(email, '')) LIKE LOWER(?) "
					+ "OR LOWER(COALESCE(nickname, '')) LIKE LOWER(?))");
			params.add(like);
			params.add(like);
			params.add(like);
		}
		if (enabled != null) {
			clauses.add("enabled = ?");
			params.add(enabled);
		}
		if (StringUtils.hasText(role)) {
			clauses.add("role = ?");
			params.add(role.trim());
		}
		return clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
	}

	public User save(User user) {
		user.ensurePublicId();
		if (user.getId() == null) {
			String sql = "INSERT INTO users "
					+ "(public_id, username, password, role, enabled, email, nickname, email_verified) "
					+ "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
			KeyHolder keyHolder = new GeneratedKeyHolder();
			jdbcTemplate.update(connection -> {
				PreparedStatement ps = connection.prepareStatement(sql, new String[]{"id"});
				ps.setString(1, user.getPublicId());
				ps.setString(2, user.getUsername());
				ps.setString(3, user.getPassword());
				ps.setString(4, user.getRole());
				ps.setBoolean(5, user.isEnabled());
				ps.setString(6, user.getEmail());
				ps.setString(7, user.getNickname());
				ps.setBoolean(8, user.isEmailVerified());
				return ps;
			}, keyHolder);
			Number key = keyHolder.getKey();
			if (key != null) {
				user.setId(key.longValue());
			}
			return user;
		}
		jdbcTemplate.update(
				"UPDATE users SET public_id = ?, username = ?, password = ?, role = ?, enabled = ?, "
						+ "email = ?, nickname = ?, email_verified = ? WHERE id = ?",
				user.getPublicId(),
				user.getUsername(),
				user.getPassword(),
				user.getRole(),
				user.isEnabled(),
				user.getEmail(),
				user.getNickname(),
				user.isEmailVerified(),
				user.getId());
		return user;
	}

	public void saveAll(Iterable<User> users) {
		for (User user : users) {
			save(user);
		}
	}
}
