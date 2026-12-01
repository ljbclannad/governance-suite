# 用户画像服务

本模块负责基本画像、健康信息、行为偏好以及候选字段的冲突与人工审核。整个 AI 系统为全新建设，不承接旧业务数据、旧版本或旧异步任务；数据库使用[全新环境初始化说明](../数据库初始化说明.md)，不提供存量迁移流程。

## 候选审核的持久化边界

候选创建与自动确认、人工确认、人工驳回均通过 Spring 事务执行。正式画像、候选状态、冲突处置和审核审计在同一事务中提交；其中任一步数据库写入失败时整体回滚。重复证据触发的自动确认也纳入外层事务。

`behavior.checkInStreak` 与 `basic.age` 按整数解析；首次建立行为偏好记录与后续更新使用相同类型。

确认成功后的 Redis 画像刷新仅在数据库事务提交后执行，事务回滚不刷新缓存。提交后的缓存故障记录 WARN，审核仍视为已成功提交；当前没有自动补偿重试，已有缓存可能在刷新成功或 TTL 到期前保持旧值。数据库事务不能撤回已经提交的数据，也不覆盖 Redis。

## 真实 MySQL 持久化验收

验收类为 `ProfilePersistenceMySqlAcceptanceTest`。使用真实 MySQL、生产 MyBatis XML 和 Spring 事务代理，通过公开的候选与审核服务验证：

- 冲突候选确认、候选驳回、正式字段回写及审计读取。
- 重复证据达到阈值后自动确认。
- 首次确认整数类型的连续打卡字段。
- 审计写入失败时正式画像和候选状态整体回滚，且不刷新 Redis。
- 数据库提交后的 Redis 刷新故障不误报审核失败。

Redis 画像边界使用替身；不启动完整 Spring Boot 应用、Nacos、MQ 或外部模型。测试使用独立合成用户身份，不清空业务表。PoC 和真实依赖联调不包含在本验收中。

默认 `mvn test` 跳过此类。统一验收入口负责建立全新临时库并注入环境；定向执行需提供：

推荐从 `governance-suite` 根目录运行 `python3 ai/scripts/run_java_acceptance.py --module user-profile-service`，自动完成环境准备和结果检查。手动运行 Maven 时需提供下列变量：

- `AI_TEST_MYSQL_ENABLED=true`
- `AI_TEST_MYSQL_URL`：只允许 `jdbc:mysql://127.0.0.1:<端口>/governance`，连接参数由统一入口指定。
- `AI_TEST_MYSQL_USERNAME`、`AI_TEST_MYSQL_PASSWORD`：临时数据库凭据，不写入项目文件。

在 `governance-suite` 根目录、上述临时环境已准备好后运行：

```bash
TZ=UTC mvn -f ai/user-profile-service/pom.xml -Duser.timezone=UTC \
  -Dtest=ProfilePersistenceMySqlAcceptanceTest test
```


## 完整应用启动冒烟

`UserProfileApplicationSmokeTest` 直接使用生产主 Application 全量扫描，通过随机端口启动真实 HTTP 服务，检查 `/actuator/health` 的整体及数据库状态为 `UP`；真实 MySQL Mapper、事务代理与内部服务全部保留。退出时检查上下文关闭、Hikari 连接池关闭、HTTP 端口可重新绑定，并在最多 5 秒内确认本轮新建的 OpenTelemetry 批处理线程退出。

自定义 Rabbit 监听器工厂通过 Spring Boot `SimpleRabbitListenerContainerFactoryConfigurer` 绑定 `spring.rabbitmq.listener.simple.*`，保留项目 JSON 消息转换器。`auto-startup=false` 必须实际阻止监听器启动，避免配置与运行行为不一致。画像服务只替换 RedisConnectionFactory 和 Rabbit ConnectionFactory；缓存配置、Redis 画像服务等内部组件正常装配。

测试从早期启动参数加载仅控制台的日志配置，不连接业务 Logstash。测试不启用全局懒加载或循环依赖；关闭 Nacos，Redis/MQ 健康检查不纳入本轮结果，底层连接使用替身且不建立真实外部连接。数据库沿用上一节临时库环境开关，默认普通测试跳过；PoC、跨服务闭环和进程重启恢复不在本轮范围。

从 `governance-suite` 根目录运行 `python3 ai/scripts/run_java_acceptance.py --suite application-smoke --module user-profile-service`，自动准备隔离环境并检查报告。已准备临时环境时，也可定向运行：

```bash
TZ=UTC mvn -f ai/user-profile-service/pom.xml -Duser.timezone=UTC \
  -Dtest=UserProfileApplicationSmokeTest test
```
