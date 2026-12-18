# 可视化网关 - 数据库设计

## 1. 基础信息

| 项 | 值 |
|---|---|
| 项目名称 | 可视化网关（gateway4j） |
| 数据库 | PostgreSQL 16+ |
| 字符集 | UTF-8 |
| 排序规则 | 默认（C / POSIX 敏感场景用 `und-x-icu`） |
| ORM | MyBatis-Plus |
| 连接池 | Druid |
| Schema 事实源 | `gateway4j-admin-boot/src/main/resources/db/migration/V1.0.0__init_schema.sql`（13 张父表）+ `V1.1.0__seed_demo_data.sql`（演示种子） |
| 关联文档 | `docs/product/prd.md`（PRD）、`docs/architecture/technical-design.md`（技术方案）、`docs/architecture/overview.md`（架构总览） |

### 1.1 修订历史

| 版本号 | 修订日期 | 修订内容摘要 |
|---|---|---|
| V1.0.0 | 2026-07-13 | 初始化数据库设计，核心表结构与规范 |
| V2.0.0 | 2026-12-18 | 按压扁后的实际 schema（`V1.0.0__init_schema.sql` / `V1.1.0__seed_demo_data.sql`）重写：删除 6 张已不存在表（gw_route_canvas 与 5 张用户/角色/权限表）、补 `gw_import_snapshot` / `audit_log`、`gw_route` DDL 校准（host/tags/environment、route_name VARCHAR(255)、唯一索引 uk_route_environment_name）、迁移引用收敛为 2 个。**历史迁移 V1.2.0~V1.10.0 已随 `2f31b12` 压扁删除**，其演进过程只存在于 git 历史，本文档不再引用 |

> **列注释口径**：压扁后的 `V1.0.0__init_schema.sql` 只含 `COMMENT ON TABLE` 与 `updated_at`
> 触发器（无逐列 COMMENT）。本文各表 DDL 块内的 `COMMENT ON COLUMN` 行是**文档注记**
> （列语义说明），不是迁移脚本内容。

---

## 2. 全局规范

### 2.1 命名规范

| 类型 | 规范 | 示例 |
|---|---|---|
| 表名 | 小写+下划线，模块前缀，≤ 32 字符 | `gw_route` |
| 字段名 | 小写+下划线，≤ 32 字符 | `route_name` |
| 索引 | `idx_字段1_字段2` / `uk_字段1_字段2` | `idx_route_type` |
| 状态/类型字段 | VARCHAR，大写英文值 | `'DRAFT'` / `'PUBLISHED'` |
| 金额 | NUMERIC(M,D)，禁 float/double | - |
| 时间 | TIMESTAMPTZ | - |
| JSON | JSONB + GIN 索引 | - |

> **注**：本系统无金额字段，不适用 numeric(M,D) 规范。审计表不走 `gw_` 前缀——
> `audit_log` 由 framework4j-audit JdbcAuditSink 直接约定表名。

### 2.2 必备字段

| 表类型 | id | created_at | updated_at | is_deleted |
|---|---|---|---|---|
| 实体 / 事务表 | BIGINT（雪花） | ✅ | ✅ | ✅ |
| 关系表 | BIGSERIAL | ✅ | - | - |
| 扩展表 | BIGSERIAL（低频扩展表可用自增） | ✅ | ✅ | ✅ |
| 配置 / 字典表 | BIGSERIAL + code UNIQUE | ✅ | ✅ | - |
| 日志表 | BIGSERIAL | ✅ | ✅（可选） | - |

※ 关系表含可变字段（如 JSONB 配置）或需软删除时，增加 updated_at 和 is_deleted，如 gw_route_plugin_binding。

### 2.3 通用字段定义

```sql
-- 主键（实体/事务表用雪花 ID）
id BIGINT NOT NULL,

-- 主键（关系/日志/字典表用自增）
id BIGSERIAL,

-- 时间字段
created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

-- 逻辑删除（实体/事务/扩展表必备）
is_deleted SMALLINT NOT NULL DEFAULT 0,  -- 0=未删除 1=已删除
```

### 2.4 updated_at 自动更新触发器

```sql
-- 通用触发器函数（V1.0.0__init_schema.sql 头部统一创建）
CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- 每张需要 updated_at 的表绑定
CREATE TRIGGER trg_gw_route_updated_at
    BEFORE UPDATE ON gw_route
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
```

### 2.5 部分唯一索引（逻辑删除场景）

PostgreSQL 原生支持部分索引（Partial Index），无需虚拟列：

```sql
CREATE UNIQUE INDEX uk_route_environment_name ON gw_route (environment, route_name) WHERE is_deleted = 0;
```

### 2.6 JSONB 字段规范

- 统一命名 `attributes`（如需动态属性；gateway4j 实际用 `config` / `binding_config` / `metadata` / `layout_json` / `snapshot_data`）
- 必须 `NOT NULL DEFAULT '{}'::jsonb`
- 必须配 GIN 索引：`CREATE INDEX idx_xxx_attributes ON xxx USING GIN (attributes)`
- 内部必须是 Object `{}`，禁裸数组

※ 若 JSONB 列仅按主键整行读取、从不按 JSON 路径查询，可省略 GIN 索引，但需在 DDL 注释中说明理由。
**当前豁免清单**：`gw_route.metadata`（整行读取 + SCG metadata 透传，无 JSON 路径查询，未建 GIN）。

### 2.7 查询规范

- **禁止 `SELECT *`**：所有查询必须明确指定列名，避免新增字段导致性能问题或敏感数据泄露

---

## 3. ER 关系

