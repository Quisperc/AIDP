# TOTP 多因素认证（MFA）方案评估

> **决策记录 · 2026-12-19**
>
> **结论：暂缓默认开启，待密钥托管与丢设备恢复策略确认后再启动 `V7__user_totp_mfa.sql`。**
> 本文档记录当前安全边界、启动前置条件与标准实施蓝图。

---

## 一、现状与暂缓原因

`auth-v2.10.x` 已补齐以下基础防线：
- 停用 / 重置密码 / 降级 / 改密 / 改名联动吊销令牌与 Redis 在线会话；
- Redis Lua 原子登录限流 + TTL + 按 IP 宽松兜底（覆盖管理员猜解与撞库）；
- 统一密码策略（≥ 8 字符且 ≤ 72 UTF-8 字节）；
- `ADMIN_LOGIN` 与 `LOGIN_BLOCKED` 高危登录事件入库审计；
- RSA 双密钥平滑轮换与 `/admin/security` 管理入口。

TOTP MFA 是高价值增强项，但直接落地会引入**不可逆的运维依赖**：
1. `totp_secret` 静态加密必须依赖外部密钥 `APP_ENCRYPTION_KEY`，**丢失或误换该密钥会导致已绑定 MFA 的账号全部无法解密登录**（包括管理员）。
2. 管理员丢失手机/认证器时，必须有提前约定且演练过的恢复通道。

在运维侧明确上述两项政策前，不将其默认合入生产主干。

---

## 二、启动前置（需运维确认的两项决策）

| 决策项 | 推荐方案 | 备注 |
|---|---|---|
| `APP_ENCRYPTION_KEY` 管理 | 生成 32 字节 Base64 AES-256 密钥，存入 1Panel `.env` 并在离线密码库双备份；加密密文带版本前缀（如 `v1:`）以支持未来密钥轮换 | 严禁写入仓库或日志 |
| 管理员丢设备恢复策略 | 绑定时生成 8–10 个一次性恢复码（BCrypt 哈希存库），并用「DB 手工置 `totp_enabled = false`」作为最终兜底 | 避免管理台出现无自助恢复的死锁 |

---

## 三、待启动时的实施蓝图（V7）

1. **数据库迁移 `V7__user_totp_mfa.sql`**（PG + H2 双兼容）：
   - `users` 新增 `totp_secret varchar(256)`（AES-GCM 密文）、`totp_enabled boolean NOT NULL DEFAULT false`；
   - 可选新增 `user_recovery_code` 表保存 BCrypt 哈希的一次性恢复码。
2. **认证流程**：
   - `DaoAuthenticationProvider` 校验密码通过后，若 `totp_enabled = true`，暂存半认证态并 302 至 `/login/mfa`；
   - 校验 RFC 6238 6 位动态码（允许 ±1 时间窗，复用 `LoginAttemptService` 防爆破），通过后再写入完整 `SecurityContext` 并放行 `SavedRequest`。
3. **管理台与自助**：
   - `/account`：提供开启/关闭 TOTP（服务端生成 `otpauth://` URI + 本地 SVG 二维码，零外部服务依赖）；
   - `/admin/users`：提供管理员重置他人 MFA 兜底按钮（写入审计动作码 `USER_MFA_RESET`）。
4. **验收门禁**：
   - 新增 `TotpMfaFlowTest`（绑定、动态码成功/失败、防重放/限流、恢复码一次性消费、管理员重置）并确保全量 `mvn clean package` 通过。
