# Kudos 安全复审（2026-11-30）

> 范围：仅 `kudos` 后端仓库（HEAD `5b011335`）。
> 方法：10 个只读代理按领域并行审查（认证核心、授权与租户隔离、JWT/Token/加解密、联合登录、内部 API 与上下文、Web 层、数据层、反序列化/缓存/MQ、文件 I/O 与基础库、供应链与机密），主代理合并去重并人工抽查。
> 只做静态阅读，未执行构建、测试或实际攻击验证。
> 核对状态：**C1、C2、H1、H2、H3、H4（部分）及 S08 已人工对照源码确认**；其余为代理自证，**修之前先复核**，标「信心：中」的尤其要先证实可达。
> 与 [security-audit-2026-10-03.md](security-audit-2026-10-03.md)（S01–S36）对照：大部分 S 项在当前代码仍未修；新问题以 `N` 编号。
> 路径均相对 `repos/kudos/`，中间包路径以 `…` 省略。

## 总览

| 等级 | 条目 |
| --- | --- |
| Critical | C1（S01）、C2（S02） |
| High | H1（S04）、H2（S06）、H3（S03）、H4（N）、H5（N）、H6（S12） |
| Medium | 约 25 项，见 P1 |
| Low / Info | 约 40 项，见 P2 |

已确认修好或无需处理：S08、S30（已 fail-closed），详见末节。

---

## P0 — Critical / High

### - [ ] C1 按权限码绑定 `*` 升平台级（S01 仍未修）
- 位置：`kudos-ms/kudos-ms-auth/kudos-ms-auth-core/…/policy/service/impl/AuthGrantPolicyService.kt:245-249`；入口 `AuthRoleResourceService.kt:134`、`POST /api/admin/auth/role/savePermissionBinding`
- 证据：`for (code in permissionCodes) { if (code.isBlank()) reasons += … }`，只校验非空。
- 情境：默认 tenant-admin 种子含 `auth:role:*`（`TenantBootstrapProperties.kt:64`）。绑定 `permissionCode:"*"` 后该角色通过全部 URL 权限点；kudos-ms-sys 无租户/平台守卫，可改 tenant、dataSource、resource 等平台数据。组织模式下也能把 `*` 绑到自己不持有的组织角色。
- 修补：`screenPermissionBindings` 拒绝通配码；要求码存在于 sys_resource、子系统一致，且操作者自身持有该码。

### - [ ] C2 `/api/internal/**` 无服务认证，auth 端返回凭证（S02 仅修 user 端）
- 位置：`kudos-ms/kudos-ms-auth/kudos-ms-auth-api-internal/…/AuthRoleInternalController.kt:31`、`kudos-ms-auth-core/…/AuthRoleService.kt:198-203`、`kudos-ability-distributed-discovery-nacos/…/InternalRpcContextWebFilter.kt:119-124`
- 证据：`getRoleUsers` 返回 `UserAccountCacheEntry` 未 `eraseCredentials()`；无 `_rpc_request` 标记头时过滤器直接放行，HMAC 只是可选的上下文完整性校验。
- 情境：网关漏配时匿名 `GET /api/internal/auth/role/getRoleUsers?roleId=…` 获得 `loginPassword`、`securityPassword`、`sessionKey`、`authenticationKey`。同类暴露：`SysDataSourceInternalController`（任意 tenantId 的数据源连接信息）、`/api/internal/auth/authz/decide`、`/api/internal/user/contactWay/getActiveContactValuesByUserIds`、`/api/internal/user/passport/login`（`loginIp` 由调用方填写，可绕过 IP 限流）。
- 根因（N）：开启权限强制后内部调用不带主体（`KudosContextRequestInterceptor.kt:39-50` 不转发身份），`PermissionEnforcementFilter.kt:122` 恒 401，运维只能把 `/api/internal/**` 放入 `public-paths`。
- 修补：引入服务身份（mTLS 或服务 JWT）并在 enforcement 中识别；`getRoleUsers` 改返回去凭证 DTO。