```mermaid
erDiagram
    gw_route ||--o{ gw_route_condition : "1:N 分发条件"
    gw_route ||--o{ gw_route_plugin_binding : "1:N 路由段位置（S24；共享段位置 route_id 为空，不入此关系）"
    gw_route ||--o{ gw_route_predicate : "1:N 路由级 SCG 谓词"
    gw_route ||--o{ gw_route_filter : "1:N 路由级 SCG 过滤器"
    gw_route ||--o{ gw_route : "1:N 自引用嵌套"

    gw_plugin ||--o{ gw_plugin_group_item : "1:N 分组成员"
    gw_plugin ||--|| gw_plugin_jar : "1:1 JAR扩展"
    gw_plugin ||--|| gw_plugin_groovy : "1:1 Groovy扩展"

    gw_config_push_log }o--|| gw_route : "推送路由配置"
    gw_config_push_log }o--|| gw_plugin : "推送插件配置"

    gw_ui_layout {
        VARCHAR layout_key PK "布局业务键（现仅 route-topology）"
        JSONB layout_json "节点位置（视图状态）"
        BIGINT version "乐观版本（SQL 内自增）"
    }

    gw_import_snapshot {
        BIGSERIAL id PK "主键"
        JSONB snapshot_data "导入快照全文"
        INT route_count "快照路由数"
    }

    audit_log {
        BIGSERIAL id PK "主键"
        VARCHAR action "动作"
        VARCHAR actor "操作者"
        VARCHAR hash "哈希链当前值"
    }

    gw_route {
        BIGINT id PK "主键（雪花ID）"
        VARCHAR route_name "路由名称"
        VARCHAR route_type "DISPATCH/BACKEND"
        VARCHAR host "域名节点 Host（四层拓扑 DOMAIN 一等字段）"
        VARCHAR path "匹配路径"
        VARCHAR upstream_url "后端地址"
        VARCHAR tags "标签（逗号分隔）"
        VARCHAR environment "环境（唯一键组成）"
        VARCHAR status "DRAFT/PUBLISHED/OFFLINE/CHANGING"
        JSONB metadata "路由元数据（node_role 等）"
    }

    gw_route_condition {
        BIGSERIAL id PK "主键"
        BIGINT route_id FK "所属路由"
        BIGINT target_route_id FK "目标路由"
        VARCHAR condition_type "13 类型（见 §9.7）"
    }

    gw_route_plugin_binding {
        BIGSERIAL id PK "主键（位置行）"
        BIGINT route_id FK "位置所属路由（NULL=共享段位置，对所有路由生效）"
        BIGINT plugin_id FK "插件定义ID"
        JSONB binding_config "位置覆盖配置"
    }

    gw_route_predicate {
        BIGSERIAL id PK "主键"
        BIGINT route_id FK "所属路由"
        VARCHAR definition "SCG shortcut 定义串"
        INT sort_order "同路由内求值顺序"
    }

    gw_route_filter {
        BIGSERIAL id PK "主键"
        BIGINT route_id FK "所属路由"
        VARCHAR definition "SCG filter 定义串"
        INT sort_order "同路由内执行顺序"
    }

    gw_plugin {
        BIGINT id PK "主键（雪花ID）"
        VARCHAR plugin_name "插件名称"
        VARCHAR plugin_id "插件唯一标识"
        VARCHAR plugin_type "BUILTIN/JAR/GROOVY/GROUP"
        VARCHAR status "ENABLED/DISABLED/UNINSTALLED"
    }

    gw_plugin_jar {
        BIGSERIAL id PK "主键"
        BIGINT plugin_id FK "插件ID"
        VARCHAR jar_path "JAR文件路径"
        VARCHAR main_class "主类全限定名"
    }

    gw_plugin_groovy {
        BIGSERIAL id PK "主键"
        BIGINT plugin_id FK "插件ID"
        TEXT script_content "Groovy脚本"
        VARCHAR compile_status "PENDING/SUCCESS/FAILED"
    }

    gw_plugin_group_item {
        BIGSERIAL id PK "主键"
        BIGINT group_plugin_id FK "分组插件ID"
        BIGINT member_plugin_id FK "成员插件ID"
    }

    gw_config_push_log {
        BIGSERIAL id PK "主键"
        VARCHAR config_type "ROUTE/PLUGIN/GLOBAL_PLUGIN"
        BIGINT config_id "配置对象ID"
        VARCHAR push_status "PENDING/SUCCESS/FAILED"
    }
```

> **已删除的关系子图（2f31b12）**：`gw_route_canvas`（1:1 画布）与用户/角色/权限五表
> （gw_user / gw_role / gw_user_role_rel / gw_permission / gw_role_permission_rel）均无 DDL、
> 无实体、无控制器，ER 关系已随之移除。管理面鉴权 = `application.yml` 单管理员账密。

---

## 4. 表清单

> 与 `V1.0.0__init_schema.sql` 逐表核对（13 张父表；`gw_config_push_log_default` 为其默认分区，不计表）。

| # | 表名 | 表类型 | 预估行量 | 主键策略 | 索引数量 |
|---|---|---|---|---|---|
| 1 | gw_route | 事务表 | ≤ 1,000 | BIGINT 雪花 | 4 |
| 2 | gw_route_condition | 关系表 | ≤ 10,000 | BIGSERIAL | 3 |
| 3 | gw_route_predicate | 关系表 | ≤ 10,000 | BIGSERIAL | 1 |
| 4 | gw_route_filter | 关系表 | ≤ 10,000 | BIGSERIAL | 1 |
| 5 | gw_plugin | 实体表 | ≤ 200 | BIGINT 雪花 | 4 |
| 6 | gw_plugin_jar | 扩展表 | ≤ 100 | BIGSERIAL | 1 |
| 7 | gw_plugin_groovy | 扩展表 | ≤ 100 | BIGSERIAL | 1 |
| 8 | gw_plugin_group_item | 关系表 | ≤ 500 | BIGSERIAL | 1（+UNIQUE 约束） |
| 9 | gw_route_plugin_binding | 关系表 | ≤ 10,000 | BIGSERIAL | 4 |
| 10 | gw_ui_layout | 扩展表 | ≤ 10 | VARCHAR(40) 业务键 | 0 |
| 11 | gw_import_snapshot | 扩展表 | ≤ 1,000 | BIGSERIAL | 0 |
| 12 | gw_config_push_log | 日志表（分区） | ≤ 1,000,000/月 | (id, created_at) | 2 |
| 13 | audit_log | 日志表 | ≤ 1,000,000 | BIGSERIAL | 2 |

---

## 5. 表结构

### 5.1 gw_route - 路由配置（事务表）

```sql
CREATE TABLE gw_route (
    id              BIGINT       NOT NULL,
    route_name      VARCHAR(255) NOT NULL,
    route_type      VARCHAR(20)  NOT NULL,          -- DISPATCH / BACKEND
    host            VARCHAR(255) DEFAULT NULL,      -- 域名节点 Host（DOMAIN 一等字段，四层拓扑）
    path            VARCHAR(500) DEFAULT NULL,
    upstream_url    VARCHAR(500) DEFAULT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',  -- DRAFT / PUBLISHED / OFFLINE / CHANGING
    parent_route_id BIGINT       DEFAULT NULL,
    sort_order      INT          NOT NULL DEFAULT 0,
    remark          VARCHAR(200) DEFAULT NULL,
    tags            VARCHAR(200) NOT NULL DEFAULT '',
    metadata        JSONB        NOT NULL DEFAULT '{}'::jsonb,   -- SCG RouteDefinition.metadata 同义 + node_role
    environment     VARCHAR(20)  NOT NULL DEFAULT 'default',
    config_version  BIGINT       NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted      SMALLINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_route_environment_name ON gw_route (environment, route_name) WHERE is_deleted = 0;
CREATE INDEX idx_route_type ON gw_route (route_type);
CREATE INDEX idx_route_status ON gw_route (status);
CREATE INDEX idx_parent_route ON gw_route (parent_route_id);
-- metadata 列：未建 GIN 索引（当前无按 JSON 路径的查询场景，按 §2.6 豁免条款省略；
-- 后续若引入 metadata 键检索再补建）

CREATE TRIGGER trg_gw_route_updated_at
    BEFORE UPDATE ON gw_route
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_route IS '路由配置';
```

列语义注记：

