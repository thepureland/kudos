# Kudos 安全审计与修复记录

日期：2026-10-24（Asia/Tokyo）。范围为本地 `kudos`、`kudos-console-ui`、`kudos-ai` 三个独立仓库。按要求启用 3 个并行 agent，分别检查认证授权、基础库与横切能力、前端与 AI；主 agent 检查用户密码流程、复核改动并统一执行后端验证。初始三个仓库均无未提交改动。按用户要求，安全修复分别提交到对应仓库；提交记录以各仓库 Git 历史为准。本次未部署。

## 已确认并修复的问题

风险等级按代码能够被相应入口使用时的影响评估；这不是对所有生产部署的可利用性结论。

| 问题 | 风险与证据 | 修复 |
| --- | --- | --- |
| 方法权限校验在 JDK 代理下失效 | 高：切面从接口 Method 读取注解，遗漏实际实现方法或实现类上的 `@RequiresPermission`，可能直接调用受保护方法。 | 使用 Spring 的实际目标方法解析及合并注解查找；用真实 JDK 代理验证无权限拒绝、目标方法未执行以及有权限正常执行。 |
| 本地存储符号链接与目录穿越 | 高：原代码只做规范化与根目录前缀判断，根下链接能够指向外部文件；`..` 还可在根目录内切换 bucket/tenant。 | 共用路径策略在规范化前拒绝穿越、绝对路径、驱动器前缀等，并拒绝根目录下的现存及悬空符号链接；叶子文件读写使用 `NOFOLLOW_LINKS`；压缩后重新校验真实输出路径。 |
| SVG 渲染加载外部资源 | 高（输入 SVG 不可信时）：用原 `UserAgentAdapter` 离线复现从临时 `file:` SVG 读取并渲染红色图形。 | 限制资源为内嵌 `data:` 和文档片段，拒绝外部文件/网络、DTD 与脚本；使用无实际服务的合成文档基准 URI。保留内联图形、内嵌 SVG 和渐变/引用功能。 |
| 密码进入 URL | 中：账号重置密码、数据源密码加密等操作通过 query 传输敏感值，可能被访问日志记录。 | 前端增加 POST form body 传输，兼容后端 `@RequestParam`。同时将数据源重置接口从 GET 改为 POST，并修正参数名为 `newPassword`。 |
| 密码复核与改密没有限流 | 中：四个 verify/change 方法直接校验密码，绕过登录流程的请求与失败次数限制。获得会话后可持续猜测登录密码或独立安全密码。 | verify/change 共用请求限制及对应密码失败窗口；安全密码使用独立 `SECURITY_PASSWORD` 因素，默认 5 次失败、900 秒窗口。成功验证仅清除该因素；登录成功保留安全密码失败记录。布尔验证返回 false，改密被限制时返回新增的 `RATE_LIMITED`。 |
| 内存认证存储无限增长 | 中：无 Redis 时，OTP challenge 不全局清理到期记录，认证限流只清理当前 key；不断产生新主体可保留大量过期项。 | 两个存储增加到期索引和原子容量限制，默认分别为 10,000 和 100,000 项；满载拒绝新 key，保留有效计数以免重置攻击者预算。 |
| OAuth 本地地址校验绕过 | 中：JDK 的 `isSiteLocalAddress` 不覆盖 IPv6 ULA；本地复现 `fc00::1`、`fd12::1` 不触发旧拒绝标志。 | 补充 `fc00::/7` 检查，并拒绝 `localhost.` 及 `*.localhost` 别名。 |
| AI 测试服务暴露到全部网卡 | 中：Milvus/MinIO 测试 Compose 的四个发布端口绑定所有接口，包含无认证服务和默认测试凭证。 | 四个端口显式绑定 `127.0.0.1`；保留本机测试使用方式。 |
| npm 依赖已知漏洞 | 高：获得用户专项授权后，官方 `npm audit` 检出 2 个高风险依赖项：`vite@8.3.0`（6 条公告，涉及开发服务器文件访问、跨源脚本及部分平台的编辑器命令执行）和 `source-map-js@1.2.1`（indexed source map 拒绝服务）。 | Vite 升级到 `8.3.5`，清单最低范围同步为 `^8.3.5`；`source-map-js` 升级到 `1.2.2`，更新相关锁文件项。仅升级同系列补丁，未使用 `--force` 或新增 overrides。官方复扫 0 个已知漏洞。 |

## 主要改动入口