### - [ ] H1 GENERIC_OIDC `clientSecretRef` 不绑租户（S04 仍未修）
- 位置：`kudos-ms-auth-core/…/provider/management/service/impl/IdentityProviderManagementService.kt:199-205`；`kudos-ms-auth-provider-oauth2/…/secret/EnvironmentClientSecretResolver.kt`、`registration/DynamicClientRegistrationRepository.kt:51,87,109-118`；Vault/AWS/GCP/Azure resolver 同构
- 证据：`normalizeSecretRef` 只校验格式与长度；允许前缀（`KUDOS_AUTH_`、`oauth`、`kudos/auth` 等）全局共享。
- 情境：租户 A 管理员设 `clientSecretRef=env:KUDOS_AUTH_<B>_SECRET` 并把 issuer 指向自有服务器，登录一次即以 Basic 认证把 B 的 secret 送到攻击者 token_endpoint。`/identityProviderSecret/verify` 的 RESOLVED/NOT_FOUND 可用于探测。
- 修补：resolver 接口带 tenantId，前缀强制 `<prefix>/<tenantId>/`；env/property 方案仅限平台管理员。

### - [ ] H2 联合登录 / 邮件 OTP 跳过自启用 TOTP（S06 仍未修）
- 位置：`kudos-ms-auth-core/…/mfa/policy/AuthenticationMfaPolicyEnforcer.kt:51`；`DefaultAuthenticationAssurancePolicy`（`ACR_FEDERATED` 与 `ACR_PASSWORD` 同为 10）；`kudos-ms-auth-api-public/…/TotpEnrollmentPublicController.kt:60-69`、`WebAuthnEnrollmentPublicController.kt:50-91`、`RecoveryCodePublicController.kt:37-46`
- 证据：`if (!decision.required || assurancePolicy.isSatisfied(…)) return ALLOW` 在 `decision.enrolled` 判断之前。
- 情境：租户策略 OPTIONAL 时，拿到受害者 IdP 账号或邮箱即可免 TOTP 登录，再用该会话停用 TOTP、撤销 Passkey、重生恢复码。
- 修补：`enrolled && acr < ACR_MFA` 一律要求第二因素；管理 MFA 因素的端点在已启用 MFA 时要求 `ACR_MFA`。

### - [ ] H3 resetAuthKey / unfreezeAccount 不比职级（S03 仍未修）
- 位置：`kudos-ms/kudos-ms-user/kudos-ms-user-core/…/account/service/impl/UserAccountService.kt:571-586,606-607`（resetAuthKey→persistAuthKey）、`:646-649`（verifyAuthCode）、`:818-819`（unfreezeAccount）
- 证据：只做 `accessibleAccount(id)`；resetPassword 走 `assertCanMaintainCredentials`，freeze 走 `assertCanEnd`，这两条没有。
- 情境：低职级管理员 `POST /api/admin/user/account/resetAuthKey?id=<组织管理员>`，响应直接带回新 secret；也能解冻被上级冻结的账号。verifyAuthCode 未接限流。
- 修补：resetAuthKey/verifyAuthCode 加 `assertCanMaintainCredentials`，unfreeze 加 `assertCanEnd`，verifyAuthCode 接 limiter。
- 备注：`UserOwnedCrudService` 的 assertCanManageMember 子项已修。

### - [ ] H4 Cookie 会话认证下无 CSRF 防护（N，信心：中）
- 位置：`kudos-ability-web-springmvc/…/filter/WebContextInitFilter.kt:84-87`（身份取自 session）；`kudos-ms-auth-api-public/…/filter/AuthenticationSessionWebFilter.kt:28-47`；示例目标 `kudos-ms-auth-api-admin/…/tenant/TenantBootstrapAdminController.kt:57-65`
- 证据：仅 OAuth2 外部登录链（`AuthProviderOauth2AutoConfiguration.kt:133-136`）启用 CSRF；其余路径无 CSRF token、无 Origin 校验，全仓未设置 session cookie 的 SameSite；`CONTEXT_VERSION_HEADER` 未携带时直接放行。
- 情境：恶意页面 `<form method=POST>` 提交 `bindFirstAdministrator?tenantId=…&userId=<攻击者>&force=true`，借已登录平台管理员的 cookie 生效。实际可利用性取决于浏览器对无 SameSite cookie 的默认处理（Chrome 默认 Lax 但有 2 分钟 POST 例外；Safari/Firefox 较宽）。
- 修补：非 GET 请求强制校验 Origin / 自定义头或 CSRF token；session cookie 设 `SameSite=Strict; Secure`。