| 列 | 说明 |
|---|---|
| id | 主键（雪花 ID）；种子数据使用负数占位（V1.1.0：-100~-304） |
| route_name | 路由名称（同环境内唯一） |
| route_type | DISPATCH（分发路由）/ BACKEND（后置路由） |
| host | 域名节点 Host：四层拓扑（网关→域名→路径/条件→服务）中 DOMAIN 节点的一等字段（如 `api.example.com`、`*.demo.example.com`）；非 DOMAIN 节点为 NULL |
| path | 匹配路径（后置路由必填）；SCG PathPattern 语义（S12-2 起统一） |
| upstream_url | 后端服务地址（后置路由必填）；批量端点下由 uri 原样落库 |
| status | 状态：DRAFT/PUBLISHED/OFFLINE/CHANGING |
| parent_route_id | 父路由 ID（分发路由树嵌套） |
| sort_order | 同一父路由下排序；批量端点的 order 落此列 |
| tags | 标签（逗号分隔，默认空串） |
| metadata | JSONB 自由键值对：对应 SCG RouteDefinition.metadata；四层拓扑用 `node_role` 区分 DOMAIN/RULE/SERVICE |
| environment | 环境（默认 `default`）；与 route_name 组成唯一键 |

> **路由准入谓词（S12-1）**：`gw_route.path` 是该路由的 **Path 谓词**（SCG PathPattern
> 语义，尾斜杠按 SCG `matchTrailingSlash=true` 统一）；其余准入谓词（Host / Method /
> Cookie / Header / Query / RemoteAddr / XForwardedRemoteAddr / After / Before / Between）
> 落在 **`gw_route_predicate`**（见 §5.15），引擎注册时与 Path 谓词 **AND 组合**。
>
> **路由级 filter（S12-7b）**：SCG 原生 filter 定义串落在 **`gw_route_filter`**（见 §5.16）；
> **`gw_route.metadata`**（JSONB）承载 SCG `RouteDefinition.metadata` 的自由键值对。
> 三者合起来 = 一条 SCG `RouteDefinition` 在 gateway4j 侧的完整落库形态
> （`uri` → `upstream_url`；`order` → `sort_order`；`predicates` → `path` + `gw_route_predicate`；
> `filters` → `gw_route_filter`；`metadata` → `metadata`）。

### 5.2 gw_route_condition - 分发条件（关系表）

```sql
CREATE TABLE gw_route_condition (
    id               BIGSERIAL,
    route_id         BIGINT       NOT NULL,
    target_route_id  BIGINT       NOT NULL,
    condition_type   VARCHAR(20)  NOT NULL,   -- 13 类型，见 §9.7
    operator         VARCHAR(20)  NOT NULL,   -- EQ / NE / CONTAINS / REGEX / EXISTS / GT / LT
    condition_key    VARCHAR(200) DEFAULT NULL,
    condition_value  VARCHAR(500) DEFAULT NULL,
    priority         INT          NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);

CREATE INDEX idx_condition_route ON gw_route_condition (route_id);
CREATE INDEX idx_condition_target ON gw_route_condition (target_route_id);
CREATE INDEX idx_condition_route_priority ON gw_route_condition (route_id, priority);

COMMENT ON TABLE gw_route_condition IS '分发条件';
```

> **condition_type 13 类口径**：与 `gateway4j-common` 的 `ConditionType` 枚举一致
> （HEADER/PATH/QUERY/BODY/GROOVY/WEIGHT/HOST/METHOD/COOKIE/REMOTE_ADDR/AFTER/BEFORE/BETWEEN，
> 对齐 Spring Cloud Gateway predicate 全集；类型 key/value 口径见 §9.7）。历史迁移
> `V1.5.3__condition_type_scg_predicates.sql` 已压扁；压扁后的 V1.0.0 无逐列 COMMENT。

### 5.3 gw_plugin - 插件定义（实体表，S24 起行 = 定义）

```sql
CREATE TABLE gw_plugin (
    id             BIGINT       NOT NULL,
    plugin_name    VARCHAR(50)  NOT NULL,
    plugin_id      VARCHAR(50)  NOT NULL,       -- 如 security、rate-limiter（'-post' 后缀已废止）
    plugin_type    VARCHAR(20)  NOT NULL,       -- BUILTIN / JAR / GROOVY / GROUP
    status         VARCHAR(20)  NOT NULL DEFAULT 'DISABLED',  -- ENABLED / DISABLED / UNINSTALLED（定义总开关）
    config         JSONB        NOT NULL DEFAULT '{}'::jsonb,  -- 定义配置 [ENCRYPT: 规划，见 §6]
    remark         VARCHAR(200) DEFAULT NULL,
    config_version BIGINT       NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted     SMALLINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_plugin_name ON gw_plugin (plugin_name) WHERE is_deleted = 0;
CREATE UNIQUE INDEX uk_plugin_id ON gw_plugin (plugin_id) WHERE is_deleted = 0;
CREATE INDEX idx_plugin_type ON gw_plugin (plugin_type);
CREATE INDEX idx_plugin_config ON gw_plugin USING GIN (config);

CREATE TRIGGER trg_gw_plugin_updated_at
    BEFORE UPDATE ON gw_plugin
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_plugin IS '插件定义';
```

> **行 = 定义（S24 位置模型，ADR-023）**：本表只承载「类型与默认配置」——`scope`、
> `sort_order`、`plugin_phase` 列均已不存在（历史演进见 git 历史与 ADR-022/023）。
> 「在哪生效、什么顺序、什么覆盖配置」全部是 `gw_route_plugin_binding` 位置行（§5.7）的属性。
> 插件链执行序唯一来源 = **`gw_route_plugin_binding.sort_order`**（共享段 / 路由段各自
> 升序、同值按 binding id 兜底），与 `GatewayPlugin.order()`（实例元数据）无关。

### 5.4 gw_plugin_jar - JAR 插件（扩展表）

```sql
CREATE TABLE gw_plugin_jar (
    id          BIGSERIAL,
    plugin_id   BIGINT       NOT NULL,
    jar_path    VARCHAR(500) NOT NULL,
    jar_md5     VARCHAR(32)  NOT NULL,
    main_class  VARCHAR(200) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted  SMALLINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_plugin_jar_plugin_id ON gw_plugin_jar (plugin_id) WHERE is_deleted = 0;

CREATE TRIGGER trg_gw_plugin_jar_updated_at
    BEFORE UPDATE ON gw_plugin_jar
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_plugin_jar IS 'JAR 插件';
```

> `main_class` 为装载提示之一：引擎装载顺序 = `META-INF/services/fun.commons.gateway4j.plugin.api.GatewayPlugin`
> → `main_class` → 全扫描（见 `docs/architecture/technical-design.md` §5.2.4）。

### 5.5 gw_plugin_groovy - Groovy 插件（扩展表）

```sql
CREATE TABLE gw_plugin_groovy (
    id             BIGSERIAL,
    plugin_id      BIGINT      NOT NULL,
    script_content TEXT        NOT NULL,
    script_md5     VARCHAR(32) NOT NULL,
    compile_status VARCHAR(20) NOT NULL DEFAULT 'PENDING',  -- PENDING / SUCCESS / FAILED
    compile_error  TEXT        DEFAULT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted     SMALLINT    NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_plugin_groovy_plugin_id ON gw_plugin_groovy (plugin_id) WHERE is_deleted = 0;

CREATE TRIGGER trg_gw_plugin_groovy_updated_at
    BEFORE UPDATE ON gw_plugin_groovy
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_plugin_groovy IS 'Groovy 插件';
```

### 5.6 gw_plugin_group_item - 分组插件项（关系表）

