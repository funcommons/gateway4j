# ADR-016：CI 安全门禁——gitleaks 全历史 + trivy fs

## 状态

已采纳（本地同口径验证；2026-12-03，S18-B6。远端 CI 首跑结果未在契约回填，按「本地同口径验证通过」口径记录）

## 背景

仓库公开、依赖面广（trivy fs 首扫 86 条后端 + 13 条 npm HIGH/CRITICAL），E2E 证据历史上有 dev JWT 入库（见 ADR-013）。候选方案：

1. 只做依赖升级不定门禁：修复会回退（新依赖再引入漏洞无拦截）
2. 门禁扫一切（fat jar + fs + 镜像）：fat jar 扫描在 trivy 0.70 fs 模式下静默空扫
3. gitleaks 全历史（阻塞）+ trivy fs（阻塞）+ 例外清单带到期时间

## 决策

采用方案 3（`.github/workflows/ci.yml` 两个 job）：

- `security-secrets`：gitleaks-action **v3**（v2 跑 Node 20，GitHub 已于 2026-09-16 从托管 runner 移除），**全历史**扫描，阻塞；个人账号 `GITLEAKS_LICENSE` 留空
- `security-vuln`：trivy fs 扫 `vuln,secret,misconfig`，severity HIGH/CRITICAL、exit-code 1、ignore-unfixed、timeout 15m，例外经 `trivyignores: .trivyignore.yaml`
- **fat jar 不扫**：trivy 0.70 的 fs 模式对独立 jar 静默空扫（v0.70 / v0.77、Linux / macOS 7 次实验，连 java-db 都不触发）——image 扫描留 S19 部署资产落地后再评估
- **例外必须到期**：`.trivyignore.yaml` 3 条（CVE-2026-47884 / 47890 / 47892，Spring 6.2.x webmvc / webflux 无 OSS 修复、fix 仅 7.0.9），`expired_at: 2027-03-01`——到期自动复红，不允许无限期漂白；文件必须 .yaml 结尾 + `vulnerabilities:` 分组 + RFC3339 完整时间（裸日期被静默丢弃）
- `.gitleaks.toml` 只做最小路径 allowlist（每组附事实依据，见 ADR-013）；既有 job 与 nightly 的 Node 20 action 升版（checkout@v7 / setup-node@v7 / setup-java@v6）
- 本地用 Docker 镜像 `aquasec/trivy` / `zricethezav/gitleaks` 跑同口径验证，CI 落地前先红后绿

## 理由

- 门禁的价值在「回退即红」：S18-B8 依赖清零之前 CI 合入即红（86 + 13 条），是刻意的——先立门禁再清依赖，防止清完又漏进
- 例外清单没有到期语义就是永久漂白：expired_at 让「当时确实没有修复版」的例外自动重新接受审视

## 后果

- **正面**：密钥与 HIGH/CRITICAL 漏洞两个面都有阻塞门；B8 清零后 `trivy fs` rc=0
- **负面**：fat jar 内的依赖不直接被扫（由 fs 扫 pom 依赖图覆盖，锁定同一份依赖树）；Spring 6.2.x 三条 CRIT 待 Boot 4 评估（trivyignore 2027-03-01 到期复红）；远端 CI 需跑通后回填首跑证据
- **被否决**：方案 1（无门禁，修复会回退）；扫描 fat jar（7 次实验实锤静默空扫，虚假绿灯比不扫更危险）；gitleaks v2（Node 20 runner 移除，job 必挂）
- **实播证据**：契约 §16.1 S18-B6（本地全历史 no leaks found；trivy rc=0 于 B8 后；action v3 选型与 trivyignore schema 三坑实录）、B8（`cbd1376` Maven 14 包 + `0a619fa` npm，trivy fs rc=0）