### - [ ] H5 通用 CRUD 无租户约束，tenantId 由客户端决定（N）
- 位置：`kudos-ability-web-springmvc/…/controller/BaseCrudController.kt:95-134`；`kudos-ms-msg-common/…/template/vo/request/IMsgTemplateFormBase.kt:60`、`MsgTemplateQuery.kt:46`；`kudos-ms-msg-api-admin` 6 个 controller
- 证据：`save(@RequestBody formCreateVo)` → `service.insert(formCreateVo)`；msg、sys core 未读取当前租户，也无 guard（auth 有 `TenantAdministrationGuard`，user 有 `UserTenantAccessGuard`）。
- 情境：持 `msg:*` 码的租户管理员可在 body 写 `tenantId=B` 创建/覆盖 B 的模板，按 id 读改删 B 的数据，`pagingSearch` 不带 tenantId 时列出全部租户数据；`unreceived/resolve?id=` 亦可跨租户。
- 修补：BaseCrud 增加租户范围钩子，由服务端用当前主体覆写并校验 tenantId；msg/sys service 参照 `UserTenantAccessGuard`。

### - [ ] H6 Redis 值反序列化无限制（S12 仍未修；Redis 可写时为 High，否则 Medium）
- 位置：`kudos-ability-data-memdb-redis/…/RedisSerializerEnum.kt:41`、`init/properties/RedisExtProperties.kt:29-35`；消费点 `RedisCacheMessageHandler.kt:122`、`RedisCacheAutoConfiguration.kt:126`、`RedisWebSocketBroadcastChannel.kt:129`；auth 的 `RedisAuthenticationSessionStore.kt:16`、`RedisTotpEnrollmentStore.kt:15`、`RedisExternalLoginStateStore.kt:14`（直接 `JdkSerializationRedisSerializer()`，N）
- 证据：fastjson2 2.0.65 `GenericFastJsonRedisSerializer()` 无参构造开启 `SupportAutoType`（代理以 javap 确认）；代码默认 JDK 序列化。
- 情境：能写 Redis（无 ACL、SSRF、邻近服务被攻破）的人向缓存频道 PUBLISH gadget，所有节点同时反序列化，存在 RCE 风险。
- 修补：使用带 `io.kudos.` 白名单的 fastjson2 构造或无类型 JSON；JDK 序列化器统一加 `ObjectInputFilter`。

---

## P1 — Medium

### 授权与租户隔离
- [ ] **S09 legacy 数据范围 / SoD 写接口无租户校验**：`AuthRoleDataScopeService.kt:108-111`（仅组织 owner 校验）、`AuthRoleExclusionService.kt:103-161`。可 `updateScope?roleId=<B角色>&dataScope=ALL`、删除 B 的 SoD 规则；bindRoleOrgs 的 orgId 不验所属租户。修补：一律 `assertCanEditRole` / `assertCanManage`。
- [ ] **S07 实例分享不绑操作者租户**：`AuthInstanceGrantService.kt:46-75,123,138`。share/unshare/list 均可跨租户。修补：三处加 `assertCanManage`。
- [ ] **N bindUsers 跳过权力包含检查**（信心：中）：`AuthRoleUserService.kt:108-147` 构造 `GrantCandidate` 不带 operatorId，`AuthGrantPolicyService.kt:300-301` 因此跳过检查。只持 `auth:role:bindUsers` 即可把自己绑进更高权限角色。修补：带 operatorId 或禁止自绑。
- [ ] **S16 缓存管理可导出用户凭证**（信心：中）：`kudos-ms-sys-core/…/SysCacheService.kt:263` 黑名单只有数据源；`USER_ACCOUNT__HASH`、`REMEMBER_ME_BY_TENANT_ID_AND_USERNAME` 可经 `/management/getValueJson` 导出。修补：改白名单或脱敏视图。
- [ ] **S18 内部 publish 跨租户投递**：`MsgPublishService.kt:25-105` 直接使用 `request.tenantId`，receiverIds 不校验；`AbstractMsgChannelDispatchListener.kt:82` 查询不带 tenantId。
- [ ] **N 邮件模板 HTML 注入 / 正则注入**：`MsgTemplateRenderer` 直接字符串替换，邮件默认 `htmlFormat = true`（`MsgEmailProperties.kt:58`），可借平台发件人钓鱼；`XCharSequence.kt:268` 参数名未 `Regex.escape`，且已替换值会被后续参数二次替换。
- [ ] **S28 收件箱 IDOR**：`MsgReceiveService.kt:37-47` `markRead(id)` 不比对 receiverId/tenantId，`getReceivesByUserId` 可读任意用户。修补：`where id=? and receiver_id=? and tenant_id=?`。
- [ ] **S29 打标审计可伪造**：`TagAssignmentApi.kt:13-40` 的 `operatorId/operatorName/occurredAt` 原样写入（`TagAssignmentService.kt:296-300`）。修补：服务端覆写。

