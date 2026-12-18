-- V5 · RSA 签名密钥平滑轮换
--
-- 新增状态、激活时间与过期时间列：存量 id = 'primary' 行自动成为 ACTIVE，向后兼容。
-- 兼容性：仅使用标准 ALTER TABLE / CREATE INDEX，PostgreSQL 与 H2(MODE=PostgreSQL) 均可执行。

ALTER TABLE oauth2_signing_key ADD COLUMN IF NOT EXISTS status varchar(20) NOT NULL DEFAULT 'ACTIVE';
ALTER TABLE oauth2_signing_key ADD COLUMN IF NOT EXISTS activated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE oauth2_signing_key ADD COLUMN IF NOT EXISTS expires_at timestamp DEFAULT NULL;
CREATE INDEX IF NOT EXISTS idx_oauth2_signing_key_status ON oauth2_signing_key (status);