```sql
CREATE TABLE gw_plugin_group_item (
    id               BIGSERIAL,
    group_plugin_id  BIGINT NOT NULL,
    member_plugin_id BIGINT NOT NULL,
    sort_order       INT    NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE (group_plugin_id, member_plugin_id)
);

CREATE INDEX idx_group_plugin ON gw_plugin_group_item (group_plugin_id);

COMMENT ON TABLE gw_plugin_group_item IS '分组插件项';
```

> **S24 位置模型**：成员各取**自己定义行**的配置（成员的生效配置 = 成员定义 ‖ 成员自己的
> 位置覆盖配置）；组的位置覆盖配置只作用于组本身（通用键，如 `on_error`），不下渗给成员。

### 5.7 gw_route_plugin_binding - 插件位置（关系表，S24 起承载共享段 / 路由段）

```sql
CREATE TABLE gw_route_plugin_binding (
    id             BIGSERIAL,
    route_id       BIGINT DEFAULT NULL,   -- NULL = 共享段位置（对所有路由生效）；非空 = 该路由的路由段位置
    plugin_id      BIGINT NOT NULL,       -- 插件定义行 id（gw_plugin.id）
    sort_order     INT    NOT NULL DEFAULT 0,
    binding_config JSONB  NOT NULL DEFAULT '{}'::jsonb,  -- 位置覆盖配置 [ENCRYPT: 规划，见 §6]
    created_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted     SMALLINT    NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_binding_shared_plugin ON gw_route_plugin_binding (plugin_id) WHERE route_id IS NULL AND is_deleted = 0;
CREATE UNIQUE INDEX uk_binding_route_plugin ON gw_route_plugin_binding (route_id, plugin_id) WHERE route_id IS NOT NULL AND is_deleted = 0;
CREATE INDEX idx_binding_route ON gw_route_plugin_binding (route_id);
CREATE INDEX idx_binding_config ON gw_route_plugin_binding USING GIN (binding_config);

CREATE TRIGGER trg_gw_route_plugin_binding_updated_at
    BEFORE UPDATE ON gw_route_plugin_binding
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_route_plugin_binding IS '插件位置绑定（NULL=共享段，非空=路由段）';
```

> **唯一性拆分**：`uk_binding_shared_plugin (plugin_id) WHERE route_id IS NULL AND is_deleted = 0`
> —— 共享段每个定义至多一条位置；`uk_binding_route_plugin (route_id, plugin_id) WHERE
> route_id IS NOT NULL AND is_deleted = 0` —— 每条路由每个定义至多一条位置。
> **位置迁移规则**（历史 V1.9.0 迁移）见 ADR-023；种子 = V1.0.0 的 9 条共享段位置 +
> V1.1.0 的 1 条路由段位置（-201 挂 rate-limiter）。

### 5.8 gw_route_canvas - 已删除

> **2f31b12 删除**：独立画布页与 `/v1/routes/{id}/canvas` 端点已随路由列表页退役，
> 本表无 DDL、无实体、无控制器；当前拓扑编排直接基于路由树 + `gw_ui_layout` 节点位置。
> 仓库内 `RouteService` / `RouteScgService` javadoc 仍提「画布行」，属残留注释（待代码清理）。

### 5.9 gw_config_push_log - 配置推送日志（日志表，按 created_at 范围分区）

```sql
CREATE TABLE gw_config_push_log (
    id             BIGSERIAL,
    config_type    VARCHAR(20)  NOT NULL,   -- ROUTE / PLUGIN / GLOBAL_PLUGIN
    config_id      BIGINT       NOT NULL,
    config_version BIGINT       NOT NULL,
    change_type    VARCHAR(20)  NOT NULL,   -- CREATE / UPDATE / DELETE / PUBLISH / OFFLINE
    instance_id    VARCHAR(50)  NOT NULL,
    push_status    VARCHAR(20)  NOT NULL DEFAULT 'PENDING',  -- PENDING / SUCCESS / FAILED
    error_message  VARCHAR(500) DEFAULT NULL,
    retry_count    INT          NOT NULL DEFAULT 0,
    confirmed_at   TIMESTAMPTZ  DEFAULT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    -- updated_at 仅用于推送重试时更新 push_status，日志行本身不可变
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

-- 当前实际分区：仅默认分区（历史分区策略未启用）
CREATE TABLE gw_config_push_log_default PARTITION OF gw_config_push_log DEFAULT;

CREATE INDEX idx_push_status ON gw_config_push_log (push_status, created_at);
CREATE INDEX idx_push_instance ON gw_config_push_log (instance_id, config_version);

CREATE TRIGGER trg_gw_config_push_log_updated_at
    BEFORE UPDATE ON gw_config_push_log
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_config_push_log IS '配置推送日志';
```

> **分区规划（未实施）**：文档早期草案按月建 `gw_config_push_log_YYYY_MM` 分区并建议
> pg_partman 管理；当前 `V1.0.0` 只建 DEFAULT 分区，行全部落默认分区。后续量级上来
> 再引入按月分区（历史分区可按保留策略 DROP）。

### 5.10 gw_user - 已删除

> **2f31b12 删除**：数据库用户体系整体下线（连同 gw_role / gw_user_role_rel /
> gw_permission / gw_role_permission_rel），改为 `application.yml` 单管理员账密
> （`gateway4j.admin.username` / `gateway4j.admin.password`，支持明文或 BCrypt；
> 环境变量 `GATEWAY4J_ADMIN_USERNAME` / `GATEWAY4J_ADMIN_PASSWORD`）。
> 轮换说明见 `docs/operations/secret-rotation.md`。

### 5.11 gw_role - 已删除

> 同 §5.10。角色语义仅剩登录响应里的固定 `roles: ["ROLE_ADMIN"]`（YML 单管理员）。

### 5.12 gw_user_role_rel - 已删除

> 同 §5.10。无任何 DDL / 实体 / 接口。

### 5.13 gw_permission - 已删除

> 同 §5.10。权限码体系（`route:read` 等）与 `/v1/permissions` 端点未随现行代码存在；
> 前端 `usePermission.ts` 仅返回登录态布尔（无权限码判定）。

### 5.14 gw_role_permission_rel - 已删除

> 同 §5.10。无任何 DDL / 实体 / 接口。

### 5.15 gw_route_predicate - 路由级 SCG 原生谓词（关系表，S12-1）

```sql
CREATE TABLE gw_route_predicate (
    id          BIGSERIAL    PRIMARY KEY,
    route_id    BIGINT       NOT NULL,
    definition  VARCHAR(500) NOT NULL,   -- SCG 原生 shortcut 定义串，如 Host=**.example.com
    sort_order  INT          NOT NULL DEFAULT 0,
    is_deleted  SMALLINT     NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_route_predicate_route ON gw_route_predicate (route_id);

CREATE TRIGGER trg_gw_route_predicate_updated_at
    BEFORE UPDATE ON gw_route_predicate
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_route_predicate IS '路由级 SCG 原生谓词';
```

**用途与口径（S12-1）**：