### 认证与 Token
- [ ] **N 账号可被永久锁死**：`PassportService.kt:391-414`；`UserAccountService.kt:818-838` 解冻及到期清理都不归零 `loginErrorTimes`，锁到期后再错 1 次立即重锁，每 30 分钟 1 个请求即可让账号持续不可登录。修补：到期/解冻时清零，或按 IP+账号分维度。
- [ ] **N 并发绕过失败上限**（信心：中）：`PassportService.kt:120-125,164,497-517` 先 inspect 后 recordFailure，非原子；`UserAccountService.kt:354-360` `current + 1` 读后写。同时发 20 个猜测全部通过，窗口内约 20 次而非 5 次；TOTP、自助 verify/change 同模式。修补：原子预扣、DB 用 `SET x = x + 1`。
- [ ] **N + S19 登录 TOTP 窗口 ±90 秒且可重放**：`kudos-base/…/security/GoogleAuthenticator.kt:22`（`windowSize = 3`）；`PassportService.kt:217`、`UserAccountService.kt:648` 直接 new 默认对象，`window-size` 配置只作用于注册流程（`TotpEnrollmentService:67`）。组织模式下 `FederatedSecondFactorVerifier.kt:46-54` 限流 key 为 `(tenantId, username)` 且无 `consumeRequest`，失败预算按租户倍增。修补：注入配置化 Authenticator，CAS 记录已用 time-step，限流 key 改组织范围。
- [ ] **N jwt-resourceserver 默认不验 iss/aud、不回查会话**：`kudos-ability-security-jwt-resourceserver/…/JwtResourceServerAutoConfiguration.kt:98-123`，yml 默认 issuer/audience 为空且仅 warn。登出、`revokeAllTokens`、权限版本变更后 token 在 exp 前仍有效，其他服务签发的 token 也可横向重放。修补：为空时启动失败；文档要求 kudos access token 走 `JwtAccessTokenService.verify` 或 introspection。
- [ ] **N 换发的 API 会话与来源会话脱钩**：`kudos-ms-auth-core/…/token/refresh/service/impl/RefreshTokenService.kt:33,67-68`（`idle = absolute = ttl`，默认 30 天、上限 1 年），入口 `JwtTokenPublicController.issue`。拿到浏览器 session cookie 即可换出独立 refresh family，受害者只登出当前会话清不掉。修补：绝对到期不超过来源会话、记录 parent 并级联撤销、换发前 step-up。

### 联合登录
- [ ] **S05 OIDC discovery / JWKS SSRF，10-24 修法可绕过**：`kudos-ms-auth-provider-oauth2/…/support/ProviderEndpointValidator.kt:18-25`；`DynamicClientRegistrationRepository.kt:65-71,109-111,126-127`。只检查 IP 字面值，不解析主机名（`127.0.0.1.nip.io`、DNS rebinding）；discovery 返回的 token_endpoint/jwks_uri/userinfo_endpoint 不校验；跟随 https 重定向；未封 100.64/10、`64:ff9b::/96`、`2002::/16`；每次即时重抓，匿名 `GET /oauth2/authorization/{id}` 即可触发。（十进制 IP、0.0.0.0、IPv4-mapped IPv6 已被正确拦截。）修补：先解析并逐一检查、连接时固定解析结果、校验 discovery 端点同源、关闭重定向、加缓存。
- [ ] **N 自助绑定用 GET，可被 CSRF 强制绑定**（信心：中）：`kudos-ms-auth-provider-oauth2/…/web/ExternalIdentityBindingController.kt:38-39`，`/api/auth/external/**` 为 permitAll。配合 IdP 侧 login CSRF 可把攻击者外部身份绑到受害者账号，形成持久后门（叠加 H2 可免 MFA）。修补：改 POST + CSRF，已有 MFA 时要求 `ACR_MFA`。

