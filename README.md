# NoCode Framework

A production-ready, metadata-driven **No-Code / No-SQL** platform built on **Spring Boot 4.2.0** and **PostgreSQL 18**: JSON module blueprints are turned into physical `app_*` tables by dynamic DDL and exposed through a generic REST data API, a single-page workspace UI (no frontend build step) and an App Studio visual module builder.

## Tech stack

| Layer | Technology | Version / note |
| --- | --- | --- |
| Language | Java | 27 (pinned Temurin `27.0.1.1+4`; enforced range `[27.0.1.1, 27.0.2)` by `maven-enforcer-plugin`) |
| Backend | Spring Boot | 4.2.0 (`spring-boot-starter-webmvc`, JDBC, Security, Mail, Actuator, Configuration Processor; `spring-security-oauth2-jose` for HS256 JWTs) |
| Build | Apache Maven | 3.10.3 via Maven Wrapper (`./mvnw`, `mvnw.cmd`; wrapper 3.3.4, enforced `[3.10.3]`) |
| Servlet container | Apache Tomcat (embedded) | 11.0.30 (`tomcat.version` pinned in `pom.xml`) |
| Database | PostgreSQL | 18 — embedded (`embedded-postgres` 2.2.3 with binaries `18.7.0`, data directory `./data/pgdata`) or external PostgreSQL 18 |
| Monitoring | Spring Boot Admin | 4.2.0 server + client, mounted at `/admin` |
| Frontend CSS/JS | Bootstrap / jQuery | 5.3.9 / 4.1.0, vendored locally under `src/main/resources/static/vendor/` (no CDN, works offline) |
| Frontend scripting | Native ES modules | `static/js/{core,api,auth,datatable,workflow,studio,admin,main}.js` (plus `app.js` shim and `queue.js`), no bundler or build step |

## Feature list

- **Dynamic DDL & CRUD** — JSON blueprints (`POST /api/sys/modules`) are validated (`ModuleBlueprint`), materialised as `app_<moduleName>` tables by `DynamicDdlService` (additive-only `ALTER TABLE` updates, existing data preserved) and managed through the generic REST API `GET|POST|PUT|DELETE /api/data/{moduleName}` with debounced search, sorting, filters, pagination and soft delete.
- **ES-module frontend** — the workspace UI at `/` is split into native ES modules: `core` (state, DOM helpers), `api` (AJAX wrapper, problem parsing, toasts, queue-429 redirect), `auth` (login, JWT storage, session restore), `datatable` (sidebar, dashboard, data tables, record/delete modals, lookups), `workflow` (audit history + transition dialogs), `studio` (App Studio, AI draft modal, blueprint import/export), `admin` (Users & Roles), `main` (boot + hash routing), plus `app.js` shim and the waiting-room `queue.js`.
- **RBAC & JWT** — stateless HS256 bearer tokens, per-module `create`/`read`/`update`/`delete` grants merged from a user's roles, `SUPER_ADMIN` bypass, first-run account `admin` / `admin123`, login brute-force throttling (`429` + `Retry-After`), user/role/permission admin APIs and the **Users & Roles** page (`#/access`), strict CSP and security headers.
- **Relation lookups** — `relation` fields with `relationModule` + `relationDisplayField`; searchable selects backed by `GET /api/data/{relationModule}/lookup` and resolved labels in data tables.
- **File uploads** — `file` and `image` fields upload through `POST /api/files/upload` (10 MB cap) to `UPLOAD_DIR` and download via authenticated `GET /api/files/{filename}` links.
- **Append-only audit trail** — every create, update, delete and workflow transition is written to `_sys_audit_logs` (database trigger blocks `UPDATE`/`DELETE`); `GET /api/sys/audit-logs` and the per-row **Audit** dialog show old/new field diffs.
- **Approval workflow engine & notifications** — blueprint-defined states and role-gated transitions with optional required remarks; notifications can send optional SMTP email (`MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`) and/or webhook POSTs per transition (`NOTIFICATIONS_FROM`, `NOTIFICATIONS_WEBHOOK_TIMEOUT`, `NOTIFICATIONS_ALLOW_PRIVATE_WEBHOOK_HOSTS`), with delivery outcomes recorded in the audit trail.
- **CSV export** — `GET /api/data/{moduleName}/export?format=csv` exports every matching active record (UTF-8 BOM, CRLF, RFC 4180 quoting); each data table has an **Export CSV** button.
- **Blueprint import/export** — `GET /api/sys/export-blueprints` and `POST /api/sys/import-blueprints` move all modules (fields, relations, workflows) as one JSON bundle, applied dependency-ordered, additively and transactionally; exposed in the App Studio toolbar.
- **Dashboard home** — `GET /api/sys/dashboard-stats` scoped to readable modules, with totals, pending approvals, records by module and recent activity.
- **AI App Generator (optional)** — `POST /api/sys/ai-generate` drafts a blueprint from an English or Bahasa Melayu prompt using the built-in local simulator by default, or any OpenAI-compatible LLM (`AI_API_URL`, `AI_API_KEY`, `AI_API_MODEL`).
- **Optional Virtual Waiting Room queue** — `VirtualQueueService` + `VirtualQueueFilter` gate traffic when enabled with `APP_QUEUE_ENABLED=true`; FIFO admission, HttpOnly `NCNS_Q_TOKEN` cookie, `302` to `/queue.html` for browsers, `429 application/problem+json` for APIs; tuned with `APP_QUEUE_MAX_ACTIVE_USERS` (default `200`) and `APP_QUEUE_SESSION_TIMEOUT_MINUTES` (default `10`).
- **Operations** — Spring Boot Admin console at `/admin`, Actuator endpoints, `GET /api/system/status`, embedded or external PostgreSQL.

## Quick start

```bash
# 0. First checkout only (macOS/Linux): make the wrapper executable if the archive lost the bit
chmod +x mvnw

# 1. JDK 27 — use your own JDK 27 (JAVA_HOME), or fetch the pinned Temurin build:
#    (downloads into ~/.cache/freecode-deps/tools if missing)
export JAVA_HOME="$(sh scripts/bootstrap-jdk.sh)"
export PATH="$JAVA_HOME/bin:$PATH"
export MAVEN_OPTS="-Djava.net.preferIPv6Addresses=true"

# 2. Start the app (embedded PostgreSQL 18 in ./data/pgdata, HTTP on $PORT or 8080)
./mvnw -q -ntp spring-boot:run
#    Windows: use mvnw.cmd instead of ./mvnw

# 3. Sign in at http://localhost:8080/ with the first-run account
#    username: admin    password: admin123
#    Spring Boot Admin console: http://localhost:8080/admin
```

**External PostgreSQL 18 mode.** Leave `DB_URL`/`DB_USERNAME`/`DB_PASSWORD` blank for embedded mode. To use an existing database, set all three (partial configuration fails fast) and set a strong `JWT_SECRET` — outside embedded dev mode the server refuses to start unless the secret is at least 32 characters and is not the development default:

```bash
chmod +x mvnw
export JAVA_HOME="${JAVA_HOME:-$(sh scripts/bootstrap-jdk.sh)}"   # or any installed JDK 27
export PATH="$JAVA_HOME/bin:$PATH"
export DB_URL='jdbc:postgresql://localhost:5432/nocode'
export DB_USERNAME='nocode'
export DB_PASSWORD='change-me'
export JWT_SECRET="$(openssl rand -hex 32)"
./mvnw -q -ntp spring-boot:run
```