- 既有 `gw_route` 只有 `path` 一列时，路由注册只注册一个 PathPattern 谓词，其余
  host/method/cookie/remote-addr/时间窗条件全靠 gateway4j 自研 `RouteConditionMatcher`
  近似（9/13 类条件与 SCG 有可观测行为差异，且自研 matcher 表达不了 `host AND path`）。
  本表给每条路由挂若干条 **SCG 原生 shortcut 定义串**，引擎注册路由时用 SCG 自己的
  `RoutePredicateFactory` + `ConfigurationService` 绑定，并与 Path 谓词 **AND 组合**
  → 路由准入语义**由构造保证 100% 对齐**。
- **definition 语法**：`<谓词名>=<参数>[,<参数>...]`，解析器 = SCG 自己的
  `PredicateDefinition`（与 SCG YAML `predicates:` 同款）。支持 10 种谓词：
  `Host` / `Method` / `Cookie` / `Header` / `Query` / `RemoteAddr` /
  `XForwardedRemoteAddr` / `After` / `Before` / `Between`（语义与 SCG 原生工厂一一对应，
  详见 `docs/reference/api-contract.md` §19.2.2）。
- **失败语义（fail-closed，两类分流）**：未知谓词名 / 语法坏 → **跳过该谓词 + WARN**
  （同路由其余谓词照常生效）；已知谓词缺必填参数 / 参数值非法 → **该谓词恒不匹配 + WARN**
  （AND 链短路 → 整条路由永不被匹配，与 SCG「路由加载失败 → 不注册」效果等价）。
  参数值以 `#{` 开头的 **SpEL 表达式被显式拒绝**（不求值，判恒不匹配）。
- **与 `gw_route_condition` 的分工**：本表 = **路由准入层**（AND、SCG 原生）；
  `gw_route_condition` = **DISPATCH 分发层**（OR、gateway4j 扩展算子）。两者互不替代。

> **级联口径（已闭合）**：`RouteService#deleteRoute` 经 `RouteScgService#deleteDefinitions`
> 级联清除本表谓词行与 filter 行（早期「删除路由残留孤儿谓词行」的缺口已修复）。

### 5.16 gw_route_filter - 路由级 SCG 原生过滤器（关系表，S12-7b）

```sql
CREATE TABLE gw_route_filter (
    id          BIGSERIAL    PRIMARY KEY,
    route_id    BIGINT       NOT NULL,
    definition  VARCHAR(500) NOT NULL,   -- SCG 原生 filter 定义串，如 AddRequestHeader=X-Foo, bar
    sort_order  INT          NOT NULL DEFAULT 0,
    is_deleted  SMALLINT     NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_route_filter_route ON gw_route_filter (route_id);

CREATE TRIGGER trg_gw_route_filter_updated_at
    BEFORE UPDATE ON gw_route_filter
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_route_filter IS '路由级 SCG 原生过滤器';
```

**用途与口径（S12-7b）**：

- 与 `gw_route_predicate`（§5.15）**同构**：一张路由级「SCG 原生定义串」明细表，
  区别只在语义侧 —— 谓词决定「这条路由接不接这个请求」（AND 组合、准入层），
  filter 决定「请求通过后做什么」（请求/响应改写链，SCG `filters:` 的对应物）。
- **definition 语法**：`<名字>=<参数>[,<参数>...]`，解析器 = SCG 自己的 `FilterDefinition`
  （与 SCG YAML `filters:` 同款）。SCG 标准 `GatewayFilterFactory` 集合（4.3.2）含
  `AddRequestHeader` / `AddResponseHeader` / `RemoveRequestHeader` / `RemoveResponseHeader` /
  `SetStatus` / `RewritePath` / `SetPath` / `PrefixPath` / `RedirectTo` /
  `ModifyRequestBody` / `ModifyResponseBody` / `RequestRateLimiter` / `CircuitBreaker` /
  `Retry` / `RequestSize` / `PreserveHost` 等。
- **落库口径**：批量端点 `POST /v1/routes/batch`（见 `docs/reference/api-contract.md` §19.1）的
  `filters[]` **逐条原样落一行**（`sort_order` 从 0 递增）；**引擎侧逐条绑定执行已由 S12-7a 落地**
  （复刻 SCG `RouteDefinitionRouteLocator`，定义串 → `GatewayFilterFactory.apply` →
  挂 `Route.gatewayFilters`；gateway4j 另有自己的插件链，SCG filter 与 gateway4j 插件的
  对应关系不在本表范围）。
- **失败语义**：与谓词同款 fail-closed 口径（未知 filter 名 → 跳过该条 + WARN；
  已知名字缺必填参数/值非法 → 该条恒不生效 + WARN；参数值以 `#{` 开头的 **SpEL 被显式拒绝**，
  不在服务端求值）—— 见 `docs/reference/api-contract.md` §19.2.4。

> **与 `gw_route_plugin_binding` 的分工**：后者是 gateway4j **插件**绑定（插件 id + 配置 JSON），
> 本表是 **SCG 原生 filter 定义串** —— 两种扩展机制并存，1:1 批量端点把 SCG 形态写进本表、
> gateway4j 插件形态仍走 `plugins[]`（→ `gw_route_plugin_binding`），互不覆盖。

---

### 5.17 gw_ui_layout - UI 布局服务端存储（扩展表，S27-B1）

> 路由拓扑页（`/v2/routes/topology`）节点位置的服务端持久化，**多用户共用同一份布局**
> （用户裁决：视图状态全局一份，不是每人一份）。一行 = 一张布局画面（`layout_key` 业务主键，
> 现仅 `route-topology`）。现由 `V1.0.0__init_schema.sql` 承载（历史独立迁移 V1.10.0 已压扁）。

```sql
CREATE TABLE gw_ui_layout (
    layout_key  VARCHAR(40)  PRIMARY KEY,
    layout_json JSONB        NOT NULL DEFAULT '{"v":1,"positions":{}}',
    version     BIGINT       NOT NULL DEFAULT 1,
    updated_by  VARCHAR(64),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TRIGGER trg_gw_ui_layout_updated_at
    BEFORE UPDATE ON gw_ui_layout
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_ui_layout IS 'UI 拓扑布局存储';
```

**定性（重要）**：它是**视图状态，不是网关配置**——本表**不参与配置同步**（不发
`ConfigChangeEvent`、不进配置指纹 `ConfigFingerprint`）、**不进快照 / 导入导出 /
回滚**、**不审计**（归因只落 `updated_by`，`OperatorResolver` 既有口径），网关引擎
不读这张表。

- **`layout_json` 形状**：`{"v":1,"positions":{"<nodeKey>":{"x":…,"y":…}}}`；
  `nodeKey` 白名单 `^[A-Za-z0-9_.:-]{1,64}$`（应用层校验，见 `LayoutPositions`）；
  PATCH 合并写（给出的节点覆盖同键旧值、`null` 删该节点），**合并与 `version` 自增在
  `UiLayoutMapper#mergePatch` 的单条 upsert（`ON CONFLICT … DO UPDATE`）内原子完成**
  ——多用户并发各改不同节点互不覆盖。upsert 内含两道守卫（S27-B1-F 评审钉）：
  `jsonb_typeof` 守卫把存量行损坏形状（顶层 / positions 非对象）**收敛回**合法形状；
  `DO UPDATE … WHERE` 对合并后 positions 条目数（≤ 1000）真库复核，超限整条跳过
  （应用层预检 + SQL 侧守卫双保险）。