### Web、基础设施与基础库
- [ ] **S14 multipart 跳过整条审计**：`kudos-ability-log-audit-common/…/annotation/WebLogAuditAspect.kt:66-67,112-113,155-156`。`@RequestParam` 型特权操作换 `multipart/form-data` 即不留记录。修补：只跳过 body，照常提交 LogVo。
- [ ] **S11 Ktor WebSocket 帧长，修法可绕过**：`kudos-ability-web-ktor/…/init/KtorPlugins.kt:67-74`、`KtorProperties.kt:39` 仍为 `maxFrameSize = Long.MAX_VALUE`；`KudosWebSocketRouting.kt:184-186` 的 10MB 检查发生在整帧读入之后；默认 sessionFactory（`:102`）接受匿名连接。修补：插件层设 1MB 并可配置，插件默认不安装。
- [ ] **S10 X-Forwarded-For 可伪造**：`kudos-ability-web-common/…/XHttpServletRequest.kt:31-40,192-200` 无条件信任 XFF/Proxy-Client-IP/WL-Proxy-Client-IP，流向 `WebContextInitFilter.kt:106`、`RateLimiterAspect.kt:107`、`AuditLogTool.kt:389`；`PermissionEnforcementFilter.kt:252` 开启 `trustForwardedFor` 时取最左值。修补：trusted-proxies，自右向左取。
- [ ] **S13 RPC 上下文过滤器信任标记头**：`InternalRpcContextWebFilter.kt:119-159` 无 secret 时只 WARN 并放行、无 try/finally；当前被 `WebContextInitFilter` 覆盖而间接缓解，`excludePathPatterns` 内路径仍受影响；副作用是 RPC 上下文传递在该部署下实际失效。修补：生产强制 secret、加 finally、两个过滤器改为合并。
- [ ] **N Seata XID 可由外部请求注入**（信心：中）：`kudos-ability-distributed-tx-seata/…/http/SeataXidServletFilter.kt:32-34`（`/*`、HIGHEST_PRECEDENCE）。匿名请求带 `TX_XID` 即可把写入登记到他人全局事务。修补：仅对已验签的内部调用绑定 XID。
- [ ] **N EMAIL 正则 ReDoS**：`kudos-base/…/bean/validation/support/RegExps.kt:89`，`RegExpEnum.EMAIL`、`MSN` 公开给 `@Matches`。修补：去重叠量词、转义 `\.`、先限长。
- [ ] **N 图片解压炸弹**（信心：中）：`kudos-ability-file-common/…/compress/compressor/JpgCompressor.kt:59`、`WebPCompressor.kt:56`；`kudos-base/…/image/ImageKit.kt:209-237` 解码前不检查像素数。修补：先用 `ImageReader` 读宽高并设上限。
- [ ] **S36 Gradle 解析链无完整性保护**：`settings.gradle.kts:11-16` `mavenLocal()` 置首且无 `content {}`，含 aliyun 镜像；无 `gradle/verification-metadata.xml`；wrapper 无 `distributionSha256Sum`；kudos-ai 同构（`repos/kudos-ai/settings.gradle.kts:11-15`）。修补：mavenLocal 仅 `includeGroup("io.kudos")`、镜像加过滤、提交 verification-metadata、补 wrapper 校验和。

---

## P2 — Low / Info