- `kudos-ability/kudos-ability-security/kudos-ability-security-enforcement/.../RequiresPermissionAspect.kt`
- `kudos-ability/kudos-ability-file/kudos-ability-file-local/.../LocalFilePaths.kt` 及三个文件服务
- `kudos-base/src/io/kudos/base/image/ImageKit.kt`
- `kudos-ms/kudos-ms-user/kudos-ms-user-core/.../PassportService.kt` 及认证限流相关契约/实现
- `kudos-ms/kudos-ms-auth/kudos-ms-auth-provider-email-otp/.../InMemoryEmailOtpChallengeStore.kt`
- `kudos-ms/kudos-ms-auth/kudos-ms-auth-provider-oauth2/.../ProviderEndpointValidator.kt`
- `../kudos-console-ui/webApp/src/api/httpClient.ts`、`utils/backendRequest.ts` 及账号/数据源页面
- `../kudos-console-ui/webApp/package.json`、`../kudos-console-ui/package-lock.json`
- `../kudos-ai/kudos-ai-test/kudos-ai-test-container/resources/milvus/docker-compose-milvus.yml`

## 验证

后端使用 Gradle Wrapper、JDK 25、离线缓存执行；测试未上传构建扫描。

| 验证范围 | 状态 |
| --- | --- |
| 用户密码/限流、既有 Passport 单元测试及组织模式回归 | 68 项通过，包含登录成功不能清除安全密码限流的完整流程 |
| `RequiresPermissionAspectTest` | 3 项通过 |
| `InMemoryEmailOtpChallengeStoreTest` | 4 项通过 |
| `ProviderEndpointValidatorTest` | 3 项通过 |
| 本地文件服务与 `LocalFilePathSecurityTest` | 33 项通过，无跳过，包含压缩后的真实路径及符号链接检查 |
| SVG 安全及既有 ImageKit 回归 | 22 项通过 |
| `npm run test:security` | 27 项通过，含新增 POST 表单与敏感信息不进入 URL 的传输测试 |
| `npm run build`、`npm run build:sys` | 均通过，包含 TypeScript 与 Vite 构建 |
| 完整 `npm audit --registry=https://registry.npmjs.org --json`（包含开发依赖） | 修复前 2 个高风险项，修复后各级别均为 0，退出码 0；未忽略公告 |
| source-map-js 恶意输入烟测 | 超大、Infinity、负数、非整数 4 类 section offset 被拒绝；正常 source map 重建通过 |
| Vite 文件越界安全烟测 | 仅监听 `127.0.0.1`，临时 root 内正常模块返回 200；root 外合成秘密文件的 `?vite-wasm-instance` 请求返回 403，响应不包含秘密、其前四字节或对应十六进制字节。测试后关闭服务器并清理 fixture |
| AI Compose 配置 | `docker compose config` 有效，JSON 检查四个端口均为 loopback |
| 三仓库 `git diff --check` | 通过 |

后端合计 133 项通过，0 失败、0 跳过；前端合计 27 项通过。后端 XML 结果保存在根项目 `build/<module>/test-results/test/` 下。

依赖审计证据保存在本机 `/tmp/kudos-npm-audit-authorized.json`（修复前）、`/tmp/kudos-npm-audit-after-fix.json`（修复后）。本轮前端安全测试及两个构建均在升级后的依赖下重新执行。

## 检查边界与未完成项

- 这次以源码审计和针对性回归为主，未执行全部微服务、数据库、浏览器和 AI 容器集成测试，也未对外部生产服务进行攻击测试。
- 本地存储根目录及其父目录由部署方可信管理；现有检查不承诺抵御拥有本地目录写权限的攻击者并发替换父目录的竞态。
- OAuth 地址校验修复覆盖上述字面地址和别名；域名 DNS rebinding 与 HTTP 客户端重定向仍需要连接层/出站网络策略，不应据本次修复宣称所有 SSRF 风险已消除。
- SVG 内嵌位图格式的可用性受既有 Batik codec 配置影响；本次没有为新增格式支持增加依赖。正常功能回归使用内嵌 SVG 和文档片段。
- npm 依赖扫描已在用户明确授权后完成；0 个已知漏洞反映本次扫描时 npm 官方数据库和当前锁文件的结果。当前 `server.host: true` 仍支持通过网络访问开发服务器；Vite 公告按各自操作系统、文件路径及 middleware 条件评估。没有对不满足当前 macOS/SPA 环境条件的公告声称完成攻击复现。

## 参考

- [Spring MVC：`@RequestParam` 支持请求参数与表单](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-methods/requestparam.html)
- [RFC 4193：IPv6 Unique Local 地址](https://www.rfc-editor.org/rfc/rfc4193.html)
- [OWASP Authentication Cheat Sheet：认证尝试限流](https://github.com/OWASP/CheatSheetSeries/blob/master/cheatsheets/Authentication_Cheat_Sheet.md)
- [Vite 8.3.3：本次涉及的 Vite 安全修复首次发布版本](https://github.com/vitejs/vite/releases/tag/v8.3.3)
- [Vite 维护者公告：Wasm 查询文件越界](https://github.com/vitejs/vite/security/advisories/GHSA-vfpm-58rq-9qcg)
- [source-map-js 1.2.2：CVE-2026-93749 修复](https://github.com/7rulnik/source-map-js/releases/tag/v1.2.2)
