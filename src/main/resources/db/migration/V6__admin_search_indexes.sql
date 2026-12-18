-- V6 · 管理台检索与筛选索引
--
-- 兼容性：仅使用标准 CREATE INDEX，PostgreSQL 与 H2(MODE=PostgreSQL) 均可执行。

CREATE INDEX IF NOT EXISTS idx_admin_audit_log_action_created
    ON admin_audit_log (action, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_admin_audit_log_actor_created
    ON admin_audit_log (actor, created_at DESC);