- **`version`**：每次 PATCH 在 SQL 内原子 +1；DELETE 物理删行（无软删态、无 created_at，
  视图状态不记生命周期），读侧缺行按 `version = 0`（空记录）表达。
- **端点契约**：`GET / PATCH / DELETE /v1/ui/layouts/{key}`（信封口径、校验、限流
  PATCH 60/min·DELETE 30/min）见 `docs/reference/api-contract.md` §22。

---

### 5.18 gw_import_snapshot - 路由导入快照（扩展表）

```sql
CREATE TABLE gw_import_snapshot (
    id            BIGSERIAL   PRIMARY KEY,
    snapshot_data JSONB       NOT NULL,
    route_count   INT         NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE gw_import_snapshot IS '导入快照';
```

- **用途**：显式快照端点 `POST /v1/routes/import/snapshot` 把当前全量路由（含
  conditions / bindings / tags）序列化落一份快照，作为 `POST /v1/routes/import/rollback`
  的回滚数据源（dry-run 预览 + confirm，2/min/IP 限流，ADR-007）；回滚 confirm 替换
  路由树后补发全局插件事件触发网关重载。
- **行模型**：JSONB 整包存储（`snapshot_data`）、`route_count` 记快照内路由条数；
  无软删位 / 无 `updated_at`（快照行不可变）；无二级索引（按主键整行读取，预估行量
  ≤ 1,000，按 §2.6 豁免条款省略 GIN）。
- **视图状态边界**：与 `gw_ui_layout` 不同，本表**进快照 / 回滚语义**（它本身就是回滚
  数据源），但**不进配置指纹**（只读备份数据，不参与路由匹配）。

---

### 5.19 audit_log - 管理面审计日志（日志表）

```sql
CREATE TABLE audit_log (
    id            BIGSERIAL    PRIMARY KEY,
    action        VARCHAR(128) NOT NULL,
    target_type   VARCHAR(64),
    target_id     VARCHAR(128),
    actor         VARCHAR(128),
    result        VARCHAR(32),
    error_message TEXT,
    args_json     TEXT,
    result_json   TEXT,
    ip            VARCHAR(64),
    user_agent    VARCHAR(255),
    trace_id      VARCHAR(64),
    "timestamp"   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    prev_hash     VARCHAR(64),
    hash          VARCHAR(64)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_audit_log_created_at ON audit_log (created_at);
CREATE INDEX idx_audit_log_action_ts ON audit_log (action, "timestamp");

COMMENT ON TABLE audit_log IS '管理面审计日志';
```

- **来源**：framework4j-audit `@Auditable` 注解 + `JdbcAuditSink` 落库（表名由框架侧
  约定，不走 `gw_` 前缀）。
- **哈希链防篡改**：`prev_hash` / `hash` 两列构成链式摘要（framework4j-audit 能力），
  `action + "timestamp"` 复合索引支撑按动作类型的审计检索。
- **`timestamp` 为保留字**：DDL 中以 `"timestamp"` 引号列名落库。
- **无软删位 / 无 `updated_at`**（日志行不可变）；管理面当前无审计查询端点
  （历史上 `GET /v1/audit/logs` 已随 2f31b12 删除），本表仅由审计切面写入。

---

## 6. 敏感字段

| 表名 | 列名 | 规划策略 | 现状 |
|---|---|---|---|
| gw_plugin | config | ENCRYPT: AES-256-GCM | **规划**（framework4j-sensitive `EncryptedFieldTypeHandler` 当前未接线，实体字段挂 `JsonbTypeHandler` 存明文 JSONB） |
| gw_route_plugin_binding | binding_config | ENCRYPT: AES-256-GCM | 同上 |

> 加密为规划口径：框架依赖已引入（framework4j-sensitive），但主代码无
> `EncryptedFieldTypeHandler` / `@Sensitive` 接线——启用前这两列按明文 JSONB 存储并在
> 出站地址守卫（ADR-008）/ 审计脱敏层面控制暴露。历史上本节还列过 gw_user 的
> password/phone/real_name 三行，该表已随 2f31b12 删除。

---

## 7. 索引策略

| 索引名 | 表 | 列 | 索引类型 | 场景 | 选择性 |
|---|---|---|---|---|---|
| uk_route_environment_name | gw_route | environment, route_name | UNIQUE PARTIAL (WHERE is_deleted=0) | 同环境内路由名唯一 | 高 |
| idx_route_type | gw_route | route_type | B-Tree | 按路由类型筛选 | 低（2值） |
| idx_route_status | gw_route | status | B-Tree | 按状态筛选路由 | 低（4值） |
| idx_parent_route | gw_route | parent_route_id | B-Tree | 查询子路由 | 高 |
| idx_condition_route | gw_route_condition | route_id | B-Tree | 查询路由下的条件 | 高 |
| idx_condition_target | gw_route_condition | target_route_id | B-Tree | 查询条件指向的目标路由 | 高 |
| idx_condition_route_priority | gw_route_condition | route_id, priority | B-Tree 复合 | 按路由查询条件并按优先级排序 | 高 |
| idx_route_predicate_route | gw_route_predicate | route_id | B-Tree | 按路由加载其 SCG 原生谓词行（引擎 reload 全量取数后内存按 route_id 分组） | 高 |
| idx_route_filter_route | gw_route_filter | route_id | B-Tree | 按路由加载其 SCG 原生 filter 行（与谓词行同款：一次全量取数 + 内存分组） | 高 |
| uk_plugin_name | gw_plugin | plugin_name | UNIQUE PARTIAL (WHERE is_deleted=0) | 插件名称唯一性校验 | 高 |
| uk_plugin_id | gw_plugin | plugin_id | UNIQUE PARTIAL (WHERE is_deleted=0) | 插件标识唯一性校验 | 高 |
| idx_plugin_type | gw_plugin | plugin_type | B-Tree | 按插件类型筛选 | 低（4值） |
| idx_plugin_config | gw_plugin | config | GIN | JSONB 配置键检索 | 中 |
| uk_plugin_jar_plugin_id | gw_plugin_jar | plugin_id | UNIQUE PARTIAL (WHERE is_deleted=0) | JAR插件一对一关联 | 高 |
| uk_plugin_groovy_plugin_id | gw_plugin_groovy | plugin_id | UNIQUE PARTIAL (WHERE is_deleted=0) | Groovy插件一对一关联 | 高 |
| idx_group_plugin | gw_plugin_group_item | group_plugin_id | B-Tree | 查询分组内成员 | 高 |
| uk_binding_shared_plugin | gw_route_plugin_binding | plugin_id | UNIQUE PARTIAL (WHERE route_id IS NULL AND is_deleted=0) | 共享段每个定义至多一条位置 | 高 |
| uk_binding_route_plugin | gw_route_plugin_binding | route_id, plugin_id | UNIQUE PARTIAL (WHERE route_id IS NOT NULL AND is_deleted=0) | 每条路由每个定义至多一条位置 | 高 |
| idx_binding_route | gw_route_plugin_binding | route_id | B-Tree | 查询路由绑定的插件 | 高 |
| idx_binding_config | gw_route_plugin_binding | binding_config | GIN | JSONB 配置键检索 | 中 |
| idx_push_status | gw_config_push_log | push_status, created_at | B-Tree 复合 | 按推送状态+时间查询 | 中 |
| idx_push_instance | gw_config_push_log | instance_id, config_version | B-Tree 复合 | 按实例+版本查询推送记录 | 高 |
| idx_audit_log_created_at | audit_log | created_at | B-Tree | 按时间范围查审计 | 高 |
| idx_audit_log_action_ts | audit_log | action, "timestamp" | B-Tree 复合 | 按动作类型查审计 | 高 |