- **Fresh databases start clean:** when `_sys_users` is empty on first startup, `SysSchemaInitializer` creates **only** the `SUPER_ADMIN` role and the user `admin` / `admin123` (BCrypt hash). No modules, demo records, extra roles or workflow definitions are seeded. The `permohonan_vendor` module is an optional sample blueprint (`samples/permohonan-vendor.json`, includes a 3-transition approval workflow) that you can deploy yourself through App Studio or `POST /api/sys/modules`.
- **Embedded vs external PostgreSQL:** embedded mode starts a local PostgreSQL 18 in `app.database.embedded.data-dir` (default `./data/pgdata`, env `EMBEDDED_PG_DATA_DIR`); external mode uses `DB_URL`, `DB_USERNAME` and `DB_PASSWORD`.
- **Tests:** `./mvnw -B -ntp test` runs the full suite against disposable embedded PostgreSQL 18 instances (metadata, DDL, data API, RBAC, relations/uploads, AI draft, approval workflow + audit trail, workflow notifications incl. mail/webhook, dashboard + CSV export, blueprint import/export, login rate limiting, security headers, virtual waiting room unit + HTTP tests).
- **Change the default password and set a strong `JWT_SECRET` before any shared or production deployment.** Outside embedded dev mode (when an external database is configured) the server refuses to start unless the JWT secret is at least 32 characters and is not the development default (see the configuration table below).

## Authentication and permissions (RBAC)