### 跨租户读取与授权细节
- [ ] **S21 legacy 主体 admin 读接口跨租户**：`AuthRoleService.kt:168-171,268-269,501`、`AuthRoleUserService.kt:87`、`AuthzExplainAdminController.kt:43-56`、`TenantBootstrapService.kt:129`。
- [ ] **N 审计日志查询不限租户**：`kudos-ms-sys-api-admin/…/auditLog/SysAuditLogAdminController.kt:53-60,75-79`、`RdbKtormAuditLogReadOnlyService.kt:55-95`（未用 `whereScoped`）。可达性取决于资源登记。
- [ ] **N TenantBootstrap seedRoles 无租户校验**：`TenantBootstrapService.kt:78`。
- [ ] **N 权限点映射可被 sys_resource 编辑者覆写**（信心：中）：`PermissionPointRegistry` 取「method 优先、pattern 最长」，新增更长的 `**` 资源即可覆盖原权限码。
- [ ] **S30 写接口用 view 码**：`TagSubjectTypeAdminController.kt:30-31`，因 `requirePlatformManagement()` 当前 fail-closed，降为 Info。
- [ ] **Info `@RequiresPermission` 切面默认不生效**：`EnforcementProperties.kt:29,38`（`enabled=false`、`shadowMode=true`）；`/api/admin/**` 由 AdminAuthorizationFilter 强制，非 admin 路径上的注解默认放行；Spring AOP 不覆盖 self-invocation。
- [ ] **Info `PermissionVersionAdminController.current()`** 可查任意 userId 的版本号。

### 认证细节
- [ ] **N IPv6 客户端无 IP 维度限流**：`AuthenticationTransactionPublicController.kt:108` `ipv4StringToLong` 对 IPv6 返回 null。
- [ ] **S15 部分修复**：`PassportService.kt:497-517,245-248` verify/change 不累加 DB 计数、不锁账号、不吊销会话；正常登录会清掉共用的 PASSWORD 桶。
- [ ] **N 内存限流存储满载拒绝所有人登录**：`InMemoryAuthenticationAttemptStore.kt:48-56`（10-24 修补副作用）。修补：request 类桶 fail-open 或 LRU。
- [ ] **N 响应时间差可枚举账号**（信心：中）：`PassportService.kt:128-136` 对比 `:163-168`。
- [ ] **N 过期手动冻结使自动锁失效**：`PassportService.kt:563-564`，`AutoUnfreezeScheduler` 需部署方启用 `@EnableScheduling`。
- [ ] **S20 邮件 OTP 轰炸**：`EmailOtpAuthenticationMethodProvider.kt:90-108`，每邮箱每分钟 20 封；内存 store 满 10,000 后全员 OTP 登录被拒。
- [ ] **N 外部登录 state / 授权请求内存存储无上限**：`InMemoryExternalLoginStateStore.kt:282-288`、`InMemoryExternalAuthorizationRequestStore.kt:95-102`。
- [ ] **N transaction 状态可匿名读取**：`AuthenticationTransactionPublicController.kt:78` 返回 userId、username、sessionId。

### 密钥与加密
- [ ] **S34 访客 Cookie 密钥硬编码**：`kudos-ability-web-guest/…/GuestCookieProperties.kt:54`、`resources/kudos-ability-web-guest.yml`；同一密钥用作 `GuestAccessUniqueKey.kt:34` 的 MD5 盐；cookie 无 Secure。修补：去默认值、启用时校验，指纹改 HmacSHA256。
- [ ] **S26 上下文 HMAC 范围不足**：`KudosContextRequestInterceptor.kt:73-74,100-110`、`InternalRpcContextSignatureVerifier.kt:77,89-104` 不签 body 与目标服务，签名在 processors 之前计算，nonce 仅单实例 LRU；`HttpClientAutoConfiguration.kt:36` 把拦截器挂到所有 client（第三方也收到租户头）；tenantId 为 null 时发送字符串 "null"。
- [ ] **N CryptoKit 可降级、密钥无用途隔离**：`kudos-base/…/security/CryptoKit.kt:150,153,308` 无 GCM 前缀时回退 AES/ECB 或 SHA1PRNG 旧路径，无前缀值当明文返回；SHA-256 截断无 KDF；`SysDataSourceAdminController.kt:116` encrypt 端点可用全平台同一把 `KEY_DEFAULT` 加密任意明文，而 TOTP 秘钥、`EncryptedVarcharSqlType` 共用该密钥。`isMacValid` 非常数时间（仅测试使用）。
- [ ] **N JWT 细节**：`JwtExpValidator.kt:38` 缺 `exp` 视为通过；`SecurityJwtAutoConfiguration.kt:98` 验签白名单含 HMAC（当前 JWKSet 仅 RSA，不可利用），`:81` kid 固定为 `"kid"` 不便轮换。
- [ ] **N TOTP 秘钥仅 80 bit**：`GoogleAuthenticator.kt:70`（`SECRET_SIZE = 10`），RFC 4226 建议 160 bit。
- [ ] **Info session cookie 未设 Secure/SameSite**：框架未设置 `server.servlet.session.cookie.*`。