> gw_ui_layout（主键直达）、gw_import_snapshot（按主键整行读取）无二级索引。

---

## 8. 逻辑外键关系

> 注意：DDL 中不创建物理外键约束，由应用层保证数据一致性。以下为逻辑引用关系文档。

| 表 | 列 | 引用表 | 引用列 | 级联行为 |
|---|---|---|---|---|
| gw_route | parent_route_id | gw_route | id | 应用层级联：删除分发路由时检查子路由 |
| gw_route_condition | route_id | gw_route | id | 应用层级联：删除路由时清除条件 |
| gw_route_condition | target_route_id | gw_route | id | 应用层校验：目标路由被引用时禁删（ROUTE_REFERENCED） |
| gw_plugin_jar | plugin_id | gw_plugin | id | 应用层级联：删除插件时清除JAR扩展 |
| gw_plugin_groovy | plugin_id | gw_plugin | id | 应用层级联：删除插件时清除Groovy扩展 |
| gw_plugin_group_item | group_plugin_id | gw_plugin | id | 应用层级联：删除分组时清除成员项 |
| gw_plugin_group_item | member_plugin_id | gw_plugin | id | 无级联，仅引用 |
| gw_route_plugin_binding | route_id | gw_route | id | 应用层级联：删除路由时清除绑定 |
| gw_route_plugin_binding | plugin_id | gw_plugin | id | 应用层校验：禁用/卸载插件时检查绑定 |
| gw_route_predicate | route_id | gw_route | id | 应用层级联：删除路由时经 RouteScgService 级联清除谓词行 |
| gw_route_filter | route_id | gw_route | id | 应用层级联：删除路由时经 RouteScgService 级联清除 filter 行 |
| gw_config_push_log | config_id | gw_route / gw_plugin | id | 无级联，仅引用（日志） |

---

## 9. 数据字典

> **口径**：本节数据字典为**静态枚举说明**（与 `gateway4j-common` 枚举类对齐），不是现役
> 接口——历史上曾计划 DictService / `GET /v1/dict/{dict_code}`，该控制器从未落地且相关
> 章节已删。与 `docs/product/prd.md` 字典码表的对应关系以代码枚举为准。

### 9.1 ROUTE_TYPE - 路由类型

| 枚举值 | 含义 | 使用表 |
|---|---|---|
| DISPATCH | 分发路由 | gw_route |
| BACKEND | 后置路由 | gw_route |

### 9.2 ROUTE_STATUS - 路由状态

| 枚举值 | 含义 | 使用表 |
|---|---|---|
| DRAFT | 草稿 | gw_route |
| PUBLISHED | 已发布 | gw_route |
| OFFLINE | 已下线 | gw_route |
| CHANGING | 变更中 | gw_route |

### 9.3 PLUGIN_TYPE - 插件类型

| 枚举值 | 含义 | 使用表 |
|---|---|---|
| BUILTIN | 内置插件 | gw_plugin |
| JAR | JAR 插件 | gw_plugin |
| GROOVY | Groovy 脚本插件 | gw_plugin |
| GROUP | 分组插件 | gw_plugin |

### 9.4 PLUGIN_STAGE - 插件阶段（描述性元数据）

> **行模型去相位（ADR-022）后**：数据库无阶段列（`plugin_phase` 已删），PRE / POST / AROUND
> 只是 `GatewayPlugin.phase()` 接口方法上的**描述性元数据**——用于运行态目录 / 链页徽章展示，
> **不参与排序**（执行序唯一来源 = `gw_route_plugin_binding.sort_order`，见 §5.7）。

| 枚举值 | 含义 | 使用位置 |
|---|---|---|
| PRE | 前置阶段（只在请求段生效） | `GatewayPlugin.phase()` / 运行态目录 `stages` |
| POST | 后置阶段（只在响应段生效） | `GatewayPlugin.phase()` / 运行态目录 `stages` |
| AROUND | 前后置（前后段都生效） | `GatewayPlugin.phase()`（目录展开为 `["PRE","POST"]`） |

### 9.5 PLUGIN_SCOPE - 已删除

> 位置模型（ADR-023）退场：`gw_plugin.scope` 列已删，「全局 / 路由级」语义由
> `gw_route_plugin_binding.route_id` 是否为 NULL 表达（共享段 / 路由段位置，§5.7）。

### 9.6 PLUGIN_STATUS - 插件状态

| 枚举值 | 含义 | 使用表 |
|---|---|---|
| ENABLED | 已启用 | gw_plugin |
| DISABLED | 已禁用 | gw_plugin |
| UNINSTALLED | 已卸载 | gw_plugin |

### 9.7 COND_TYPE - 条件类型

> 与 `ConditionType` 枚举对齐：13 类型对齐 Spring Cloud Gateway predicate 全集。
> 既有口径：HEADER/QUERY/COOKIE 的键在请求中缺失时 EXISTS=false、NE=true
> （gateway4j 既有行为，与 SCG 谓词缺值=false 不同，保留）；性能注记：REGEX/HOST
> 预编译缓存（ConcurrentHashMap），不再每请求 Pattern.compile。

| 枚举值 | 含义 | condition_key | condition_value | 使用表 |
|---|---|---|---|---|
| HEADER | 请求头条件（取首个值） | Header 名 | 期望值/正则（走通用 operator） | gw_route_condition |
| PATH | 路径条件（对完整请求路径求值） | 引擎不使用（既有校验仍必填） | 期望值/正则 | gw_route_condition |
| QUERY | 查询参数条件（取首个值） | 参数名 | 期望值/正则 | gw_route_condition |
| BODY | JSON 请求体条件 | JsonPath（`$.` 前缀可省） | 期望值 | gw_route_condition |
| GROOVY | Groovy 脚本条件（沙箱） | 可省略 | 脚本（返回 true 命中） | gw_route_condition |
| WEIGHT | 流量分割权重（非请求谓词） | 权重正整数字符串 | 可空忽略 | gw_route_condition |
| HOST | Host 头条件（SCG HostPredicate 口径） | 留空 | HostPredicate pattern（如 `**.example.com`）或正则，预编译缓存；Host 头缺失=false | gw_route_condition |
| METHOD | HTTP 方法条件 | 留空 | HTTP 方法（GET/POST/...）；EQ 比较大小写不敏感 | gw_route_condition |
| COOKIE | Cookie 条件（取首个匹配） | Cookie 名 | 期望值（走通用 operator）；缺失口径同 HEADER | gw_route_condition |
| REMOTE_ADDR | 客户端地址条件 | 留空 | CIDR（IPv4/IPv6 前缀比较，IpSubnetFilterRule 口径）；无斜杠=单值精确匹配 | gw_route_condition |
| AFTER | 时间窗条件（请求时刻晚于 value 命中） | 留空 | ISO-8601 时刻（如 `2026-01-01T00:00:00+08:00`） | gw_route_condition |
| BEFORE | 时间窗条件（请求时刻早于 value 命中） | 留空 | ISO-8601 时刻 | gw_route_condition |
| BETWEEN | 时间区间条件 | 留空 | `start,end`（逗号分隔，[start,end) 闭开区间） | gw_route_condition |