All `/api/**` endpoints except `POST /api/auth/login` and `GET /api/queue/status` require a stateless HS256 JWT sent as `Authorization: Bearer <token>`. Static assets (`/`, `/index.html`, `/queue.html`, `/js/**`, `/css/**`, `/vendor/**`, `/app.js`) and the Spring Boot Admin console (`/admin`, `/actuator/**`, `/instances/**`) stay reachable without a token. When the optional [Virtual Waiting Room](#virtual-waiting-room-optional-queue) is enabled, un-admitted visitors are additionally gated by the queue (see that section).

Every response carries a `Content-Security-Policy` restricted to same-origin assets (`default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'`; inline style attributes are allowed for Bootstrap modals/Popper, scripts have no `unsafe-inline` or `unsafe-eval`), `X-Frame-Options: DENY` and `X-Content-Type-Options: nosniff`.

| Method | Path | Access | Description |
| --- | --- | --- | --- |
| `POST` | `/api/auth/login` | Public | `{ "username", "password" }` → `{ token, tokenType, expiresAt, user, permissions }` |
| `GET` | `/api/auth/me` | Any signed-in user | Fresh profile, roles and merged permissions for the bearer token |
| `GET` | `/api/sys/modules`, `/api/sys/modules/{moduleName}` | Any signed-in user | Read module metadata (needed to render tables) |
| `POST` | `/api/sys/modules`, `/api/sys/ai-generate` | `SUPER_ADMIN` only | Schema changes, AI drafts |
| `/api/sys/users/**`, `/api/sys/roles/**`, `/api/sys/permissions/**` | `SUPER_ADMIN` only | User, role and module-permission administration (see [User & role administration](#user--role-administration)) |
| `GET` | `/api/sys/audit-logs?moduleName=&recordId=&limit=` | Bearer token; `can_read` on `moduleName`, or `SUPER_ADMIN` for unfiltered queries | Audit trail entries, newest first (see [Audit trail](#audit-trail)) |
| `/api/data/{moduleName}/**` | Bearer token | Any signed-in user with the matching per-module permission (see below) | Record CRUD, lookups and workflow transitions |
| `POST` | `/api/data/{moduleName}/{id}/transition` | Bearer token with `can_read` on the module **and** a role listed in the transition's `allowedRoles` | Apply one approval workflow transition |
| `POST /api/files/upload`, `GET /api/files/{filename}` | Bearer token | Any signed-in user (file uploads and downloads) |
| `GET` | `/api/system/status` | Bearer token | Framework status summary (including the 5 metadata tables: `_sys_modules`, `_sys_fields`, `_sys_relations`, `_sys_workflows`, `_sys_audit_logs`) |

```bash
TOKEN=$(curl -sS -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}' | jq -r .token)

curl http://localhost:8080/api/auth/me -H "Authorization: Bearer $TOKEN"
```

**First-start seed:** when `_sys_users` is empty on startup, `SysSchemaInitializer` creates the `SUPER_ADMIN` role and the user `admin` / `admin123` (BCrypt hash) linked to it. Nothing else is seeded — no modules, demo users, roles, permissions, workflows or audit rows. Existing users and changed passwords are never overwritten on restart. Change the `admin` password before any real use.

**Configuration** (`application.properties`):

| Property | Env var | Default | Notes |
| --- | --- | --- | --- |
| `app.security.jwt.secret` | `JWT_SECRET` | dev-only string | HS256 key is derived as SHA-256 of this value. Outside embedded dev mode (external DB configured) it must be at least 32 characters and not the dev default, otherwise startup fails fast. |
| `app.security.jwt.expiration` | `JWT_EXPIRATION` | `8h` | Token lifetime. |
| `app.security.jwt.issuer` | – | `no-code-framework` | `iss` claim; verified on every request. |
| `app.security.login.max-failed-attempts` | `LOGIN_MAX_FAILED_ATTEMPTS` | `5` | Failed `POST /api/auth/login` attempts per client IP + normalized username before blocking (in-memory). |
| `app.security.login.block-duration` | `LOGIN_BLOCK_DURATION` | `15m` | Block duration after too many failures; excess attempts return `429` with `Retry-After`. |
| `app.security.login.trust-forwarded-for` | `LOGIN_TRUST_FORWARDED_FOR` | `false` | Use the first `X-Forwarded-For` hop as the client IP; enable only behind a trusted proxy. |
| `app.storage.upload-dir` | `UPLOAD_DIR` | `./data/uploads` | Directory for uploaded files (created on first upload). |
| `spring.servlet.multipart.max-file-size` / `max-request-size` | – | `10MB` / `11MB` | Upload cap; larger uploads return `413`. |
| `spring.mail.host` | `MAIL_HOST` | blank (off) | SMTP host for workflow notification email. Left undefined in `application.properties`: when `MAIL_HOST` is blank no mail sender bean is created, no SMTP call is made and email delivery is recorded as `SKIPPED`. |
| `spring.mail.port` | `MAIL_PORT` | `587` | SMTP port. |
| `spring.mail.username` / `spring.mail.password` | `MAIL_USERNAME` / `MAIL_PASSWORD` | blank | SMTP credentials (sent only when auth is enabled). |
| `spring.mail.properties.mail.smtp.auth` / `starttls.enable` | `MAIL_SMTP_AUTH` / `MAIL_SMTP_STARTTLS` | `true` / `true` | SMTP auth and STARTTLS toggles; connect/read/write timeouts are 5 s. |
| `app.notifications.from` | `NOTIFICATIONS_FROM` | `no-reply@nocode.local` | From address of workflow notification emails. |
| `app.notifications.webhook-timeout` | `NOTIFICATIONS_WEBHOOK_TIMEOUT` | `5s` | Connect/request timeout for workflow webhook POSTs. |
| `app.notifications.allow-private-webhook-hosts` | `NOTIFICATIONS_ALLOW_PRIVATE_WEBHOOK_HOSTS` | `false` | Allow webhook targets on private, loopback or link-local addresses (refused by default to avoid SSRF). |
| `app.queue.enabled` | `APP_QUEUE_ENABLED` | `false` | Enable the optional in-memory Virtual Waiting Room. |
| `app.queue.max-active-users` | `APP_QUEUE_MAX_ACTIVE_USERS` | `200` | Maximum visitors holding an active queue seat at once. |
| `app.queue.session-timeout-minutes` | `APP_QUEUE_SESSION_TIMEOUT_MINUTES` | `10` | Inactivity timeout of an active seat (slid forward by each request/status poll); waiting visitors who stop polling for this long lose their place. |

Tokens carry only identity (`sub` = username, `uid`, `iat`, `exp`, `jti`, informational `roles`). **Permissions are not stored in the token:** `JwtAuthenticationFilter` reloads the active user, roles and merged module permissions from PostgreSQL on every request, so revoking access, deactivating a user or changing roles/grants applies immediately to tokens that were already issued. Missing, expired, tampered or revoked-account tokens get `401` as `application/problem+json`; insufficient permissions get `403`.

**Login brute-force protection:** failed `POST /api/auth/login` attempts are counted in memory per (client IP, normalized username) pair. After 5 consecutive failures within 15 minutes, further attempts for that pair are rejected for 15 minutes with `429` (`application/problem+json`, title `Too many login attempts` and a `Retry-After` header in seconds), regardless of password. A successful login clears the pair's counter. Limits are configurable via `app.security.login.*` above; state is per instance and resets on restart.

**Permission model** (`db/schema-sys.sql`):

- `_sys_users` (`id`, `username` unique, `password_hash` BCrypt, `full_name`, `email`, `active`, `created_at`) — inactive users cannot sign in and their existing tokens are rejected.
- `_sys_roles` (`id`, `role_code` unique, `role_name`) and `_sys_user_roles` (many-to-many).
- `_sys_module_permissions` (`role_code`, `module_name`, `can_create`, `can_read`, `can_update`, `can_delete`) — a user's effective permission for a module is the OR of all their roles' rows. `SUPER_ADMIN` bypasses the table entirely.

```sql
-- example: give role UI_EDITOR read + update on permohonan_vendor only
insert into _sys_module_permissions (role_code, module_name, can_create, can_read, can_update, can_delete)
values ('UI_EDITOR', 'permohonan_vendor', false, true, true, false);

-- example: create a user with a BCrypt hash (e.g. from htpasswd or Spring's BCryptPasswordEncoder)
insert into _sys_users (username, password_hash, full_name, email) values ('editor', '$2a$10$...', 'Editor', 'editor@localhost');
insert into _sys_user_roles (user_id, role_id)
select u.id, r.id from _sys_users u, _sys_roles r where u.username = 'editor' and r.role_code = 'UI_EDITOR';
```

`UniversalDataController` calls `ModulePermissionService.require(moduleName, action)` before module lookup on every method: `GET` list/one → `can_read`, `POST` → `can_create`, `PUT` → `can_update`, `DELETE` → `can_delete`. A module with no grant row returns `403` for data calls (not `404`). Day-to-day user, role and permission management is available through the **Users & Roles** page (`#/access`) and the admin APIs below; direct SQL remains possible for bootstrap or bulk changes.

## Module blueprints

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/sys/modules` | List registered modules |
| `GET` | `/api/sys/modules/{moduleName}` | Get one module schema |
| `POST` | `/api/sys/modules` | Create (201) or additively update (200) a module |

```bash
curl -X POST http://localhost:8080/api/sys/modules \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  --data-binary @samples/permohonan-vendor.json
```

Writing module blueprints requires `SUPER_ADMIN`; any signed-in user may `GET` module metadata.

Blueprint fields: `moduleName`, `label`, `softDelete`, `fields[]` with `name`, `label`, `type`, `required`, `unique`, `defaultValue`, `maxLength`, `options`, `relationModule`, `relationDisplayField`. Types: `string`, `text`, `integer`, `decimal`, `boolean`, `date`, `datetime`, `jsonb`, `file`, `image`, `relation`.

- `relation` fields require `relationModule` (an existing module) and may set `relationDisplayField`: a `string`/`text` field of the target module used as the dropdown label and table display value. When omitted, the lookup picks the first name-like field (`name`, `nama`, `title`, `judul`, `label`, `code`, `kod`, then field order). An unknown or non-text display field is rejected at deploy time; because the value is stored as a field setting, it can be changed later on an existing relation field without altering the table.
- `file` and `image` fields are stored as `VARCHAR(500)` and hold a validated upload reference (`/api/files/<uuid>-<name>`). They reject `options` and `defaultValue`; `maxLength` and `unique` follow the same rules as `string` fields. Data writes accept only references produced by `POST /api/files/upload`.
- `jsonb` fields can never be unique and have no options or `maxLength`. `options` and `defaultValue` are rejected for `relation`, `file` and `image` fields.

Updates are additive: removing fields or changing a field's type/required/unique/maxLength/relation/default returns `409`. Changing `relationDisplayField` on an existing relation field is allowed in place. Every `app_*` table has `id`, `created_at`, `updated_at`, `deleted_at`; JSONB fields get a GIN index.

### Optional approval workflow in a blueprint

A blueprint may include a top-level `workflow` object. Omit it (or send `"workflow": null` / `"workflow": { "enabled": false }`) for a module without a workflow.

```json
{
  "workflow": {
    "initialStatus": "DRAFT",
    "transitions": [
      { "action": "SUBMIT",  "label": "Hantar Semakan", "from": "DRAFT",          "to": "PENDING_REVIEW", "allowedRoles": ["MAKER", "SUPER_ADMIN"], "notifications": { "notifyRoles": ["APPROVER"] } },
      { "action": "APPROVE", "label": "Luluskan",       "from": "PENDING_REVIEW", "to": "APPROVED",       "allowedRoles": ["APPROVER", "SUPER_ADMIN"], "notifications": { "notifyRoles": ["MAKER"], "webhookUrl": "https://hooks.example.test/permohonan" } },
      { "action": "REJECT",  "label": "Tolak",          "from": "PENDING_REVIEW", "to": "REJECTED",       "allowedRoles": ["APPROVER", "SUPER_ADMIN"], "requireRemarks": true }
    ]
  }
}
```

- `initialStatus` (optional, default `DRAFT`) is the `workflow_status` assigned to new records. `enabled` is optional (default `true` when `transitions` are present).
- Validation: status and action codes must match `^[A-Z][A-Z0-9_]{0,49}$`; `allowedRoles` is a non-empty list of role codes matching `^[A-Za-z][A-Za-z0-9_]{0,63}$` (duplicates are rejected); `label` is required and at most 160 characters; `from` and `to` must differ; `action` codes are unique; at most 50 transitions. Invalid definitions return `400` before any DDL or metadata change.
- Optional per-transition `notifications`: `notifyRoles` (up to 20 role codes, same pattern as `allowedRoles`, duplicates rejected) and/or `webhookUrl` (`http://` or `https://`, at most 2048 characters, no whitespace, no username/password in the URL). At least one must be present when `notifications` is supplied. Metadata and blueprint export only include `notifications` when configured. See [Transition notifications](#transition-notifications).
- Enabling a workflow makes `DynamicDdlService` inject two columns into `app_<moduleName>`: `workflow_status VARCHAR(50)` (with the initial status as its default and a status index) and `workflow_remarks TEXT`. Existing rows are backfilled with the initial status. Both names are reserved and rejected as blueprint fields and as data payload keys.
- The definition is stored in `_sys_workflows` (`workflow_key = 'approval'`, `trigger_type = 'manual'`, `is_enabled = true`, `initial_status`, `transitions` JSONB). Redeploying the module with a different `workflow` replaces the transitions; sending `"workflow": {"enabled": false}` (or omitting `workflow`) sets `is_enabled = false` and hides the workflow from the data API and UI, leaving the additive columns in place. `samples/permohonan-vendor.json` includes the three-transition example above.

## Universal data API

All CRUD is available for any module registered in `_sys_modules`, subject to the caller's per-module permissions (`can_read` / `can_create` / `can_update` / `can_delete`; `SUPER_ADMIN` may do everything). Every request needs `Authorization: Bearer <token>`.

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/data/{moduleName}` | List records (pagination, sort, `q`, filters) |
| `GET` | `/api/data/{moduleName}/lookup` | Active records as `[{ "id": 1, "label": "..." }]` for relation dropdowns |
| `GET` | `/api/data/{moduleName}/{id}` | Fetch one active record |
| `POST` | `/api/data/{moduleName}` | Validate and insert a record (201) |
| `PUT` | `/api/data/{moduleName}/{id}` | Validate and partially update a record |
| `DELETE` | `/api/data/{moduleName}/{id}` | Soft or hard delete (204) |
| `POST` | `/api/data/{moduleName}/{id}/transition` | Apply an approval workflow transition (`{ "action": "...", "remarks": "..." }`) |

### Create a record

```bash
curl -X POST http://localhost:8080/api/data/permohonan_vendor \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "nomor_registrasi": "REG-001",
    "nama_vendor": "PT Contoh",
    "nilai_kontrak": 125000.50,
    "status": "draft",
    "lampiran": {"berkas": ["proposal.pdf"]}
  }'
```

Rules enforced from `_sys_fields`: unknown keys, wrong JSON types, `maxLength`, `options`, required fields and `unique` values. On create, a required field with a blueprint `defaultValue` may be omitted so PostgreSQL applies the default. An explicit `null` is rejected for required fields.

`PUT` updates only the supplied fields; omitted fields stay unchanged, and explicit `null` clears an optional field. `updated_at` is refreshed automatically.

### Relation lookup

`GET /api/data/{moduleName}/lookup` returns the module's active (not soft-deleted) records ordered by `id` as `[{ "id": 1, "label": "Alpha Jaya" }, ...]`. It requires `can_read` on the target module.

- `displayField` (optional): `string`/`text` field used for the label; unknown or non-text fields return `400`. When omitted, a name-like field is chosen automatically.
- `limit` (optional): `1..1000`, default `500`.
- Rows with a blank label fall back to `#<id>`.

```bash
curl -H "Authorization: Bearer $TOKEN" 'http://localhost:8080/api/data/vendor/lookup'
curl -H "Authorization: Bearer $TOKEN" 'http://localhost:8080/api/data/vendor/lookup?displayField=nama_badan&limit=50'
```

### File and image uploads

| Method | Path | Description |
| --- | --- | --- |
| `POST` | `/api/files/upload` | Multipart field `file`; returns `201` with `{ filename, originalFilename, url, contentType, size }` and `Location: /api/files/<filename>` |
| `GET` | `/api/files/{filename}` | Streams a stored file inline with its media type |

- Allowed file types: **PDF, PNG, JPG/JPEG, DOCX, XLSX**. The extension must be on the allowlist, and a declared content type (other than `application/octet-stream`) must match the extension → otherwise `400`.
- Maximum size: **10 MB** per file → larger uploads return `413` (`File too large`).
- Files are stored under `app.storage.upload-dir` (`UPLOAD_DIR`, default `./data/uploads`) as `<uuid>-<sanitized-original-name>`; names can never escape the directory.
- Both endpoints require `Authorization: Bearer <token>`. Store the returned `url` in a `file`/`image` field; `GET /api/files/{filename}` responds with `Cache-Control: private, max-age=3600` and `Content-Disposition: inline`.
- To save a file in a record, upload first and put the returned `url` in the payload:

```bash
curl -X POST http://localhost:8080/api/files/upload \
  -H "Authorization: Bearer $TOKEN" \
  -F 'file=@./proposal.pdf'
# -> {"filename":"<uuid>-proposal.pdf","originalFilename":"proposal.pdf","url":"/api/files/<uuid>-proposal.pdf","contentType":"application/pdf","size":12345}

curl -X POST http://localhost:8080/api/data/dokumen \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"judul":"Proposal","dokumen":"/api/files/<uuid>-proposal.pdf"}'

curl -H "Authorization: Bearer $TOKEN" -o proposal.pdf http://localhost:8080/api/files/<uuid>-proposal.pdf
```

`file`/`image` fields reject arbitrary strings at write time (`must be an uploaded file reference such as /api/files/<filename>`), and they filter like `string` fields.

### List query parameters

- `page` (zero-based, default `0`) and `size` (`1..100`, default `20`).
- `sort=field,asc|desc`, repeat for multiple columns. Default `created_at,desc`. Audit columns `id`, `created_at`, `updated_at` are sortable; `jsonb` fields are not. When a workflow is enabled, `workflow_status` and `workflow_remarks` can be sorted and filtered like regular fields.
- `q=keyword`: case-insensitive search over `string` and `text` fields; `%` and `_` are treated literally.
- `filter[field]=value` for equality, or `filter[field][operator]=value` with `eq`, `ne`, `gt`, `gte`, `lt`, `lte`, `like`, `ilike`, `in` (comma-separated), `isnull` (`true`/`false`).

```bash
curl -H "Authorization: Bearer $TOKEN" 'http://localhost:8080/api/data/permohonan_vendor?page=0&size=10&sort=nilai_kontrak,desc'
curl -H "Authorization: Bearer $TOKEN" 'http://localhost:8080/api/data/permohonan_vendor?filter%5Bstatus%5D=draft'
curl -H "Authorization: Bearer $TOKEN" 'http://localhost:8080/api/data/permohonan_vendor?filter%5Bnilai_kontrak%5D%5Bgte%5D=1000'
curl -H "Authorization: Bearer $TOKEN" 'http://localhost:8080/api/data/permohonan_vendor?q=contoh&filter%5Baktif%5D=true'
```

`like`/`ilike` values are SQL patterns (`%` and `_` are wildcards), for example `filter[nama_vendor][ilike]=%contoh%`. `in` accepts at most 100 values.

### Delete behaviour

- `softDelete: true`: sets `deleted_at`; the row stays in PostgreSQL but is hidden from `GET`, list, `PUT` and repeated `DELETE`.
- `softDelete: false`: physically deletes the row. Deleting a record still referenced by a required relation returns `409`.

Errors use RFC 9457 `application/problem+json`: `400` validation errors (with an `errors` array), `401` missing/expired/invalid token, `403` forbidden (permission missing or non-admin calling a schema endpoint), `404` module/record missing, `409` unique/relation/workflow-state conflicts, `500` unexpected database failures.

## Approval workflow engine

When a module blueprint includes a `workflow`, records carry `workflow_status` (default = `initialStatus`) and `workflow_remarks`. The two columns are system-managed: they are returned by `GET`/list responses and shown in the UI, but sending them in a `POST`/`PUT` data payload is rejected as an unknown field (`400`). Change them only through the transition endpoint.

| Method | Path | Description |
| --- | --- | --- |
| `POST` | `/api/data/{moduleName}/{id}/transition` | Apply one configured transition; returns the updated record |

```bash
curl -X POST http://localhost:8080/api/data/permohonan_vendor/1/transition \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"action": "SUBMIT", "remarks": "Mohon kelulusan"}'
```

Request body: only `action` (required, string) and `remarks` (optional, string or `null`) are accepted; any other property returns `400`. Checks run in this order:

1. Caller must have `can_read` on the module (otherwise `403`). A module without an enabled workflow returns `409`.
2. The body must be a JSON object with a known `action` for this module (`400` otherwise).
3. The record must exist and not be soft-deleted (`404`).
4. The caller must hold at least one role listed in the transition's `allowedRoles` (otherwise `403`). `SUPER_ADMIN` is **not** implicitly allowed; it must be listed explicitly.
5. The record's current `workflow_status` must equal the transition's `from` (`409` otherwise; the update is also optimistic against the expected status).
6. If the transition has `requireRemarks: true`, a non-blank `remarks` value is required (`400`). Remarks are trimmed, capped at 4000 characters, and blank remarks are stored as `null`.

On success the record's `workflow_status` becomes the transition's `to`, `workflow_remarks` becomes the trimmed remarks, and a `WORKFLOW_TRANSITION` audit entry (with old and new snapshots) is written in the same transaction. The response is the full updated record, for example `{ "id": 1, "nama_vendor": "...", "workflow_status": "PENDING_REVIEW", "workflow_remarks": "Mohon kelulusan", ... }`. Failed transitions write no audit entry.

### Transition notifications

A transition may declare optional `notifications` (`notifyRoles` and/or `webhookUrl`, see [Optional approval workflow in a blueprint](#optional-approval-workflow-in-a-blueprint)). After the transition **commits**, `WorkflowNotificationService` listens for `WorkflowTransitionedEvent` (`@TransactionalEventListener(AFTER_COMMIT)`), so a notification failure can never roll back or fail the transition itself; failures are recorded and logged instead.

- **Email (`notifyRoles`)**: all active users holding any listed role who have a non-blank email address receive one email. Recipients are placed in **Bcc**, the sender is `app.notifications.from` (`NOTIFICATIONS_FROM`, default `no-reply@nocode.local`) and the subject is `[Workflow] <label> #<id>: <label> (<ACTION>) -> <STATUS>`. Email is only attempted when `MAIL_HOST` (or `spring.mail.host`) is configured; with a blank host no SMTP connection is made and the delivery is recorded as `SKIPPED`. `SUPER_ADMIN` users are only notified if `SUPER_ADMIN` is listed in `notifyRoles`.
- **Webhook (`webhookUrl`)**: receives a JSON `POST` describing the transition (module, record id, action, transition label, from/to status, remarks, performer, timestamp) using `java.net.http.HttpClient` with `app.notifications.webhook-timeout` (default `5s`). Redirects are never followed. Targets on private, loopback or link-local addresses are refused with `FAILED` unless `NOTIFICATIONS_ALLOW_PRIVATE_WEBHOOK_HOSTS=true`.
- **Audit**: every attempt appends a `NOTIFICATION` row to `_sys_audit_logs` in its own `REQUIRES_NEW` transaction, so it survives even if the surrounding request later fails. `new_data` holds `{action, transitionLabel, fromStatus, toStatus, remarks?, performedBy, occurredAt, email?: {status, recipientCount?, reason?, error?}, webhook?: {status, httpStatus?, target?, error?}}` with statuses `SENT`, `DELIVERED`, `SKIPPED` or `FAILED`. For webhooks only the origin (`scheme://host[:port]`) is stored — never the query string, which may carry secrets.

## Audit trail

Every record write is recorded in `_sys_audit_logs`, an append-only table:

| Column | Type | Notes |
| --- | --- | --- |
| `id` | `bigint` identity | Primary key, increasing |
| `module_name` | `varchar(63)` | Module key (for example `permohonan_vendor`) |
| `record_id` | `bigint` | `id` of the affected `app_*` row |
| `action` | `varchar(32)` | `CREATE`, `UPDATE`, `DELETE`, `WORKFLOW_TRANSITION` or `NOTIFICATION` |
| `performed_by` | `varchar(64)` | Authenticated username (`system` if unavailable) |
| `old_data` | `jsonb` | Row snapshot before the change; `null` for `CREATE` |
| `new_data` | `jsonb` | Row snapshot after the change; `null` for hard `DELETE` |
| `ip_address` | `varchar(64)` | First `X-Forwarded-For` hop, else the socket peer address |
| `created_at` | `timestamptz` | When the change was committed |

- Audit rows are written inside the same `@Transactional` method as the data change: if the write fails (validation error, unique conflict, missing record, rejected transition), no audit row is added.
- `CREATE` has `old_data = null` and the inserted row in `new_data`. `UPDATE` stores both snapshots. Soft `DELETE` stores the row in `old_data` and the row with `deleted_at` set in `new_data`; hard `DELETE` stores `old_data` and `new_data = null`. Transitions record `WORKFLOW_TRANSITION` with `workflow_status`/`workflow_remarks` (and any other changed values) differing between the two snapshots.
- `NOTIFICATION` rows are written after a transition commits, each in its own `REQUIRES_NEW` transaction (`AuditService.recordIndependent`), with `old_data = null` and the delivery summary in `new_data` (see [Transition notifications](#transition-notifications)). Because they describe post-commit deliveries they are not part of the transition's transaction.
- **Immutability:** the trigger `trg_sys_audit_logs_append_only` / function `_sys_audit_logs_block_mutation()` rejects every `UPDATE` and `DELETE` on `_sys_audit_logs` with `_sys_audit_logs is append-only; <op> is not allowed`. Only inserts are possible through normal SQL. There is no API to modify or remove audit entries.

### Reading audit history

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/sys/audit-logs` | List audit entries, newest first (`created_at DESC, id DESC`) |

- Requires a bearer token (`401` otherwise).
- `moduleName` (optional): any user with `can_read` on that module may query it (`403` if not readable, `404` if the module does not exist). Without `moduleName`, only `SUPER_ADMIN` may query (across all modules); other users get `403`.
- `recordId` (optional): positive integer, filters to one record; invalid values return `400`.
- `limit` (optional): `1..500`, default `200`; invalid values return `400`.

```bash
curl -H "Authorization: Bearer $TOKEN" \
  'http://localhost:8080/api/sys/audit-logs?moduleName=permohonan_vendor&recordId=1'
```

Response: an array of `{ "id", "moduleName", "recordId", "action", "performedBy", "oldData", "newData", "ipAddress", "createdAt" }` where `oldData`/`newData` are JSON objects or `null`.

## NoCode Workspace UI

`/` serves a single-page workspace built with vendored Bootstrap 5.3.9 and jQuery 4.1.0 (no CDN, no frontend build step), written as **native ES modules** with no bundler:

| File (`src/main/resources/static/`) | Responsibility |
| --- | --- |
| `index.html` | Markup for every view and modal; loads jQuery and Bootstrap as classic scripts, then `<script type="module" src="/js/main.js">`. Contains no inline scripts (strict CSP). |
| `js/core.js` | Shared state, constants, DOM helpers (`el`, `$` = `window.jQuery`, formatting) and the module registry. |
| `js/auth.js` | Login form, JWT storage (`localStorage` `nocode.jwt`), `GET /api/auth/me` session restore, sign-out, 401 handling. |
| `js/api.js` | `apiAjax` wrapper (adds auth header via `$.ajaxSetup`, rewrites `cache:false` to no-cache headers), RFC 9457 problem parsing, toasts/alerts, queue-429 redirect. |
| `js/datatable.js` | Sidebar modules, dashboard home, data table view, record modal, delete modal and relation/file lookups. |
| `js/workflow.js` | Audit history dialog (diff rendering, `NOTIFICATION` summary) and the transition dialog. |
| `js/studio.js` | App Studio builder (fields, workflow transitions incl. notification inputs), AI draft modal, blueprint export/import. |
| `js/admin.js` | Users & Roles administration view (`#/access`). |
| `js/main.js` | Boot, hash routing (`#/overview`, `#/data/{moduleName}`, `#/studio`, `#/access`), API status, event wiring. |
| `js/app.js` | Thin compatibility entry point: `import './main.js';` (still served at both `/app.js` and `/js/app.js`, and still carries the `NoCode Workspace UI` header comment). |
| `queue.html` + `js/queue.js` | Static Virtual Waiting Room page and its polling script (see [Virtual Waiting Room](#virtual-waiting-room-optional-queue)). |

The modules import each other as native ES modules (`import ... from './workflow.js'`); only function declarations are referenced at runtime, so the mutual references between `datatable.js`, `workflow.js` and `studio.js` are safe. The 401 handler is injected into `api.js` from `main.js` (`setUnauthorizedHandler`) to avoid an `api → auth` import cycle. All DOM is built with jQuery `.text()`/attribute helpers rather than HTML strings.

- **Sign-in screen**: visiting the workspace without a valid JWT shows a full-screen login overlay (`admin` / `admin123` on a fresh database). The JWT is kept in `localStorage` under `nocode.jwt`; reloading verifies it with `GET /api/auth/me` (expired or forged tokens return to the login screen). `$.ajaxSetup` attaches `Authorization: Bearer <token>` to every API call, and any `401` clears the token, resets the workspace and shows the login screen with a "Session expired" notice. The top bar shows the signed-in user, their roles and a **Sign out** button.
- **Permission-driven UI**: the sidebar, overview cards and stats only include modules the user may read. **App Studio**, **AI App Generator**, **New module** and **Edit schema** are shown to `SUPER_ADMIN` only; **New record** needs `can_create`; row **Edit** needs `can_update`; row **Delete** needs `can_delete`. Direct hash navigation to `#/studio` or to a module without `can_read` is blocked with a toast. The UI only hides controls — every call is also enforced by the server.
- **Data view** (`#/data/{moduleName}`) has debounced search, sortable columns, page-size and pagination controls, and Edit/Delete buttons. The record modal is generated from `_sys_fields` metadata (text, number, date, datetime, switch for booleans, option selects, searchable relation selects, file/image pickers, JSON editor) and validates before `POST`/`PUT /api/data/{moduleName}`. Delete asks for confirmation and explains soft vs hard delete. Every row has an **Audit** button (requires `can_read`).
- **Workflow in the data view**: when the module has an enabled workflow the table adds a sortable **Status** column and a **Remarks** column. Status is rendered as a coloured badge (`DRAFT`, `PENDING REVIEW`, `APPROVED`, `REJECTED`, or another configured state). The row's action cell shows one button per transition whose `from` matches the record's current status **and** whose `allowedRoles` include one of the signed-in user's roles (button text is the transition `label`). Clicking a transition opens a dialog showing the status path (`from → to`), an optional or required remarks textarea (required transitions are validated client-side and by the server), and any server error inline. A successful transition shows a `Transitioned to <status>` toast and refreshes the module metadata and table. `SUPER_ADMIN` only sees transition buttons for transitions that explicitly list `SUPER_ADMIN`.
- **Audit history dialog**: **Audit** opens a scrollable dialog listing `GET /api/sys/audit-logs` entries for that record, newest first. Each entry shows an action badge (`CREATE`, `UPDATE`, `DELETE`, `WORKFLOW TRANSITION`), timestamp, performer, IP address and entry id. Transitions also show the transition label, action code and status path (for example `Tolak (REJECT) · Workflow: PENDING REVIEW → REJECTED`). A three-column **Field | Old value | New value** diff table lists only changed fields for `UPDATE`/`WORKFLOW_TRANSITION` (old values tinted red, new values highlighted in the soft sage accent); `CREATE` shows the new row with `—` in the old column and `DELETE` shows the old row with `—` in the new column (soft deletes include the `Deleted at` value). The diff uses field labels from metadata and friendly labels for `Workflow status`, `Workflow remarks`, `Created at`, etc. The dialog is read-only; failed writes never appear.
- **Relation lookups**: relation fields load their options from `GET /api/data/{relationModule}/lookup` using the field's `relationDisplayField` (a search box filters the list when there are more than 5 records; the current value is kept even when it is outside the lookup). The data table shows the resolved label instead of the raw id. If the target module is not readable or the lookup fails, the field falls back to a plain numeric id input.
- **File and image fields**: the modal shows a file input (plus a link to the current file and a **Remove** button when editing). Selected files are validated client-side for the 10 MB cap and uploaded with `POST /api/files/upload` (FormData) before the record JSON is saved; the returned reference goes into the field. The data table renders a download link named after the original file. Because `/api/files/**` requires the bearer token, links fetch the file with the token and download via a blob URL rather than navigating directly.
- **App Studio** (`#/studio`) builds a blueprint visually: add, reorder, remove and configure fields, watch the JSON preview, and deploy with `POST /api/sys/modules`. Opening an existing module locks the storage settings of deployed fields, matching the additive-only update rules; the relation **Display field** remains editable because it is stored in field settings. `file` and `image` are available field types; options and default value are hidden for them.
- **Studio workflow editor**: the *Approval workflow* card in App Studio has an **Enable workflow** switch, an **Initial status** input (default `DRAFT`) and a list of transition rows with `Action code`, `Label`, `From`, `To`, `Allowed roles` (comma-separated role codes) and a **Require remarks** checkbox, plus **+ Add transition** and per-row remove buttons. The editor validates the same rules as the backend (state/role code patterns, unique actions, `from ≠ to`, required label, non-empty roles) and marks invalid rows in red; the JSON preview includes the `workflow` block while enabled and omits it when disabled. Opening an existing module loads its saved workflow (if any), and deploying an update with the switch off disables the workflow (columns stay in place). Deploy feedback mentions `Approval workflow enabled (N transitions)` when a workflow is saved. A note in the card reminds that `workflow_status` and `workflow_remarks` are reserved field names.
- **AI App Generator** accepts an English or Bahasa Melayu prompt and loads a draft blueprint into App Studio via `POST /api/sys/ai-generate`.

### AI App Generator endpoint

| Method | Path | Description |
| --- | --- | --- |
| `POST` | `/api/sys/ai-generate` | Draft blueprint from an English or Bahasa Melayu prompt (`{ "prompt": "..." }`) |

```bash
curl -X POST http://localhost:8080/api/sys/ai-generate \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"prompt": "Saya ingin buat aplikasi inventori dengan nama barang, harga, kuantiti dan tarikh luput"}'
```

The response is `{ "blueprint": { ... }, "summary": "...", "simulated": false, "model": "gpt-4o-mini" }`. The blueprint has already passed the same validation rules as `POST /api/sys/modules`, but it is only a draft: nothing is stored until it is deployed.

Two modes, chosen by configuration in `application.properties` (each value also reads `AI_API_URL`, `AI_API_KEY` and `AI_API_MODEL`):

| Mode | Configuration | Result |
| --- | --- | --- |
| Local simulator (default) | `ai.api.url` blank | `simulated: true`, `model: null`. `AiBlueprintGenerator` matches keywords and builds the draft locally; no external call is made. |
| OpenAI-compatible LLM | `ai.api.url`, `ai.api.model`, optional `ai.api.key` | `simulated: false`, `model` set. The prompt is sent to an LLM via Spring `RestClient`. |

```properties
# OpenAI
ai.api.url=https://api.openai.com/v1
ai.api.key=${AI_API_KEY:}
ai.api.model=gpt-4o-mini

# Local Ollama (OpenAI-compatible endpoint; no key needed)
ai.api.url=http://localhost:11434/v1
ai.api.key=
ai.api.model=llama3.1:8b
```

In LLM mode the service:

- Sends a strict system prompt that pins `ModuleBlueprint` (module keys `moduleName`, `label`, `softDelete`, `fields`; field keys `name`, `label`, `type`, `required`, `unique`, `defaultValue`, `maxLength`, `options`, `relationModule`, `relationDisplayField`) and the field types `string`, `text`, `integer`, `decimal`, `boolean`, `date`, `datetime`, `jsonb`, `file`, `image`, `relation`, and asks for only raw JSON — no markdown fences or explanations. Dropdowns are `string` (or numeric) fields with `options`; there is no `select` type in the DTO.
- Posts `{ "model": "...", "messages": [system, user] }` to `<ai.api.url>/chat/completions` (`/chat/completions` is appended when missing) with `Authorization: Bearer <ai.api.key>` only when the key is not blank.
- Parses `choices[0].message.content` into `ModuleBlueprint` and validates it with the same rules as module deployment. If the reply is not usable JSON or fails validation, it retries **once**, sending the rejected reply and the validation errors back to the model.
- Returns `400` (`Invalid generation prompt`) for a blank or oversized prompt, and `502` (`AI generation failed`) when the provider errors or both attempts are invalid.

`spring.http.clients.imperative.factory=jdk` is set on purpose: the JDK HTTP client is used instead of Apache HttpClient 5 so a provider `503`/`429` is not silently replayed — one attempt is exactly one model call. Connect/read timeouts are `10s`/`180s` because local models can be slow; the workspace UI allows 190s for this request.

## Virtual Waiting Room (optional queue)

Off by default. Enable it for launches or high-traffic windows with `APP_QUEUE_ENABLED=true` (plus optional `APP_QUEUE_MAX_ACTIVE_USERS`, default `200`, and `APP_QUEUE_SESSION_TIMEOUT_MINUTES`, default `10`).

- **Cookies & capacity:** each visitor is identified by an opaque random token in the HttpOnly, `SameSite=Lax`, `Path=/` cookie `NCNS_Q_TOKEN` (never readable from JavaScript). At most `app.queue.max-active-users` tokens hold an *active* seat; extra visitors wait in strict arrival order (FIFO). An active seat expires after `app.queue.session-timeout-minutes` of inactivity — every gated request or status poll slides the expiry forward — and a waiting visitor who stops polling for that long loses their place.
- **Browser visitors:** when the queue is full, plain `GET` navigations are answered `302` to the static `/queue.html` waiting room. That page matches the workspace theme (local Bootstrap 5.3.9 + `app.css`, one external script `/js/queue.js`, no inline scripts so the CSP is unchanged), shows the visitor's queue position, number of people ahead, estimated wait and active-session count, and polls `GET /api/queue/status` every 5 seconds. As soon as the status flips to `admitted: true` the page redirects to `/`.
- **API calls:** un-admitted API requests (anything under `/api/**`, plus requests carrying `X-Requested-With`, an `Authorization` header, a non-`GET`/`HEAD` method or `Accept: application/json`) receive HTTP `429` with `Content-Type: application/problem+json`, a `Retry-After: 5` header, and a body `{ "type": "about:blank", "title": "Waiting room", "status": 429, "detail": "...", "instance": "/api/...", "queue": { ...QueueStatus } }`. The workspace UI detects a 429 with a waiting `queue` payload and navigates to `/queue.html`.
- **Status endpoint:** `GET /api/queue/status` is public (no JWT), never gated, and returns the `QueueStatus` JSON `{enabled, admitted, status, position, ahead, queueLength, activeUsers, maxActiveUsers, estimatedWaitSeconds, pollIntervalSeconds, sessionTimeoutSeconds}` where `status` is `DISABLED`, `ADMITTED` or `WAITING`, `position` is 1-based (`null` once admitted) and `estimatedWaitSeconds = max(5, ceil(position × sessionTimeoutSeconds / maxActiveUsers))`. Each poll registers/re-confirms the caller's place and (re)issues the cookie when needed (`Set-Cookie` with `Max-Age` = timeout, `Cache-Control: no-store`). While the queue is disabled it returns `enabled: false, admitted: true, status: "DISABLED"` and issues no cookie.
- **Always bypassed:** `/queue.html`, `/js/queue.js`, `/css/**`, `/favicon.svg`, `/api/queue/**`, `/vendor/**`, `/actuator/**`, `/admin`, `/admin/**`, `/instances/**` and `/error` — the waiting room and Spring Boot Admin stay reachable at capacity, and assets never consume a seat.
- **In-memory & per instance:** the queue lives in the JVM (`VirtualQueueService`, guarded by one lock) and is cleared on restart. Multi-instance deployments need sticky sessions, or should leave `app.queue.enabled=false`.
- **Tests:** `VirtualQueueServiceTest` (9 unit tests: disabled passthrough, FIFO admission, expiry, sliding timeout, abandoned waiters, token validation, minimum wait estimate, invalid config, concurrency never exceeding capacity) and `VirtualQueueIntegrationTest` (6 HTTP tests: static assets/CSP, cookie issuance and overflow redirect, 429 payload, bypassed paths, expiry hand-off, sliding sessions). `FoundationEmbeddedIntegrationTest` also asserts the queue is disabled by default.

## Run and test

```bash
# fetches the pinned Temurin JDK 27.0.1.1+4 into ~/.cache/freecode-deps/tools if missing
export JAVA_HOME="$(sh scripts/bootstrap-jdk.sh)"
export PATH="$JAVA_HOME/bin:$PATH"
export MAVEN_OPTS="-Djava.net.preferIPv6Addresses=true"

# runs embedded PostgreSQL in ./data/pgdata and serves on $PORT or 8080
./mvnw spring-boot:run

# full test suite (embedded PostgreSQL 18: external DB checks, metadata/DDL, data API, AI draft,
# auth/RBAC, relation lookups and uploads, approval workflow + audit trail, workflow notifications,
# dashboard/export, blueprint import/export, login rate limiting, security headers, virtual queue)
./mvnw -B -ntp test
```

`scripts/bootstrap-jdk.sh` only prints the JDK path when it is already cached; set `JAVA_HOME` to your own JDK 27 installation instead if you prefer. On this VM the JVM otherwise picks an unreachable IPv4 address for Maven Central, so `MAVEN_OPTS=-Djava.net.preferIPv6Addresses=true` is required for dependency downloads.

The workspace UI is at `/` (sign in with `admin` / `admin123` on a fresh database), REST endpoints under `/api`, and Spring Boot Admin at `/admin` (still reachable without a JWT). The integration tests sign in through the real `POST /api/auth/login` endpoint (`testsupport/TestAuth`).

### Browser verification (workspace-only)

The Playwright regression scripts in `.freecode/` (workspace-only, not part of the source archive) exercise the preview UI against `http://127.0.0.1:3000` using the preinstalled Playwright at `/opt/freecode-tools/node_modules/playwright` and the DB port from `data/pgdata/postmaster.pid`. They are excluded from the source archive and require fixture users/modules that they or the operator create first. Run them from the project root with `DB_PORT=<port> node .freecode/<script>.cjs`:

- `.freecode/rbac-ui-check.cjs` — authentication, session restore, `SUPER_ADMIN`/limited permission gating.
- `.freecode/relation-upload-ui-check.cjs` — relation lookups, file/image upload and Studio display-field updates.
- `.freecode/dashboard-export-ui-check.cjs` — Dashboard home and CSV export UI (31 checks): starter cards, records-by-module, activity feed, download credentials/BOM/filtered export, error handling, non-admin scoping, sign-out reset and mobile layout. It creates and removes its own modules/role/user fixtures.
- `.freecode/blueprint-bundle-ui-check.cjs` — Blueprint import/export UI (33 checks): non-admin API 403 and Studio gating, toolbar buttons, export download/token/bundle shape, import modal file input with relation ordering, additive update via pasted JSON with data retention, client-side and server-side error paths, modal reset behavior and mobile layout. It creates and removes its own modules (`ui_bp_*`), role/user and temporary bundle files.
- `.freecode/access-ui-check.cjs` — Users & Roles administration UI (72 checks): tabs, user creation/edit, password reset, active toggle, permissions matrix save/discard, role CRUD, non-admin gating and mobile layout. It creates and removes its own role/user/module fixtures.
- `.freecode/audit-workflow-ui-check.cjs` — approval workflow and audit UI (85 checks). Fixtures: role `MAKER` (create/read/update on `permohonan_vendor`), role `APPROVER` (read/update), users `wf_maker` and `wf_approver` with password `WorkflowPass123!`, and the sample workflow deployed on `permohonan_vendor`. Remove those rows and restart the preview afterwards to return to a clean state.

## User & role administration

All endpoints below require a `SUPER_ADMIN` bearer token (`401` without a token, `403` for any other signed-in user). Errors use RFC 9457 `application/problem+json`: `400` validation (with an `errors` array), `404` missing user/role, `409` duplicates or protected operations (for example an assigned role or the built-in `SUPER_ADMIN` role). Changes take effect immediately on existing tokens because every request reloads the user, roles and permissions from PostgreSQL.

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/sys/users` | List accounts with roles (usernames, no password data) |
| `GET` | `/api/sys/users/{id}` | One account |
| `POST` | `/api/sys/users` | Create an account (`username`, `password` >= 8 chars, `fullName`, `email`, `active`, `roles`) → `201` |
| `PUT` | `/api/sys/users/{id}` | Update `fullName`, `email`, `active`, `roles` (username is immutable; partial body keeps unchanged fields) |
| `PATCH` | `/api/sys/users/{id}/status` | `{ "active": true|false }` — activate or deactivate |
| `POST` | `/api/sys/users/{id}/reset-password` | `{ "password": "..." }` → `204` |
| `DELETE` | `/api/sys/users/{id}` | Delete the account and its role links → `204` |
| `GET` | `/api/sys/roles` | List roles with `userCount` |
| `POST` | `/api/sys/roles` | Create a role (`roleCode` matching `^[A-Za-z][A-Za-z0-9_]{0,63}$`, `roleName`) → `201` |
| `PUT` | `/api/sys/roles/{roleCode}` | Rename a role (`roleName` only; the code is immutable) |
| `DELETE` | `/api/sys/roles/{roleCode}` | Delete an unassigned role → `204` |
| `GET` | `/api/sys/permissions` | `{ roles, modules, grants }` — `grants[roleCode][moduleName]` is a full roles × modules grid with all-false defaults |
| `PUT` | `/api/sys/permissions/{roleCode}` | `{ "grants": { "<moduleName>": { "canCreate", "canRead", "canUpdate", "canDelete" } } }` — replaces every grant for that role; all-false modules are deleted from `_sys_module_permissions` |

Safety rules: you cannot deactivate, delete or remove `SUPER_ADMIN` from your own account; the last active `SUPER_ADMIN` account cannot be deactivated, deleted or demoted (`409`); the built-in `SUPER_ADMIN` role cannot be deleted and its matrix is read-only because it bypasses module permissions; a role still assigned to users cannot be deleted; unknown roles or modules in a payload return `400`.

### Users & Roles page in the UI

`SUPER_ADMIN` users see an **Administration → Users & Roles** sidebar section linking to `#/access` (other users do not see the section and are redirected to Overview with a toast if they open the hash directly). The page has two Bootstrap tabs:

- **Users** — searchable table (avatar initial, username with a `You` badge on your own account, full name, email, role chips, Active/Inactive pill, created date). **+ New user** opens a modal with username, password, full name, email, an active switch and role checkboxes; **Edit** reuses it (username locked, password hidden) to change details, roles and active state; **Reset password** asks for a new password twice; **Deactivate** asks for confirmation and **Activate** applies directly; **Delete** asks for confirmation and explains that role links are removed permanently. Your own Deactivate and Delete buttons are disabled with a tooltip. Server validation errors (for example a duplicate username) appear inline in the modal.
- **Permissions Matrix** — pick a role (`MAKER`, `APPROVER`, `VIEWER`, …), then toggle **Create / Read / Update / Delete** checkboxes per deployed module and click **Save permissions** to write directly to `_sys_module_permissions`. Unsaved changes show an indicator; **Discard** restores saved values and switching roles with unsaved changes asks for confirmation. Rows with all four boxes unchecked are removed from the table. `SUPER_ADMIN` is shown read-only with every box checked. A roles list under the matrix supports **+ New role**, **Rename** and **Delete** (disabled for `SUPER_ADMIN` and for roles still assigned to users).
- On small screens the matrix scrolls inside its card with a sticky module column and the tabs stay on one line.

## Blueprint import and export (App Studio)

### `GET /api/sys/export-blueprints`

SUPER_ADMIN only (`401` without a token, `403` for other roles). Downloads every registered module as one JSON attachment named `blueprints_<yyyyMMdd-HHmmss>.json` with `Content-Type: application/json;charset=UTF-8`, `Content-Disposition: attachment`, `Cache-Control: no-store`, `X-Content-Type-Options: nosniff` and `X-Blueprint-Module-Count`.

```json
{
  "format": "nocode-blueprint-bundle",
  "version": 1,
  "exportedAt": "2026-12-16T09:20:00Z",
  "modules": [
    { "moduleName": "...", "label": "...", "softDelete": true, "fields": [ ... ], "workflow": { ... } }
  ]
}
```

Each entry in `modules` uses the same shape as `POST /api/sys/modules`: fields carry `name`, `label`, `type`, `required`, `unique`, `defaultValue`, `maxLength`, `options`, and for relations `relationModule`/`relationDisplayField`; the optional `workflow` carries `initialStatus` and `transitions` (`action`, `label`, `from`, `to`, `allowedRoles`, `requireRemarks`). Relations and approval workflows therefore travel inside the same bundle. Physical names (`tableName`, `columnName`) and timestamps are derived by the server and are not exported.

### `POST /api/sys/import-blueprints`

SUPER_ADMIN only. The request body is a JSON bundle (the download from `export-blueprints` or a hand-written bundle containing `modules`).

- Envelope checks (`format` must be `nocode-blueprint-bundle` when present, only `version: 1` is accepted, `modules` is required, duplicate module names are rejected) and every module runs through the same validation as a single-module save. All errors are returned together as `400` RFC 9457 `application/problem+json` with an `errors` array whose entries are prefixed `modules[<index>] (<moduleName>): ...`; malformed JSON returns `400` "Malformed request body".
- Relation targets are applied first automatically, even when the dependent module appears earlier in the bundle. A target that is neither in the bundle nor already registered (or a relation cycle between new modules) returns `400` with `errors` before any DDL runs.
- Each module is then created or updated inside one transaction through the same `MetadataService.saveModule` / `DynamicDdlService` path as App Studio deploy: tables are created or extended with additive `ALTER TABLE`s, existing data is preserved, and `_sys_modules`, `_sys_fields`, `_sys_relations` and `_sys_workflows` are synchronised. Destructive changes (removing a field, changing type/required/unique/maxLength/relation/default) return `409` `"Module schema conflict"`; PostgreSQL rejections return `422`. If any module fails, the entire bundle — including DDL already executed for earlier modules — is rolled back.
- Success returns `200` with `{ "imported": n, "created": c, "updated": u, "modules": [{ "moduleName", "action": "created|updated", "tableName", "fieldCount" }] }` in the order modules were applied. Re-importing the same bundle is a safe no-op schema update (`created: 0`, `updated: n`) that leaves records untouched; an empty `modules` array returns zeros.

### App Studio toolbar

`#view-studio` adds **Export All Blueprints** (downloads the bundle with the Bearer token, reads the attachment filename, toasts the module count and shows failures in the studio feedback box) and **Import Blueprints** (opens a modal where you choose a `.json` file — which fills the editable JSON textarea — or paste a bundle). The modal explains that imports are additive and never drop tables or rows, shows server `errors` inside the alert on failure, and on success closes, refreshes module pickers/sidebar/overview, and shows a per-module summary in the studio feedback area. Both buttons live in the Studio view, so non-SUPER_ADMIN users never see them.

## Dashboard home and CSV export

### `GET /api/sys/dashboard-stats`

Any signed-in user (`401` without a token) receives JSON scoped to the modules they can READ (`SUPER_ADMIN` sees every enabled module and the full audit trail):

| Field | Description |
| --- | --- |
| `generatedAt` | Server timestamp (UTC) |
| `superAdmin` | Whether the caller bypasses module permissions |
| `moduleCount`, `totalRecords`, `pendingApprovals` | Accessible modules, their active (not soft-deleted) records, and records awaiting a workflow transition |
| `modules[]` | `moduleName`, `label`, `tableName`, `softDelete`, `workflowEnabled`, `recordCount`, `pendingApprovals` |
| `pendingByModule[]` | `moduleName`, `label`, `total`, `byStatus[{status, count}]` — active records whose `workflow_status` equals a transition `from` state |
| `recentActivity[]` | Up to 12 newest audit entries (`id`, `moduleName`, `recordId`, `action`, `performedBy`, `oldData`, `newData`, `ipAddress`, `createdAt`), only for readable modules |

The Overview page after sign-in shows Bootstrap cards for **Total records**, **Pending approvals** and **Accessible modules**, a **Records by module** card linking into each data view, and a **Recent activity** feed using the audit badges (workflow transitions include the status change). The dashboard reloads whenever Overview is opened or refreshed and is cleared on sign-out.

### `GET /api/data/{moduleName}/export?format=csv`

Requires READ on the module (`401` unauthenticated, `403` without READ, `404` unknown module). Accepts the same `q`, `sort` and `filter[...]` parameters as the list endpoint and always exports **every** matching active record (soft-deleted rows are excluded); `page`/`size` are rejected with `400`, as is any `format` other than `csv` (omitting `format` defaults to CSV). Errors use RFC 9457 `application/problem+json`.

- Response: `Content-Type: text/csv;charset=UTF-8`, `Content-Disposition: attachment; filename="<module>_<yyyyMMdd-HHmmss>.csv"`, `X-Export-Row-Count`.
- The file starts with a UTF-8 BOM (`EF BB BF`) and uses CRLF line endings so Microsoft Excel and OnlyOffice open Bahasa Melayu text cleanly.
- Header row: `ID`, each field's label (falling back to its name), then `Workflow status`/`Workflow remarks` for workflow modules, plus `Created at` and `Updated at`. Values follow RFC 4180 quoting (`"` doubled, commas/newlines wrapped in quotes); `null` is empty, booleans are `true`/`false`, timestamps are ISO-8601 UTC, JSONB is compact JSON.
- Every module's data table has an **Export CSV** button next to the search box. It downloads via `fetch` with the Bearer token, includes the current search text and sort order, shows a toast with the row count and displays server errors above the table.