### 文件与 I/O
- [ ] **S25 部分修复**：`AbstractUploadService.kt:57-67`、`LocalUploadService.kt:52-66`、`LocalDownLoadService.kt:51`；`..`、绝对路径、反斜杠、盘符已拦截，但 tenantId/category 可含 `/`、TRUNCATE 可覆盖已有文件、下载/删除根仅为 basePath、空 bucket 与租户目录同层碰撞；MinIO `MinioUploadService.kt:112` 的 fileDir 未校验。仓库内暂无调用方。修补：每段 `^[A-Za-z0-9_-]+$`、`CREATE_NEW` 或 UUID 文件名、根收紧到 bucket/tenant。
- [ ] **N HttpClientKit.downloadToDir Windows 盘符相对路径**：`kudos-base/…/net/http/HttpClientKit.kt:549,558-560`，`Content-Disposition: filename="C:evil.jar"` 可写出目标目录；跟随重定向且无大小上限。
- [ ] **N Windows 路径语义**（信心：低）：`kudos-ability-file-local/…/LocalFilePaths.kt:17-18,36` 未拒保留名、尾点尾空格，`isSymbolicLink` 不识别 NTFS junction；ADS 冒号抛 `InvalidPathException` 变成 500。
- [ ] **S27 SMTP STARTTLS 可降级**：`kudos-ability-comm-email/…/handler/EmailHandler.kt:74-78` 未设 `starttls.required`，`emailRequest.extra` 可覆盖安全属性。
- [ ] **Info `SystemKit.executeCommand`** 恒返回 true（`kudos-base/…/lang/SystemKit.kt:120-136`），无生产调用方。

### 暴露面与错误处理
- [ ] **S24 部分修复**：`BadRequestExceptionHandler.kt:154-163` 仍返回 objectName、typeMismatch defaultMessage 与 rejectedValue（可能含密码）。
- [ ] **S22 swagger 开关关不掉 `/v3/api-docs`**：`SwaggerAutoConfiguration.kt:41-58`，`production` 字段无人读取；当前无应用依赖该模块。
- [ ] **S35 默认公开 `/actuator/**`**：`EnforcementProperties.kt:48-51` 与 `kudos-ability-security-enforcement.yml`；当前无模块引入 actuator。
- [ ] **N WebSocket 握手日志记录完整 URI**：`KudosHandshakeInterceptor.kt:60-66`，而 `ISpringWebSocketSessionFactory.kt:28` 示例用 `?token=` 传凭证；`KudosWebSocketRouting.kt:48` KDoc 示例从可伪造的 `X-Tenant-Id` 取租户。
- [ ] **Info 403 响应暴露权限码与路径**：`PermissionEnforcementFilter.kt:171`。

### 数据层（未发现可利用注入）
- [ ] **N LIKE 未转义 `%`/`_`**：`SqlWhereExpressionFactory.kt:51-56`、`RdbKtormAuditLogReadOnlyService.kt:116,119,128`、`RdbClickhouseAuditLogReadOnlyService.kt:141-172`。
- [ ] **N 批量 ids 无上限**：`BaseCrudController.kt:134`、`BaseCrudDao.kt:434-437` 及约 18 个 `@RequestBody ids` 端点。
- [ ] **N 审计分页 offset Int 溢出**：`RdbKtormAuditLogReadOnlyService.kt:90`、`RdbClickhouseAuditLogReadOnlyService.kt:82`、`MongoAuditLogReadOnlyService.kt:74`。
- [ ] **N 代码生成器未转义 DB 注释**：`kudos-tools/resources/templates/kudos/macro.include:7,38,52` 等，前提是攻击者能改开发库。
- [ ] **Info 入口不可控的拼接点**：`ShardedTableFactory.kt:62`、`RdbKit.getOrderSql`（`RdbKit.kt:187-197`）、`IdEntitiesRedisHashDao.kt:512,530,548`。