### 9.8 COND_OPERATOR - 条件运算符

| 枚举值 | 含义 | 使用表 |
|---|---|---|
| EQ | 等于 | gw_route_condition |
| NE | 不等于 | gw_route_condition |
| CONTAINS | 包含 | gw_route_condition |
| REGEX | 正则匹配 | gw_route_condition |
| EXISTS | 存在 | gw_route_condition |
| GT | 大于 | gw_route_condition |
| LT | 小于 | gw_route_condition |

### 9.9 CONFIG_TYPE - 配置类型

| 枚举值 | 含义 | 使用表 |
|---|---|---|
| ROUTE | 路由配置 | gw_config_push_log |
| PLUGIN | 插件配置 | gw_config_push_log |
| GLOBAL_PLUGIN | 全局插件配置 | gw_config_push_log |

### 9.10 CHANGE_TYPE - 变更类型

| 枚举值 | 含义 | 使用表 |
|---|---|---|
| CREATE | 创建 | gw_config_push_log |
| UPDATE | 更新 | gw_config_push_log |
| DELETE | 删除 | gw_config_push_log |
| PUBLISH | 发布 | gw_config_push_log |
| OFFLINE | 下线 | gw_config_push_log |

### 9.11 PUSH_STATUS - 推送状态

| 枚举值 | 含义 | 使用表 |
|---|---|---|
| PENDING | 推送中 | gw_config_push_log |
| SUCCESS | 推送成功 | gw_config_push_log |
| FAILED | 推送失败 | gw_config_push_log |

### 9.12 COMPILE_STATUS - 编译状态

| 枚举值 | 含义 | 使用表 |
|---|---|---|
| PENDING | 待编译 | gw_plugin_groovy |
| SUCCESS | 编译成功 | gw_plugin_groovy |
| FAILED | 编译失败 | gw_plugin_groovy |

### 9.13 RESOURCE_TYPE - 已删除

> gw_permission 表已随 2f31b12 删除（同 §5.13），资源类型枚举无落表。

### 9.14 USER_STATUS - 已删除

> gw_user 表已随 2f31b12 删除（同 §5.10），用户状态枚举无落表。

---

## 10. 初始数据

### 10.1 角色种子 - 已删除

> 用户/角色体系已随 2f31b12 下线（见 §5.10）：无角色种子数据，登录响应固定
> `roles: ["ROLE_ADMIN"]`（YML 单管理员）。

### 10.2 内置插件种子（V1.0.0__init_schema.sql）

> 9 行内置插件定义 + 9 条共享段位置（`gw_route_plugin_binding.route_id IS NULL`，
> sort_order 1/2/3/4/5/6/900/901/990）。除 metrics（id=202610280001）外均为负数占位 id；
> 自建数据行的 id 由应用层 `@TableId(ASSIGN_ID)` 雪花语义生成。

| id | plugin_id | plugin_name | 状态 | 共享段 sort_order | 说明 |
|---|---|---|---|---|---|
| -1 | security | 安全插件 | DISABLED | 1 | IP 黑白名单与请求头校验 |
| -2 | cache | 缓存插件 | DISABLED | 2 | 响应缓存 |
| -3 | rate-limiter | 限流插件 | DISABLED | 3 | 令牌桶限流 |
| -4 | sharing | 共享插件 | DISABLED | 4 | 跨插件上下文数据共享 |
| -5 | logging | 日志插件 | DISABLED | 5 | 结构化访问日志与脱敏 |
| -6 | tracing | 跟踪插件 | DISABLED | 6 | W3C Trace Context 链路追踪 |
| -20 | dingtalk | 钉钉认证插件 | DISABLED | 900 | 钉钉 SSO 登录 |
| -21 | watermark | 安全水印插件 | DISABLED | 901 | HTML 安全水印注入 |
| 202610280001 | metrics | 指标采集插件 | ENABLED | 990 | 监控大盘指标采集（metricsPrefix=gateway4j） |

> V1.1.0__seed_demo_data.sql 追加：`logging` / `tracing` 两个内置插件置为 ENABLED。
> 空配置的 dingtalk 进共享段意味着全站请求会 302 到钉钉登录——种子默认 DISABLED
> 规避了这一点（运维启用前必须先配齐 appKey/appSecret/loginServer）。

### 10.3 权限种子 - 已删除

> 权限码体系未随现行代码存在（同 §5.13）；写端点限流走 `application.yml`
> path-patterns 双钉（ADR-005），无按钮级权限模型。

### 10.4 演示种子数据（V1.1.0__seed_demo_data.sql）

> 四层模型示例：网关 → 域名 → 路径/条件 → 服务。全部使用负数占位 id（应用创建的
> 路由为雪花 id），`ON CONFLICT (id) DO NOTHING` 幂等。

| 内容 | 数量 | 说明 |
|---|---|---|
| gw_route | 10 行 | 2 个 DOMAIN 域名节点（-100/-101）+ 4 个 RULE 路径节点（-201~-204）+ 4 个 SERVICE 服务节点（-301~-304）；7 条 PUBLISHED、3 条 DRAFT |
| gw_route_condition | 8 行 | 域名→路径、路径→服务连线（PATH CONTAINS），即拓扑连线的事实源 |
| gw_route_filter | 1 行 | -201 挂 `StripPrefix=1` |
| gw_route_predicate | 1 行 | -202 挂 `Method=GET,POST` |
| gw_route_plugin_binding | 1 行 | 路由段位置：-201 挂 rate-limiter（max_requests=100 / window_seconds=60） |

---

## 11. 数据迁移

- 使用 Flyway 管理版本，迁移只放在 **admin-boot**（`src/main/resources/db/migration/`，
  ADR-012：admin 先起、Flyway 只在 admin-boot）
- **当前共 2 个迁移**：
  - `V1.0.0__init_schema.sql` —— 全量 schema（13 张父表 + `set_updated_at()` 函数与各表
    触发器）+ 内置插件种子（9 行）与共享段位置（9 行）
  - `V1.1.0__seed_demo_data.sql` —— 四层模型演示数据（10 路由 / 8 条件 / 1 filter /
    1 predicate / 1 路由段绑定）+ logging/tracing 启用 + 绑定表序列校准
- **历史迁移 V1.2.0~V1.10.0 已压扁删除**（`2f31b12`，2026-12-14）：新库从空库按序执行
  V1.0.0 → V1.1.0 即达当前形态；从旧版本升级的存量库属于历史已发生状态，不再有
  V1.8/V1.9/V1.10 升级步骤。本地重建须 `mvn clean`（压扁后旧迁移文件残留旧 jar 会在
  空库首启时炸）
- 禁止修改已发布的迁移脚本（压扁操作本身是一次性的用户裁决，见 CHANGELOG）
