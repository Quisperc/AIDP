package cn.civer.authserver.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 启用定时任务（当前用于定期清理已全部过期的 oauth2_authorization 记录）。
 * 测试环境或无需内置调度的多实例从节点可通过 AUTHZ_CLEANUP_ENABLED=false 关闭。
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.cleanup.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
