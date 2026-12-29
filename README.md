# MCP Hub

[![Build](https://github.com/lubos-svoboda/mcp-hub/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/lubos-svoboda/mcp-hub/actions/workflows/build.yml)
[![Version](https://img.shields.io/github/v/tag/lubos-svoboda/mcp-hub?sort=semver&label=version)](https://github.com/lubos-svoboda/mcp-hub/pkgs/container/mcp-hub)

One long-running [MCP](https://modelcontextprotocol.io) server that gives AI assistants access to
databases, Grafana, Harbor, JFrog Artifactory, Jira Cloud and other MCP servers. Every client session on
the machine shares it.

## Features

- **Eight kinds of environment, all configured in one list:**
  - Oracle, PostgreSQL and SQL Server databases;
  - Grafana: logs from Loki and the HTTP API;
  - Harbor: image versions, tags and scan results;
  - JFrog Artifactory: image tags, Maven versions and AQL searches;
  - Jira Cloud: reading, searching and changing issues, worklogs and attachments;
  - other MCP servers, whose tools the hub publishes among its own.
- **One set of tools.** Each tool takes an `environment` parameter instead of being repeated once per
  database, so ten databases cost the client's context no more than one.
- **Shared by every session.** The server speaks streamable HTTP, so every editor window and assistant
  session uses the same process and the same connections.
- **Automatic recovery.** The server starts even when nothing can be reached and picks an environment up as
  soon as it becomes reachable. Nothing needs restarting after a VPN reconnect.
- **Visible state.** The state of every environment and its last error are on a status page, in
  `list_environments` and in every failed query.
- **Only what you need now.** A switch on the status page turns an environment off for every client, and a
  [profile](#tags-and-profiles) leaves only a group of them on, such as production.
- **Reading cannot write.** Queries run in a read-only transaction, so the database itself refuses any
  write. Changes go through separate tools that work only on writable environments. SQL Server has no
  read-only transaction; see [MSSQL](#mssql).
- **Microsoft Entra ID sign-in** for Azure Database for PostgreSQL and Azure SQL Database. Sign in once on
  the status page; the server renews the token on its own.
- **Limited answers.** Rows, answer size, text length and query time have limits per environment, and an
  answer says when one cut it.
- **Schema tools:** table descriptions, name search, source of programs and views, and execution plans.
- **A log of every call** with its arguments, duration and outcome.

## Why

The usual way to give an assistant access to several databases is one MCP server process per
database, spoken to over `stdio`. That has three drawbacks:

- **The tools are duplicated.** Each server repeats the same tools under its own prefix, so four
  databases mean four copies of every tool definition in the client's context.
- **Every client session pays for its own processes.** `stdio` is a one-to-one pipe between a
  client and a process, so each editor window starts its own servers and opens its own database
  connections.
- **Connection state is invisible.** A failure surfaces only on the query that hit it, and
  nothing records which databases are reachable or why one is not.

## Quick start

With Docker and nothing else installed:

1. Create a configuration directory `~/.mcp-hub/` with `application.yaml` and `secrets.env`, as
   described under [Configuration](#configuration). [`examples/`](examples) holds both files,
   ready to copy.
2. Start the published image:

   ```bash
   docker run -d --name mcp-hub --restart unless-stopped -p 127.0.0.1:8282:8282 -v ~/.mcp-hub:/config:ro -v mcp-hub-state:/state ghcr.io/lubos-svoboda/mcp-hub
   ```

- On Windows, write the full path instead of `~`, for example `C:/Users/you/.mcp-hub`.
- On Linux, add `--add-host host.docker.internal:host-gateway` when a database runs on the
  machine itself. Docker Desktop defines that name on its own.

Open <http://127.0.0.1:8282/> to see the state of every environment, then
[connect a client](#connecting-a-client).

## Configuration

The configuration lives outside the repository, in a directory of your own such as
`~/.mcp-hub/`:

```
~/.mcp-hub/
  application.yaml   environments and limits; refers to credentials by variable name
  secrets.env        the credentials themselves, one VARIABLE=value per line
  certs/             optional: certificates of private authorities, for environments reached over HTTPS
```

[`examples/`](examples) holds a complete starting point.

Every environment is an entry under `mcp-hub.environments`. Its key is the name every tool
expects, and it is a free label: the same database may appear twice under different accounts,
and nothing is ever inferred from the name.

```yaml
mcp-hub:
  environments:
    ORACLE_SALES_DB:
      type: ORACLE
      description: Sales system. Use it for orders, invoices and customers.
      url: jdbc:oracle:thin:@//oracle.example.internal:1521/SALES
      username: ${ORACLE_SALES_USERNAME}
      password: ${ORACLE_SALES_PASSWORD}
```

### Properties of every environment

| Property | Required | Purpose |
|---|---|---|
| `type` | yes | `ORACLE`, `POSTGRESQL`, `MSSQL`, `GRAFANA`, `HARBOR`, `ARTIFACTORY`, `JIRA` or `MCP`. Selects how the environment is reached. |
| `description` | yes | Shown to the assistant by `list_environments`. See [writing a description](#writing-a-description). |
| `url` | yes | The JDBC URL of a database, the base address of a Grafana, Harbor, Artifactory or Jira instance, or the whole address of an MCP server's endpoint. |
| `read-only` | no | `true` by default. Only `false` lets the writing tools change anything. An `MCP` environment lists its [`tools`](#tools-of-an-mcp-server) instead. |
| `authentication` | no | `PASSWORD` by default. `ENTRA` signs a PostgreSQL or SQL Server environment on Azure in with Microsoft Entra ID; see [Microsoft Entra ID](#microsoft-entra-id). |
| `entra-account` | with `ENTRA` | The entry under `mcp-hub.entra-accounts` to sign in with. |
| `tags` | no | What the environment belongs to, for example `[prod, shop]`. See [tags and profiles](#tags-and-profiles). |
| `enabled` | no | `true` by default. `false` keeps the entry without using it: the server does not connect to it, its variables need not be defined, and the status page cannot switch it on. |

### Writing a description

`list_environments` hands the description to the assistant, and it is the only thing that tells
two similar environments apart. Write it as a hint about when to use the environment rather
than as a label:

```yaml
description: >-
  Sales system, production copy refreshed nightly. Use it for questions about orders,
  invoices and customers; product reference data lives in POSTGRES_CATALOG_DB.
```

### Tags and profiles

Tags say what an environment belongs to. A profile is a name for one or more of them and takes every
environment with at least one of its tags:

```yaml
mcp-hub:
  profiles:
    development: [dev, test]
    production: [prod]
  environments:
    POSTGRES_CATALOG_DB:
      tags: [prod, shop]
      # type, description, url and the rest as usual
```

Profiles are selected on the [status page](#choosing-the-environments), which starts with `All`, every
environment. Tags alone change nothing; the page shows and filters by them, and `list_environments` hands
them to the assistant. A profile with a tag no environment has stops the start, because it is most likely a
typing error.

### Oracle

```yaml
ORACLE_SALES_DB:
  type: ORACLE
  description: Sales system. Use it for orders, invoices and customers.
  url: jdbc:oracle:thin:@//oracle.example.internal:1521/SALES
  username: ${ORACLE_SALES_USERNAME}
  password: ${ORACLE_SALES_PASSWORD}
  schema: SALES
```

- `username` and `password` are required.
- `schema` is optional and limits the schema tools to one owner, written in upper case as the
  dictionary stores it. Without it they cover every schema the account can see.
- The thin driver is used, so no Oracle client installation and no `NLS_LANG` are needed.
  Databases on regional character sets such as `EE8ISO8859P2` are supported.
- `get_query_plan` reads the cursor cache and needs `SELECT_CATALOG_ROLE` or an equivalent grant
  on `V$SQL`. Everything else works with a plain account.
- For TLS, use a `jdbc:oracle:thin:@tcps://…` URL with the driver's usual properties.

### PostgreSQL

```yaml
POSTGRES_CATALOG_DB:
  type: POSTGRESQL
  description: Product catalogue. Use it for products, prices and stock levels.
  url: jdbc:postgresql://postgres.example.internal:5432/catalog
  username: ${POSTGRES_CATALOG_USERNAME}
  password: ${POSTGRES_CATALOG_PASSWORD}
  schema: catalog
```

- `username` and `password` are required.
- `schema` is optional and limits the schema tools to one schema. Without it they cover every
  schema except the system catalogs.
- `schema` does not change where a query looks for tables. When they live outside the database's
  `search_path`, add it to the URL, for example `?currentSchema=catalog,public`, so that queries
  can name tables without the schema.
- For TLS, add the driver's parameters to the URL, for example
  `?sslmode=verify-full&sslrootcert=/config/certs/ca.pem`.

### MSSQL

Microsoft SQL Server and Azure SQL Database, which speak the same protocol and SQL.

```yaml
MSSQL_ORDERS_DB:
  type: MSSQL
  description: Orders on SQL Server. Use it for orders and their lines.
  url: jdbc:sqlserver://sqlserver.example.internal:1433;databaseName=orders;encrypt=true
  username: ${MSSQL_ORDERS_USERNAME}
  password: ${MSSQL_ORDERS_PASSWORD}
  schema: dbo
```

- `username` and `password` are a SQL login, or nothing with [Entra](#microsoft-entra-id) on Azure SQL.
- `schema` is optional and limits the schema tools to one schema. Without it they cover every
  schema except `sys` and `INFORMATION_SCHEMA`.
- For TLS, set `encrypt=true` in the URL and, for a certificate the JVM does not trust,
  `trustServerCertificate=true` or `trustStore=...`.
- `get_query_plan` returns SQL Server's estimated plan (`SET SHOWPLAN_TEXT`); the statement is
  planned, not run.

**Reading is not enforced by the database.** SQL Server has no read-only transaction, so for an
`MSSQL` environment the hub can only run every query in a transaction that it always rolls back.
That undoes any change to data and almost any change to structure, but not what SQL Server never
rolls back:

- values drawn from a sequence (`NEXT VALUE FOR`) and from an `IDENTITY` column,
- what a procedure does outside the database, for example `sp_send_dbmail`, `xp_cmdshell` or a call
  over a linked server,
- statements SQL Server refuses inside a transaction, such as `CREATE DATABASE`, which fail instead.

Give an `MSSQL` environment a login that may only read, for example a user in the role
`db_datareader` and nothing more. That, not the hub, is what keeps such a database unchanged; the
hub's `read-only: true` still keeps `execute_write_statement` away from it.

### Microsoft Entra ID

Azure Database for PostgreSQL and Azure SQL Database can admit users by their Microsoft Entra ID
sign-in instead of a password. Such an environment names an Entra account; you sign in once on the
[status page](#status-page), and from then on the server renews the access token on its own.

```yaml
mcp-hub:
  entra-accounts:
    WORK:
      tenant-id: 00000000-0000-0000-0000-000000000000
      expected-user: you@example.com
  environments:
    AZURE_REPORTING_DB:
      type: POSTGRESQL
      description: Reporting database on Azure. Use it for monthly figures.
      url: jdbc:postgresql://reporting.postgres.database.azure.com:5432/reporting?sslmode=require
      username: app_readers
      authentication: ENTRA
      entra-account: WORK
```

| Property of an account | Required | Purpose |
|---|---|---|
| `tenant-id` | yes | The directory the account belongs to, as `az account show --query tenantId` prints it. A sign-in into any other tenant is refused. |
| `expected-user` | no | When set, a sign-in by anybody else is refused, so one account cannot stand in for another. |
| `client-id` | no | The application that signs in. See [the client ID](#the-client-id). |
| `pgpass-file` | no | A PostgreSQL password file to write the current token to, for other clients. See [sharing the sign-in](#sharing-the-sign-in-with-other-clients). |

- For PostgreSQL, `username` is the database role the token is mapped to: your own user principal
  name, or the name of an Entra group that was made a principal of the database. There is no password.
- For Azure SQL, leave `username` out: the database reads the user from the token, which must be a
  user of the database (`CREATE USER [you@example.com] FROM EXTERNAL PROVIDER`), directly or
  through a group.

  ```yaml
  AZURE_ORDERS_DB:
    type: MSSQL
    description: Orders on Azure SQL. Use it for orders and their lines.
    url: jdbc:sqlserver://orders.database.windows.net:1433;databaseName=orders;encrypt=true
    authentication: ENTRA
    entra-account: WORK
  ```

- The sign-in asks for a token for Azure's open-source databases; a token for Azure SQL follows from
  the same sign-in when an `MSSQL` environment first needs one, without signing in again.
- Only `POSTGRESQL` and `MSSQL` environments can use `ENTRA`; any other stops the start.
- Every environment naming the same account shares its sign-in, so several databases reached as
  the same person need only one. A second account is needed only for a different user or a
  different tenant. The subscription `az account set` selects plays no part in a database token.
- Every connection carries the application name `mcp-hub/<signed-in user>`. The database often knows only
  the group it was reached as, and this tells who is behind a session.

**Signing in.** Until an account is signed in, its environments are down with the reason
`Entra account WORK is not signed in; sign in at http://localhost:8282/status.`, so an assistant
can pass the address on, and the account's card at the top of the status page says how many
environments wait for it and offers the sign-in.

```
/status ─ Sign in ─▶ Microsoft sign-in in your browser (MFA, …) ─▶ back to /status
                     └ answer posted to http://localhost:<port>/     environments up within seconds

new connection ─▶ current access token ─ runs out within 5 minutes? ─▶ renewed with the refresh token
```

Access tokens live 60 to 90 minutes and are renewed shortly before they run out. A connection
already established is not affected when its token expires, because the database checks the
token only when a connection signs in. You have to sign in again only when:

- **the server restarts**, because tokens are kept in memory only and never written to disk;
- **Entra refuses the refresh token**, for example when your organisation's sign-in frequency runs
  out, after a password change or when your sessions are revoked. The account then turns to
  `SIGN_IN_REQUIRED`, and the status page shows Entra's reason.

**Signing out** on the status page forgets the tokens and closes the pooled connections, so that
nothing keeps using the sign-in.

#### Sharing the sign-in with other clients

With `pgpass-file` set on an account, the server also writes the account's current token into a
PostgreSQL password file, so that psql, an IDE or another tool reaches the same databases without
signing in on its own. It is off unless set.

```yaml
mcp-hub:
  entra-accounts:
    WORK:
      tenant-id: 00000000-0000-0000-0000-000000000000
      pgpass-file: /pgpass/pgpass.conf
```

- Every server and user of the account's environments gets one line, `host:port:*:user:token`,
  written after a sign-in and renewed ahead of time about every hour, even while nobody uses the
  hub. Signing out removes the lines.
- Other lines stay as they are. Lines for the same host and user are replaced, since they could
  only hold an older token, and the server's lines go first, because clients use the first match.
- The file is replaced in one step, so a client never reads it half written, and on Linux and
  macOS it is readable by its owner only, as PostgreSQL clients require.
- This puts an access token on disk: whoever can read the file can reach the databases until the
  token expires, at most 90 minutes later. The refresh token itself never leaves memory.

Where the file goes depends on how the server runs. In Docker, mount the **directory** holding
it, not the file: the file is replaced by renaming a new one next to it.

| Server runs | Clients look for | Mount and settings |
|---|---|---|
| Docker Desktop on Windows | `%APPDATA%\postgresql\pgpass.conf` | `-v "$env:APPDATA\postgresql:/pgpass"` (PowerShell), `pgpass-file: /pgpass/pgpass.conf`; see below when that directory cannot be shared |
| Docker on Linux or macOS | the file `PGPASSFILE` names | `-v ~/.mcp-hub-pgpass:/pgpass --user "$(id -u):$(id -g)"`, `pgpass-file: /pgpass/pgpass`, and `export PGPASSFILE=~/.mcp-hub-pgpass/pgpass` for the clients |
| Without Docker | `%APPDATA%\postgresql\pgpass.conf` or `~/.pgpass` | the path itself, for example `pgpass-file: /home/you/.pgpass` |

On Linux the container has to run as you: it otherwise runs as a system user of its own, which may
not write into your directory, and a file it created would belong to that user, so you could not
read it. A directory of its own keeps your home directory out of the container; `PGPASSFILE`
points the clients at it. Create the directory before starting the container.

On Windows, Docker Desktop mounts only directories it shares, and `AppData` is often not among
them; the container then fails to start with `the path … is not shared from the host`. Either add
`%APPDATA%\postgresql` under *Settings → Resources → File sharing*, or keep the file in a directory
that is shared and point the clients at it, for example next to the configuration:

```powershell
New-Item -ItemType Directory -Force "$env:USERPROFILE\.mcp-hub\pgpass"
[Environment]::SetEnvironmentVariable('PGPASSFILE', "$env:USERPROFILE\.mcp-hub\pgpass\pgpass.conf", 'User')
```

Then mount `%USERPROFILE%\.mcp-hub\pgpass` at `/pgpass` and keep `pgpass-file: /pgpass/pgpass.conf`.
With Docker Compose, a `compose.override.yaml` next to your configuration keeps the mount out of the
repository; list both files in `.env` as `COMPOSE_FILE=compose.yaml;<path>\compose.override.yaml`.

A program reads `PGPASSFILE` only when it starts after it was set. An IDE started from a launcher
such as JetBrains Toolbox inherits the launcher's environment, so quit and restart the launcher
too; IntelliJ IDEA and DataGrip then find the file with the *pgpass* authentication of a data source.

#### The client ID

Signing in needs an application registered in Entra ID. The default `client-id` is the public
client of the Azure CLI, `04b07795-8ddb-461a-bbee-02f9e1bf7b46`, which every tenant already knows
and which may request tokens for Azure databases. No registration and no administrator consent
are needed, and the Azure identity libraries use the same default. Sign-ins then appear in the
Entra logs as the Azure CLI, and the same Conditional Access policies apply.

If your organisation wants tools to use a registration of their own, register a public client
with the redirect URI `http://localhost` and the delegated permission *Azure OSSRDBMS Database →
user_impersonation*, and put its ID into `client-id`.

Entra answers on the root of the server, `http://localhost:<port>/`, because that is the
redirect URI the Azure CLI registers: `localhost` with any port and no path. The port is the one
your browser used to open the status page, so a container port published under another number
works as well.

### Grafana

```yaml
GRAFANA_PROD:
  type: GRAFANA
  description: Production monitoring. Use it for logs and dashboards of the live system.
  url: https://grafana.example.internal/
  token: ${GRAFANA_PROD_TOKEN}
  ca-file: /config/certs/internal-ca.pem
```

- `token` is required: a
  [service account token](https://grafana.com/docs/grafana/latest/administration/service-accounts/).
  The Viewer role is enough for reading; `grafana_api_write` needs Editor on a writable instance.
- `ca-file` is optional. It names a PEM file, which may hold several certificates, and the
  instance then trusts exactly those instead of the JVM's default authorities. Use it when the
  instance's certificate is signed by a private authority. The path is the one the server sees:
  in Docker the configuration directory is mounted at `/config`.
- Logs are read from the first Loki datasource the instance lists, through Grafana's datasource
  proxy, so the one token serves both.
- The probe lists the datasources with the token rather than asking the health endpoint, which
  Grafana answers without one. A deleted or expired token therefore shows as down with
  `Grafana refused the token (HTTP 401)`, and an instance whose token sees no Loki datasource stays
  up with a note that the log tools cannot work.
- Redirects are not followed and every endpoint stays on the configured address, because the token
  travels with each request. If Grafana answers with a redirect, point `url` at the final address.

### Harbor

```yaml
HARBOR_TEAM:
  type: HARBOR
  description: Container images of the team's services. Use it to find which tags an image has.
  url: https://harbor.example.internal/
  project: team
  username: robot$team+reader
  token: ${HARBOR_TEAM_TOKEN}
  ca-file: /config/certs/internal-ca.pem
```

- `username` and `token` are a
  [robot account](https://goharbor.io/docs/main/working-with-projects/project-configuration/create-robot-accounts/)
  and its secret. Pulling and listing the project's repositories and artifacts is enough.
- `project` is required. The probe checks the credentials against it, and `list_harbor_artifacts`
  looks for repositories in it.
- The probe lists one repository of the project rather than reading the project itself, which a
  robot account usually may not do. A deleted, disabled or expired robot account therefore shows as
  down with `Harbor refused the credentials (HTTP 401)`.
- The tools only read, so a Harbor environment is always read-only. `ca-file`, redirects and the
  configured address work as for Grafana.
- A repository name may contain slashes, for example `payments/api`. Harbor expects each of
  them escaped twice in the path, as `%252F`; `list_harbor_artifacts` does that on its own.
- `scan` of a version is `null` when Harbor has not scanned it or when the account may not see the
  result.

### Artifactory

```yaml
ARTIFACTORY:
  type: ARTIFACTORY
  description: Docker images and Maven artifacts. Use it to find which tags an image has.
  url: https://artifactory.example.internal/
  token: ${ARTIFACTORY_TOKEN}
  ca-file: /config/certs/internal-ca.pem
```

- `token` is a JFrog access token, sent as `Authorization: Bearer`. A personal token from the web
  login that `jf login` uses reads what you may read; no username is needed.
- The probe lists the repositories with the token rather than pinging, which Artifactory answers
  without one. An expired or revoked token therefore shows as down with
  `Artifactory refused the token (HTTP 401)`, and a token that may read no repository stays up
  with a note.
- The tools only read, so an Artifactory environment is always read-only. `ca-file`, redirects and
  the configured address work as for Grafana.
- `list_artifactory_docker_tags` finds the tags with AQL, because the registry API lists them
  without a date. Unless the token belongs to an administrator, Artifactory accepts an AQL items
  query only when it names `repo`, `path` and `name`; the tool does, and a query given to
  `artifactory_aql_search` must too.
- A remote repository holds only what somebody already fetched through Artifactory. AQL searches
  it as its cache, for example `docker-hub-cache`, and the Maven versions of Maven Central behind
  a virtual repository are only those downloaded so far. The `created` time of a tag in a cache is
  its first pull through Artifactory, not its release.
- `artifactory_api_request` accepts plain-text answers too, because some endpoints, such as
  `/artifactory/api/search/latestVersion`, give no JSON.

### Jira

```yaml
JIRA:
  type: JIRA
  description: Issues of the shop team. Use it for tickets, their comments, worklogs and attachments.
  url: https://example.atlassian.net/
  username: you@example.com
  token: ${JIRA_TOKEN}
  read-only: false
  projects: [SHOP]
```

- `username` is the e-mail address of your Atlassian account and `token` an
  [API token](https://id.atlassian.com/manage-profile/security/api-tokens) of it, sent together as
  `Authorization: Basic`. The tools see and change what you may.
- The tools speak REST API version 2, whose descriptions and comments are plain
  [wiki markup](https://jira.atlassian.com/secure/WikiRendererHelpAction.jspa?section=all)
  (`h2.`, `*bold*`, `{code}`), not the JSON tree of Atlassian Document Format that version 3 uses.
  Write them as wiki markup, not Markdown.
- `get_jira_issue` reads the issue, its remote links and its children at the same time and returns
  them as one answer without empty fields, links and icons: users, statuses, priorities and
  options as their names, custom fields under their names.
- The probe asks who the token belongs to (`/rest/api/2/myself`). A refused token stops the hub
  from signing in, as for a database, because Jira Cloud answers a run of failed sign-ins with a
  CAPTCHA that only a sign-in in a browser clears; see [refused credentials](#refused-credentials).
- When Jira limits the rate of requests (HTTP 429), a read is tried once more if Jira asks to wait
  at most 5 seconds; a change is never repeated, and the error says how long to wait.
- `projects` is required for a writable environment: the writing tools change issues of these
  projects only and refuse anything else before it reaches Jira. `jira_api_write` sends only a
  request whose issues it can tell: a path under `/rest/api/2/issue/<key>` or
  `/rest/agile/1.0/issue/<key>`, creating an issue, adding or removing a link (asking Jira which
  issues the link joins), and the Agile endpoints that move the issues listed in the body to a
  sprint, the backlog or an epic. Everything else, an issue named by its numeric id, an attachment,
  a filter or a sprint itself, is refused.
- Comments a service desk keeps from the customer carry `"internal": true`.
- `find_similar_jira_issues` asks Atlassian's GraphQL gateway (`/gateway/api/graphql`) for the issues
  Rovo's graph inference finds alike, the same query `twg jira workitem similar` sends. The REST API
  has no such search. It is not a public API: Atlassian may change it without notice.
- `search_jira_issues` says on its first page about how many issues match in all, which Jira counts
  separately from an index that may lag a few seconds. `get_jira_issue` reads up to 10 issues at
  once. `jira_api_request` sends a body as POST only to the endpoints that read through one:
  `issue/bulkfetch`, `search/approximate-count` and `jql/parse`.
- A new description replaces the old one whole, and Jira does not refuse a change someone else made
  meanwhile, so read the issue before changing it. Labels and components are added and removed
  one by one instead, so values others set stay.

Attachments pass through one folder shared by every Jira environment, set under `mcp-hub.jira`:

```yaml
mcp-hub:
  jira:
    attachment-dir: /attachments
    client-attachment-dir: C:/Users/you/jira-files
```

| Setting | Default | Purpose |
|---|---|---|
| `attachment-dir` | none | The folder, as the server sees it. Without it the attachment tools are off. It must exist and be writable, or the server does not start. |
| `client-attachment-dir` | none | The same folder as clients see it, when the server runs in Docker. Paths in answers use it, and a file to upload may be named by it. |
| `max-attachment-bytes` | 52428800 | Largest file uploaded or downloaded. |
| `download-retention-hours` | 24 | Downloads older than this are deleted, checked every hour. |

- `download_jira_attachment` saves into `downloads/` inside the folder, named after the
  attachment's id, which Jira never reuses, so client sessions sharing the server never overwrite
  each other's files. A file is written under a temporary name first, so nobody reads half of it,
  and an attachment already there is not fetched again.
- `upload_jira_attachment` takes a file anywhere in the folder and deletes it once Jira holds it;
  a failed upload leaves it in place. A path leading out of the folder, a link included, is refused.

### MCP

Another MCP server that speaks streamable HTTP. The hub publishes the tools you enable among its own and
passes the calls on, so clients need only one connection:

```yaml
NOTES:
  type: MCP
  description: Team notes. Use it to find and edit notes.
  url: https://notes.example.internal/mcp
  headers:
    X-Api-Key: ${NOTES_API_KEY}
  tools:
    - "find_*"
    - create_note
```

```
MCP client ── notes_find_note ──► mcp-hub ── find_note ──► MCP server (NOTES)
```

| Setting | Required | Purpose |
|---|---|---|
| `url` | yes | The whole address of the server's MCP endpoint, its path included. |
| `headers` | no | The HTTP headers the hub signs in with; see [below](#signing-in-to-an-mcp-server). |
| `tools` | no | The tools to publish, none by default; see [below](#tools-of-an-mcp-server). |
| `ca-file` | no | Certificates of a private authority, as for Grafana. |
| `socket-read-timeout-seconds` | no | How long to wait for the answer to a call; 120 by default. |
| `max-response-characters` | no | Where the text of an answer is cut; 100000 by default. |

`username`, `password`, `token`, `schema`, `project`, `projects` and `read-only` do not apply to an
MCP server; the hub does not start with any of them set.

#### Signing in to an MCP server

There are two connections, and each has its own rules on who may use it:

```
MCP client (such as Claude Code)
   │  1. no sign-in; mcp-hub answers on this machine only
   ▼
mcp-hub
   │  2. mcp-hub signs in with `headers` from its configuration
   ▼
MCP server (NOTES)
```

The server sees only mcp-hub, never the client, so mcp-hub has to prove itself. It does so with `headers`,
which go with every request, the regular checks included. The client never sees them.

| What the server wants | Supported | Configuration under `headers` |
|---|---|---|
| nothing | yes | leave `headers` out |
| a key in a header of its own | yes | `X-Api-Key: ${NOTES_API_KEY}` |
| a token | yes, one that does not expire soon | `Authorization: Bearer ${NOTES_TOKEN}` |
| a name and a password (HTTP Basic) | yes | `Authorization: Basic ${NOTES_BASIC}`, the variable holding `name:password` in Base64 |
| OAuth, in a browser or with a client secret | no | |
| a client certificate (mTLS) | no | |
| the sign-in of each client, passed on | no | |

The server's documentation says which header it wants and where to get the value. A server that wants
several gets several lines:

```yaml
headers:
  X-Client-Id: ${NOTES_CLIENT_ID}
  X-Client-Secret: ${NOTES_CLIENT_SECRET}
```

- Keep the values in [`secrets.env`](#configuration), as any other credential. They never appear in the
  log, in an error or on the status page.
- The hub does not renew a token. Once it expires, replace it in `secrets.env` and restart the hub.
- Everyone who can reach the hub uses the server under the hub's sign-in, so limit what they can do
  with [`tools`](#tools-of-an-mcp-server).
- When the server refuses the sign-in, the environment is down and says `refused the hub (HTTP 401)`.
- Redirects are not followed, so the headers never reach another address.

#### Tools of an MCP server

`tools` lists what the hub publishes, by the names the server gives its tools. `*` stands for any
characters, and upper and lower case matter:

| `tools` | Published |
|---|---|
| left out, or `[]` | nothing |
| `[find_note, "create_*"]` | `find_note` and every tool starting with `create_` |
| `["*"]` | every tool, also those the server adds later |

Quote an entry that starts with `*`, which has a meaning of its own in YAML. To see what a server offers,
configure it without `tools` and open its detail on the [status page](#status-page). Then list the tools you
want and restart the hub.

- A tool is published under the environment's name in lower case, an underscore and its own name, such
  as `notes_find_note`, with its description, parameters and hints.
- An enabled tool is not published when its name is taken or invalid, or its schema is invalid. The
  environment's note says why.
- The tools are read again on every check, so the server may start after the hub, and connected clients are
  told when its tools change. A check waits at most 10 seconds.
- While the server cannot be reached, its tools stay published and a call fails with the reason.
- An answer larger than 16 MiB fails the call, a limit of the MCP library.
- The hub never repeats a call. When no answer comes in time, the error says that the change may have
  been made all the same.
- `list_environments` passes on the instructions the server gives its clients.

Resources and prompts are not passed on, and a server that runs over `stdio` cannot be used.

### Limits and pool sizing

Every value below has a built-in default. Override it for all environments under
`mcp-hub.defaults`, or for one environment next to its `url`:

```yaml
mcp-hub:
  defaults:
    default-rows: 200
  environments:
    ORACLE_SALES_DB:
      default-rows: 50
      max-rows: 500
      pool:
        maximum-size: 2
```

| Setting | Default | Purpose |
|---|---|---|
| `default-rows` | 500 | Rows a query returns unless the call asks for another number with `rows`. |
| `max-rows` | 5000 | Ceiling for `rows`; a larger request is lowered to it. |
| `query-timeout-seconds` | 60 | Cancels a statement that runs too long. |
| `max-response-characters` | 100000 | Where an answer is cut. |
| `default-text-value-characters` | 200 | Length a text value is shortened to unless the call asks for another with `textValueCharacters`. |
| `max-text-value-characters` | 4000 | Ceiling for `textValueCharacters`. |
| `default-format` | `json` | Format of a query answer unless the call asks for another with `format`; `toon` for the compact one. |
| `max-source-lines` | 1000 | Lines of stored program source per call. |
| `connect-timeout-seconds` | 10 | How long to wait for a connection. |
| `socket-read-timeout-seconds` | 120 | How long to wait for an answer from a connected server. Limits each request to Grafana, Harbor, Artifactory, Jira or an MCP server; for a database it backs up `query-timeout-seconds`. |
| `log-content` | `true` | `false` logs only the size of arguments and errors; see [Logging](#keeping-the-content-out-of-the-log). |
| `pool.maximum-size` | 5 | Connections per database. |
| `pool.minimum-idle` | 1 | Connections kept open and ready. |
| `pool.keepalive-seconds` | 120 | How often an idle connection is exercised. |
| `pool.validation-timeout-seconds` | 5 | How long a liveness check may take. |

A default above its ceiling is lowered to the ceiling, so `max-rows: 50` alone also limits `default-rows`.

A few settings apply to the whole server and sit directly under `mcp-hub`:

| Setting | Default | Purpose |
|---|---|---|
| `name` | none | Names this server in the titles of its pages, for example `Home`, so the windows of several servers can be told apart. |
| `profiles` | none | Groups of environments to select on the status page; see [tags and profiles](#tags-and-profiles). |
| `state-dir` | none, `/state` in the image | The folder that keeps the profile and the switches chosen on the status page. Without it they last until the server restarts. Write a Windows path with forward slashes. In the image, set it with the variable `MCPHUB_STATEDIR`, which wins over the file. |
| `probe.interval-seconds` | 15 | How often every environment is checked. |
| `status-page-url` | `http://localhost:8282/status` | Where a browser reaches the status page. Messages asking for an Entra sign-in name it, so set it when the port is published under another number. |
| `update-check` | `true` | Asks GitHub every 6 hours for the latest release, so the status page can announce a newer one. `false` keeps the server from contacting GitHub. |
| `additional-allowed-hosts` | none | Host names the server answers to besides `localhost`, `127.0.0.1` and `::1`, which it always answers to. Add one, for example `host.docker.internal`, only when a client reaches the server under that name. |
| `log.lines` | 50000 | Lines of the log kept in memory for the [log page](#status-page). |
| `log.environment-lines` | 5000 | Lines kept in memory for each environment's detail, apart from the whole log, so a busy environment cannot push out a quiet one's. |

## Tools

| Tool | Environments | Purpose |
|---|---|---|
| `list_environments` | all | Every environment with its type, description, state, last error and access; also pool usage, the Entra sign-in, and for an MCP server its instructions and the number of enabled tools. |
| `run_sql_query` | databases | Runs one query in a read-only transaction and returns the rows. |
| `describe_table` | databases | Columns with types as DDL writes them, nullability, keys, check constraints and indexes, for several tables at once. |
| `search_schema` | databases | Finds tables, views, columns and stored programs whose name contains a fragment. |
| `get_object_source` | databases | Source of a stored program or the defining query of a view, as one text, paged by line for long packages. |
| `get_query_plan` | databases | Execution plan. PostgreSQL and SQL Server plan the given statement without running it; Oracle returns the plan of a statement that already ran, from the cursor cache. |
| `execute_write_statement` | writable databases | Runs and commits one statement that changes data or structure. |
| `query_logs` | Grafana | Runs a LogQL query against Loki. |
| `list_log_labels` | Grafana | Log label names, or the values of one label. |
| `grafana_api_request` | Grafana | Reads any Grafana HTTP API endpoint, narrowed by an optional jq expression. |
| `grafana_api_write` | writable Grafana | Changes something through the Grafana API, for example saves a dashboard. |
| `list_harbor_artifacts` | Harbor | Versions of one image repository, newest first: tags, push and pull time, size and vulnerabilities by severity. |
| `harbor_api_request` | Harbor | Reads any Harbor API endpoint, narrowed by an optional jq expression. |
| `list_artifactory_docker_tags` | Artifactory | Tags of one Docker or OCI image, newest first: when Artifactory stored each and its digest. |
| `list_artifactory_maven_versions` | Artifactory | Versions of one Maven artifact, in all repositories or in one. |
| `artifactory_aql_search` | Artifactory | Runs an AQL query, narrowed by an optional jq expression. |
| `artifactory_api_request` | Artifactory | Reads any Artifactory REST API endpoint, narrowed by an optional jq expression. |
| `get_jira_issue` | Jira | Up to 10 issues whole: filled fields, description, links, subtasks and children, attachments, remote links, comments, worklogs and the transitions available now; the history on request. |
| `search_jira_issues` | Jira | One page of a JQL search in TOON, with about how many issues match and the token of the next page. |
| `list_jira_worklogs` | Jira | Worklogs of one issue, optionally of a period, with their total in hours. |
| `find_similar_jira_issues` | Jira | Issues alike in meaning to one issue, as Atlassian Rovo ranks them, with a score. |
| `download_jira_attachment` | Jira | Saves an attachment into the attachment folder and returns its path. |
| `jira_api_request` | Jira | Reads any Jira REST API endpoint, narrowed by an optional jq expression. |
| `create_jira_issue` | writable Jira | Creates an issue. |
| `update_jira_issue` | writable Jira | Changes fields of an issue; labels and components are added and removed one by one. |
| `transition_jira_issue` | writable Jira | Moves an issue through one of its transitions. |
| `comment_jira_issue` | writable Jira | Adds, changes or deletes a comment. |
| `link_jira_issues` | writable Jira | Links two issues or removes a link. |
| `worklog_jira_issue` | writable Jira | Logs work or deletes a worklog. |
| `upload_jira_attachment` | writable Jira | Attaches a file from the attachment folder and deletes it there. |
| `delete_jira_attachment` | writable Jira | Deletes an attachment. |
| `jira_api_write` | writable Jira | Changes anything else through the Jira REST API. |
| `<environment>_<tool>` | MCP | An enabled tool of another MCP server; see [MCP](#mcp). |

Each tool carries the MCP hints `readOnlyHint` and `destructiveHint`, so a client can ask for
confirmation before a writing tool runs.

### jq expressions

The tools that return an HTTP API's answer (`query_logs`, `grafana_api_request`,
`harbor_api_request`, `artifactory_aql_search`, `artifactory_api_request`, `jira_api_request`) take
an optional `jq` filter. The hub applies it to the JSON answer before returning it, so that only the
part needed reaches the client; the query itself, for example LogQL, still goes to the service
unchanged. Several results come back one per line, and the answer is cut at
`max-response-characters` after the filter.

The filter is the [jq 1.6](https://jqlang.org/manual/v1.6/) language run inside the hub by the
Java library [jackson-jq](https://github.com/eiiches/jackson-jq), not the `jq` program, so
installing `jq` in the container changes nothing. jackson-jq has no date functions; the hub adds
jq 1.6's:

| Function | Input → output |
|---|---|
| `todate` (also `date`) | seconds since the epoch → `"2026-11-25T08:00:00Z"` |
| `fromdate` | `"2026-11-25T08:00:00Z"` → seconds since the epoch |
| `gmtime`, `localtime` | seconds → broken down time `[year, month 0-11, day, hours, minutes, seconds, weekday 0-6, day of year 0-365]` |
| `mktime` | broken down time → seconds |
| `strftime(fmt)`, `strflocaltime(fmt)` | seconds or broken down time → text formatted with C strftime conversions: `%Y %C %y %m %d %e %H %I %M %S %p %j %a %A %b %B %u %w %V %G %s %z %Z %F %T %R %D %c %n %t %%` |
| `strptime(fmt)` | text → broken down time, with `%Y %m %d %e %H %M %S %a %A %b %B %F %T %z %Z %%` |
| `now` | the current time in seconds |

All of them work in UTC, except `localtime` and `strflocaltime`, which use the hub's own time zone:
UTC in the container. Loki answers a metric query with `[seconds, "value"]` pairs and a log query
with nanoseconds as text, so for example:

```
[.data.result[] | {labels: .metric, values: [.values[] | [(.[0] | strftime("%Y-%m-%d %H:00")), .[1]]]}]
[.data.result[].values[] | [(.[0] | tonumber / 1e9 | todate), .[1]]]
```

Not available, because jackson-jq lacks them: `$ENV` and `env`, `input` and `inputs`, `debug`
and `stderr`, `input_filename`, the streaming functions `tostream`, `fromstream` and
`truncate_stream`, `IN` and `INDEX`, `ascii`, `significand`, `gamma`, and the jq 1.7 additions such
as `abs`, `pick`, `trim`, `toarray` and `have_literal_numbers`. A missing function fails with
`Function <name>/<arity> does not exist`.

### Query answers

A query answer lists the column names once and every row as an array of values, which costs far
fewer tokens than repeating the names on every row:

```json
{
  "environment": "ORACLE_SALES_DB",
  "readOnly": true,
  "columns": ["ID", "AMOUNT", "CREATED_AT", "NOTE"],
  "rows": [["1", "12345678901234567890.123", "2026-03-15T08:00:45", null]],
  "rowCount": 1,
  "notes": []
}
```

Every value is text, so a number keeps precision a double would lose. Dates and timestamps are
ISO-8601 exactly as stored, never shifted into the server's time zone. Binary values are reported
by their size only, and `null` stays `null`. `notes` says whenever a limit cut the answer short.

`run_sql_query` takes three optional parameters that keep answers small:

- `rows` sets how many rows come back, up to `max-rows`.
- `textValueCharacters` sets the length a text value, `CLOB` included, is shortened to, up to
  `max-text-value-characters`; `0` asks for that ceiling. A shortened value ends with `…(+N)`, N
  being the characters left out, and `notes` names the columns that were shortened.
- `format: toon` returns the answer in [TOON](https://github.com/toon-format/toon), which writes
  the column names once and every row as one comma-separated line. A value that contains a
  delimiter, is empty or reads as `null`, `true` or `false` is written as a JSON string:

```
environment: ORACLE_SALES_DB
readOnly: true
rowCount: 2
notes[0]:
rows[2]{ID,AMOUNT,NOTE}:
  1,12345678901234567890.123,"Paid, late"
  2,99.5,null
```

A failed call comes back as a tool error with the service's own message, unchanged. When the environment
was already known to be down, the error adds since when and why.

## Status page

![Status page with the profile production selected: the Entra account WORK signed out and offering to sign in, then one section per kind of environment with its logo and how many are down or disabled; every environment with its tags, state, since when it holds, access and switch, and three kinds of greyed rows: disabled in the configuration, not in the profile, and switched off](docs/status-page.png)

| Address | Content |
|---|---|
| <http://127.0.0.1:8282/status> | Every environment by kind, with its state, since when it holds, access and last error, and the Entra accounts with a button to sign in or out. *Check now* checks everything, the button in a row one environment. The panel of the version announces a newer release. `/` redirects here. |
| <http://127.0.0.1:8282/status.json> | The same as JSON, for scripts and monitoring. |
| `/status/log` | The [log](#logging), newest first, with filters by text, level, environment and client. A click on a line shows it whole, *Raw* as the console writes it, and *Copy* copies the lines the filters leave. |
| `/status/environment/<name>` | One environment. *Tools* lists its tools with their descriptions and parameters, for an MCP server also which are enabled. *Log* has its lines only; `#log` at the end of the address opens it. |

![Detail of the read-only PostgreSQL environment POSTGRES_CATALOG_DB: up, its type, access, tags, since when and pool usage, then the tabs Tools and Log; among its tools the writing one is marked unavailable and run_sql_query is opened to its description and parameters](docs/environment-detail.png)

The pages update themselves, and new lines of the log appear at once. The browser tab's icon turns red
while any environment is down. The arrows in the header of a kind move it up or down, and the browser
remembers the order. The log pages keep the latest lines in memory only, as many as `log.lines`
and `log.environment-lines` say.

The pages have no authentication and show the arguments of the calls, SQL included, unless
[`log-content`](#keeping-the-content-out-of-the-log) is `false`. Do not publish the port beyond `127.0.0.1`.

The logos of Oracle, PostgreSQL, Grafana, Harbor, JFrog Artifactory and Jira come from
[Simple Icons](https://simpleicons.org) (CC0 1.0), the logo of Microsoft SQL Server from
[Devicon](https://devicon.dev) (MIT License), and the other icons from
[Tabler Icons](https://tabler.io/icons) (MIT License). The logos are trademarks of their owners and
show only which product an environment runs on. The hub's own mark and the plug of an MCP server are
drawn for this project.

### Choosing the environments

By default every environment is on. Two things on the page change that:

- **The switch in a row** turns one environment off or on.
- **The profile** leaves on only the environments with one of its tags. The menu says which tags those are and
  how many environments have them. It shows when the configuration defines a [profile](#tags-and-profiles).
  An environment switched off stays off in every profile.

  ![Menu of profiles: All with every environment, development tagged dev or test, and production tagged prod, which is selected, each with its number of environments](docs/profile-menu.png)

Both hold at once and for every client. An environment that is off:

- stays greyed in its place on the page with the reason, and `list_environments` and `status.json` leave it out;
- refuses every call, and the error tells the assistant that only you can change it;
- is not checked, and its database connections are closed once the running calls finish;
- loses its tools when it is an MCP server; the tools of other types stay, as they are shared.

*All*, *Enabled* and *Disabled* above the list only choose which environments the page shows.

The selected profile and the switches survive a restart when the server has a
[`state-dir`](#limits-and-pool-sizing). The page says so when they could not be saved.

This is not a protection: anyone who can open the page can change it. To keep an environment off for good, set
`enabled: false`.

### Refused credentials

A database account is often shared and locks itself after a few failed logins, for everyone who
uses it. The pool and the probe would otherwise try a wrong password every few seconds, so once
the database refuses the credentials of an environment signing in with a password, the server
stops signing in to it:

- Recognised refusals:

  | Database | Codes |
  |---|---|
  | Oracle | `ORA-01017` invalid username or password, `ORA-28000` account locked, `ORA-28001` password expired |
  | PostgreSQL | `28P01` invalid password |
  | SQL Server | `18456` login failed, `18486` account locked, `18487` password expired, `18488` password must be changed |

  PostgreSQL `28000` is not among them, because it also covers `pg_hba.conf` refusing the client address,
  which locks no account. The environment recovers from that on its own.
- A wrong password costs one failed login per start of the server.
- The status page shows a red banner with the environment and the reason, and a *Try once* button that
  makes exactly one login attempt. *Check now* leaves refused environments alone.
- `list_environments` and `status.json` report the refusal as `credentialRefusal`.
- After correcting `secrets.env`, restart the server. When the account was fixed in the database instead,
  press *Try once*.

A Jira environment is guarded the same way: Jira's HTTP 401, or its demand for a CAPTCHA
(`X-Seraph-LoginReason: AUTHENTICATION_DENIED`), stops every further request until *Try once*. After
a CAPTCHA, sign in to Jira in a browser once before trying again.

Entra environments are not affected: a refused token asks for a new sign-in instead.

## Logging

Every tool call leaves two lines with the same number, so calls of several sessions can be told apart:

```
#7 → run_sql_query(sql=select id, amount from orders where id = 1)
#7 ← run_sql_query ok in 42 ms, 1 row(s)
#8 → execute_write_statement(sql=update products set price = 10 where id = 3)
#8 ✗ execute_write_statement failed in 3 ms: ERROR: relation "products" does not exist
```

The answer itself is never logged, only its size or number of rows. Long arguments are shortened.

A line on the console also names the environment and the client's session, its ID shortened:

```
2026-12-07T09:12:03.418Z  INFO 1 --- [mcphub] [ORACLE_SALES_DB] [29eeddb4] [    virtual-901] ToolCallLog          : #7 → run_sql_query(…)
```

### Keeping the content out of the log

Arguments and errors may hold private data, such as the text of a message or a customer's name.
`log-content: false` logs only their size. It works for every type of environment, for one or, under
`defaults`, for all:

```yaml
mcp-hub:
  defaults:
    log-content: true       # the default
  environments:
    NOTES:
      log-content: false
```

```
#9 → notes_create_note(title=<21 characters>, text=<840 characters>)
#9 ← notes_create_note ok in 65 ms, 34 characters
#10 → run_sql_query(sql=<52 characters>, rows=<integer>)
#10 ✗ run_sql_query failed in 3 ms: IllegalStateException <118 characters>
```

- **Left out:** arguments, the text of errors, written statements, and what was changed in Grafana or Jira.
- **Still logged:** the tool, environment, client, duration and outcome, and why an environment cannot be
  reached.
- The client gets every answer and error in full.
- A call to an unknown environment, for example a mistyped one, is logged with its content only when every
  environment has `log-content: true`.

### What else is logged

- **Clients**, as they connect and once the hub knows the folder they work in. Only a client that supports
  MCP roots, such as Claude Code, tells the folder:

  ```
  MCP session 29eeddb4-4ece-4cd1-9c26-cc4fdef2897e connected: Claude Code 2.1.341 (claude-code), protocol 2025-11-25, capabilities: roots, elicitation
  MCP session 29eeddb4-4ece-4cd1-9c26-cc4fdef2897e works in D:/work/shop
  ```

- **Changes:** every committed statement, and every change made in Grafana or Jira.
- **The state of an environment**, once when it changes, not on every check.
- **Entra sign-ins and sign-outs**, with the account, user and tenant. Tokens never appear in the log.

The connection pool's repeated attempts are not logged while an environment waits for a sign-in, has its
credentials refused or cannot be reached over the network. Its other failures keep their stack trace.

The [status pages](#status-page) show the log too, the latest lines since the server started; the console
has everything.

## Running

### Docker

The [quick start](#quick-start) runs the published image with `docker run`. The configuration
directory is mounted read-only at `/config`, and the server reads `secrets.env` inside it at
every start. After changing a credential, restarting the container is enough:

```bash
docker restart mcp-hub
```

Moving to a newer release means pulling it and starting the container again:

```bash
docker pull ghcr.io/lubos-svoboda/mcp-hub
docker rm -f mcp-hub
```

Then run the `docker run` command from the quick start again. The volume `mcp-hub-state` keeps what was
[chosen on the status page](#choosing-the-environments); without it the choice is lost with the container. Name a version such as
`ghcr.io/lubos-svoboda/mcp-hub:1.3.0` instead to stay on one release.

### Docker Compose

A clone of this repository runs the same image with Docker Compose, which keeps the settings in
[`compose.yaml`](compose.yaml) and can build the image from the source:

```bash
git clone https://github.com/lubos-svoboda/mcp-hub.git && cd mcp-hub
echo "MCP_HUB_CONFIG=$HOME/.mcp-hub" > .env
docker compose up -d           # the newest release
docker compose up -d --build   # or an image built from the source
```

On Windows, create `.env` by hand and write the path with forward slashes, for example
`MCP_HUB_CONFIG=C:/Users/you/.mcp-hub`; see [`.env.example`](.env.example). Without
`MCP_HUB_VERSION` in `.env`, Compose runs the newest release, and `docker compose pull` followed
by `docker compose up -d` moves to a newer one. Set `MCP_HUB_VERSION`, for example to `1.3.0`, to
stay on one release until you change it.

Either way, the published port is bound to `127.0.0.1`, so nothing outside the machine can reach
the server, and the restart policy `unless-stopped` brings it back after a reboot, before the
first client asks for it.

A database running on the host itself is reached as `host.docker.internal`.

For Jira attachments, mount a folder of the host writable, for example
`-v C:/Users/you/jira-files:/attachments`, set `attachment-dir: /attachments` and
`client-attachment-dir` to the folder's path on the host; see [Jira](#jira). [`compose.yaml`](compose.yaml)
has the line ready to uncomment.

**On Linux** the container runs as a system user of its own, not as you, so it must be able to
read the configuration directory. If it cannot, the server refuses to start and the log says
`Config data resource 'file [/config/application.yaml]' … does not exist`, even though the file is
there. Open it up for reading:

```bash
chmod 755 ~/.mcp-hub
chmod 644 ~/.mcp-hub/application.yaml
chmod -R a+rX ~/.mcp-hub/certs    # only if you keep certificates there
```

The server reads `secrets.env` inside the container, so that user must be able to read it too.
Rather than opening the file to everyone on the machine, run the container as yourself and keep
the file readable by you only: add `--user "$(id -u):$(id -g)"` to `docker run`, or
`user: "1000:1000"` (your `id -u` and `id -g`) to the service in `compose.yaml`.

```bash
chmod 600 ~/.mcp-hub/secrets.env
```

### Without Docker

Any JDK from 17 on runs the Gradle wrapper, which fetches everything else, including a Java 25
toolchain for the build when none is installed. The server reads `secrets.env` itself, as it
does in Docker:

```bash
./gradlew bootRun --args="--spring.config.additional-location=file:$HOME/.mcp-hub/application.yaml --spring.config.import=file:$HOME/.mcp-hub/secrets.env[.properties]"
```

The server then listens on `127.0.0.1:8282`. Set [`state-dir`](#limits-and-pool-sizing) to keep what is chosen
on the status page. Certificate paths in `ca-file` are paths on your
machine in this case, not under `/config`.

`secrets.env` is read as a Java properties file, in Docker and without it alike:

- A backslash starts an escape sequence, so write a password containing a backslash with the
  backslash doubled.
- Quotes around a value become part of it; write the value bare.
- The file is read as ISO-8859-1. Write any other character as a `\u` escape, for example `\u010D`
  for `č`.

## Connecting a client

The MCP endpoint is `http://127.0.0.1:8282/mcp`, for any MCP client that speaks streamable HTTP. Claude
Code, for example, takes it from `.mcp.json`:

```json
{
  "mcpServers": {
    "mcp-hub": {
      "type": "http",
      "url": "http://127.0.0.1:8282/mcp"
    }
  }
}
```

## How it works

```
 client sessions ──HTTP──▶ /mcp ──▶ tools ──▶ read-only session ──▶ pool ──▶ Oracle / PostgreSQL / SQL Server
                                       │     └▶ write runner (writable only)
                                       ├──────▶ HTTP API of Grafana, Harbor, Artifactory or Jira
                                       └──────▶ another MCP server
                        ConnectionProbe ── checks every environment on a schedule, keeps its state
                        /status ────────── shows that state
```

The decisions behind it:

- **Streamable HTTP, not `stdio`.** `stdio` connects one client to one process and cannot be
  shared. It would also share its pipe with anything written to standard output, such as the
  startup banner.
- **Read-only is enforced by the database, not by inspecting SQL.** Every query runs in a read-only
  transaction that is always rolled back. Looking for forbidden keywords would miss a write inside a
  PL/SQL block or a called procedure; the transaction does not. An account allowed only to `SELECT` adds
  a second, independent layer. SQL Server has no such transaction; see [MSSQL](#mssql).
- **Writing is a separate tool, not a mode.** A caller cannot slide into writing by accident; it
  has to reach for a differently named tool, and only a writable environment accepts it. An
  environment being writable does not weaken any other.
- **State is remembered, errors are passed on verbatim.** The reason an environment is down is
  stored, so a question asked minutes later still gets it. Driver messages such as `ORA-12541`
  are forwarded unchanged rather than translated.
- **Connecting never gives up.** Pools are created without waiting for the database, the probe
  reconnects in the background, and idle connections are validated with a timeout of their own so
  that a dead connection cannot block the pool.
- **Credentials never leave the configuration.** They are not part of the URL, not part of the
  resolved settings the tools see, and not part of any message or log line.
- **Entra tokens stay in memory.** The refresh token is a lasting key to the database, so it is
  never written to disk; signing in again after a restart is the price.
- **No schema cache.** A filtered data dictionary query answers in a fraction of a second even
  over hundreds of thousands of columns, so there is nothing a cache would save and nothing to
  go stale.

## Development

```bash
./gradlew test             # unit tests, seconds
./gradlew integrationTest  # real Oracle, PostgreSQL, SQL Server, Grafana and Loki in Docker, a few minutes
```

The integration tests cover what unit tests cannot: that the database itself refuses a write, that values
keep their type and precision, that Czech diacritics survive both ways, that an environment recovers
after its database goes away and comes back, and that logs are read from Loki through Grafana.

### Continuous integration

| Event | What runs |
|---|---|
| Push to `main` | Unit tests. |
| Pull request to `main` | Unit tests, integration tests and a build of the Docker image. |
| Tag `v*` | Every test, then the release described below. |

The integration tests take minutes because of the Oracle container, which is why a push to
`main` does not wait for them.

### Versions and releases

The version comes from git tags, so no file holds it:

| Build | Version |
|---|---|
| On a tagged commit, for example `v0.1.0` | `0.1.0` |
| Three commits after that tag | `0.1.0-3-gd2fd529`, with `-dirty` when there are uncommitted changes |
| Without git, for example `docker compose up --build` | `0.0.0-dev` |

The server reports it to every client when a session starts.

To release, move the entries under `[Unreleased]` in [`CHANGELOG.md`](CHANGELOG.md) into a section
for the new version, commit it, then tag the commit and push the tag. A tag without its section
in the changelog is refused before anything is published:

```bash
git tag v0.2.0
git push origin v0.2.0
```

The [release workflow](.github/workflows/release.yml) then runs every test and publishes the
image for `linux/amd64` and `linux/arm64` to `ghcr.io/lubos-svoboda/mcp-hub` as `0.2.0`, `0.2`
and `latest`. It then creates a GitHub Release from the version's section of [`CHANGELOG.md`](CHANGELOG.md).

## Limitations

- **Meant for localhost.** There is no authentication; keep the port bound to the loopback
  interface. A web page open in your browser could still reach a server on localhost, directly or
  through DNS rebinding, so every request addressed to another host name than the local ones and
  `additional-allowed-hosts`, or sent from a foreign web page (its `Origin` header), is refused.
  The one exception is Entra posting its sign-in answer to the root; when the browser withholds
  the origin of that page, the answer must carry the state of a sign-in the server started.
- **Character sets are covered by a dependency, not a test.** The test database runs on
  `AL32UTF8`, which the thin driver handles on its own, so no test can fail the way a database on
  a regional character set would. The `orai18n` dependency covers that case; without it such a
  database refuses every connection with `ORA-17056`.
- **The sign-in to Entra ID itself is not tested automatically.** No test can sign in to a real
  directory, so the tests put a stand-in in place of Entra and let the database accept its token
  as a password. Everything around the sign-in is covered that way: renewing, refusing, signing
  out and tagging connections. The conversation with Entra and your organisation's Conditional
  Access policies are verified by hand only.
- **Entra sign-in is for Azure Database for PostgreSQL and Azure SQL Database only.** Tokens are
  requested for the resources those two accept; Oracle and Grafana do not accept them. The token
  for Azure SQL and its use by the SQL Server driver are tested against a stand-in only, as no test
  can reach a real Azure SQL Database.
- **SQL Server reads under a rollback, not a read-only transaction.** See [MSSQL](#mssql); the
  account an `MSSQL` environment signs in with must be one that may only read.
- **Jira is tested against a stand-in.** Jira Cloud cannot run in a test, so a local server answers
  in its place with answers taken from a real site and anonymised. That the real API reads and
  writes the same way was verified by hand.
- **The hub cannot tell what a tool of another MCP server changes.** The status page and the client show
  the server's own word on it, `readOnlyHint`; what may run is up to the `tools` you enable.
- **A running statement cannot be cancelled** from the client. It ends at the query timeout,
  because the MCP Java SDK the server is built on does not handle the protocol's cancellation
  notification yet.

## License

[Apache License 2.0](LICENSE)
