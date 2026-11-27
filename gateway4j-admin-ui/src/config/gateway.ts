/**
 * S13-U6：网关数据面地址常量（调试台「复制为 curl」的目标 base）。
 *
 * 口径 = admin 侧 DebugReplayService 的 `gateway4j.debug.gateway-base-url`
 * （application.yml: `${GATEWAY4J_GATEWAY_URL:http://127.0.0.1:9300}`）——前端读不到
 * 服务端环境变量，取其缺省值的 localhost 同义名（CLAUDE.md：网关端口 = 9300）。
 * 复制的 curl 必须打网关：管理端 9301 / 前端 dev 9302 都不是流量入口。
 */
export const GATEWAY_BASE_URL = 'http://localhost:9300'