### 机密、日志与审计
- [ ] **N 生产 resources 含默认凭证**：`kudos-ability-file-minio.yml:16`（client-secret）、`kudos-ability-comm-sms-aws.yml:11-12`（proxy 账密，`enable:false`）、`kudos-ability-distributed-stream-common` 默认 yml 定义 H2 `sa/sa` 主数据源。
- [ ] **N 数据源连通性测试日志输出原始 JDBC URL**：`SysDataSourceService.kt:193`。
- [ ] **N 含凭证 data class 使用默认 toString**：`UserAccountCacheEntry`、`SysDataSourceCacheEntry`、`UserAccountFormCreate`、`AuthKeySetup`、`TotpEnrollmentChallenge`、`TokenRefreshRequest`；出口如 `AbstractByIdCacheHandler.kt:112`。
- [ ] **N 审计脱敏默认不生效**：`AuditLogTool.kt:209-212`，全仓 `@LogDesensitize` 使用 0 次，form body 原样记录。当前 `@WebAudit` 端点均不收密码，属潜在风险。
- [ ] **N 日志注入**：`SysCacheService.kt:198`、`DistributedLockAspect.kt:102,109`、`GuestAccessService.kt:156`。
- [ ] **S23 InheritableThreadLocal**：`KudosContextHolder.kt:5`。
- [ ] **Info**：`StreamProducerExceptionHandler.kt:134-141` 从本地失败消息文件读类名 `Class.forName`（需本机写权限）；`MqAuditService.kt:28` 无 stream 模块时审计静默丢失；内部 HTTP client 无默认超时；`sourceforge-jxl 2.6.12` 停维（`kudos-base` 以 `api` 暴露）；`xqlee pngquant-png 1.0.0` 来源冷门需人工审核；`.gitignore` 未排除 `.env`、`*.pem`、`*.p12`、`application-local*.yml`。

---

## 已确认修好或无问题（避免重复审）

- **S08 已修**：`PermissionVersionAdminController.revokeAllTokens` → `UserAccountService.getUserRecord` → `get(id, KClass)` → `accessibleAccount`，含 `assertCanAccessOwner`（主代理已核对 `UserAccountService.kt:106,164-167`）。
- 10-24 修复：`RequiresPermissionAspect` JDK 代理注解查找、本地存储 `..`/绝对路径/UNC/符号链接、SVG 外部资源、OAuth IPv6 ULA 与 `*.localhost`。
- 认证：错误码统一为 INVALID_CREDENTIALS；限流 key trim+小写+SHA-256、组织范围；bcrypt cost 10、72 字节上限、未知账号 dummy hash；登录后 `changeSessionId()`；安全密码独立因素且登录成功不清除。
- Token：`JwtAccessTokenService.verify` 严格校验 iss/aud/exp/nbf/token_use、pv 与 sid 回查；签发算法限 RS/ES/PS；refresh token 32 字节 SecureRandom、只存哈希、CAS 单次消费、重用撤销 family；`kudos.crypto.default-key` 生产无默认值。
- 联合登录：state 服务端生成、绑会话、一次性；强制 PKCE；id_token 由 Spring 校验；回调重定向只用服务端配置；不按 email 合并账号；WebAuthn challenge 一次性、rpId/origin、signCount 双重检查；Email OTP 存 HMAC、常数时间比较。
- 数据层：Ktorm/JDBC 全参数化；排序 `@Sortable` 白名单；payload 不可注入 Criteria；加密列禁止 LIKE/范围；Mongo 用 `Pattern.quote`；Redis Lua 固定脚本。
- 反序列化：`StreamMessageSerialization` 精确类名白名单与大小上限；Jackson 无 default typing；无 XStream/SnakeYAML/Kryo/Hessian。
- Web：CORS 默认拒绝且禁止 credentials+通配；路径规范化后拒绝 `..`，`/api/admin` 强制鉴权且 fail-closed；全局异常不回显；Spring WebSocket 同源、64KB 上限。
- 文件/基础库：`XmlKit` 已防 XXE；无 zip 解压（无 zip slip）；Content-Type 白名单；MinIO 无 presigned、无匿名读；邮件头 CRLF 被拒；`RandomStringKit` 用 SecureRandom。
- 供应链：未发现私钥或云密钥（含 git 历史）；SQL 迁移无默认管理员；无 `.github/workflows`；仓库均 https。
