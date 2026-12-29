# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.3.1] - 2026-12-29

### Fixed

- A failing renewal of an Entra access token is logged once and once more when it works again, instead of for every
  waiting connection, which wrote over a hundred lines within seconds of a lost network.

## [1.3.0] - 2026-12-27

An existing configuration works without a change, and every environment stays on.

### Added

- **`name`** names the hub in the titles of its pages, so the windows of several hubs can be told apart.
- **Switches on the status page** turn an environment off for every client. It is then not checked, its
  connections are closed and calls on it are refused with the reason. It stays greyed in its place, and
  *All*, *Enabled* and *Disabled* choose which environments the page shows.
- **Profiles.** `tags` group environments and `profiles` name the groups. The profile selected on the status page
  leaves on only the environments with one of its tags.
- **`enabled: false`** keeps an environment in the configuration without using it. Its variables need not be
  defined.
- **`state-dir`** keeps the selected profile and the switches across restarts. The image uses `/state`, and
  `compose.yaml` mounts a volume there. With `docker run`, add `-v mcp-hub-state:/state`, otherwise the choice is
  lost when the container is replaced.
- `list_environments` and `status.json` give the tags of each environment.

### Changed

- A database is first connected to by the first check instead of when its pool is created.
- An answer of an MCP server larger than 16 MiB fails the call, a limit of the new version of the MCP library.
- Upgraded to Spring Boot 4.2.1, Spring AI 2.1.1 with the MCP Java SDK 2.2.1, and Kotlin 2.4.21.

### Fixed

- Large answers of other MCP servers, such as pictures, are passed on in a fraction of a second. An answer of
  7 MB used to take seconds and one of 16 MB half a minute.
- The checkbox of *Raw* on the log page is visible again.
- The status page no longer jumps to its top after a click on one of its buttons.
- Clients are told once that the tools changed instead of once for every tool, which could also fill the log with
  errors about a client that was not listening.

## [1.2.0] - 2026-12-23

### Added

- **Other MCP servers as environments** of type `MCP`. The hub publishes their tools among its own, for
  example as `notes_find_note`, and passes the calls on.
  - `tools` lists the tools to publish, by name or with `*`. Without it none is published.
  - `headers` holds the headers the hub signs in with, such as an API key.
  - The status page shows which tools of the server are enabled.
- **`log-content: false`** logs only the size of arguments, errors and written statements. It can be set for one
  environment or, under `defaults`, for all.
- **Order of the kinds on the status page.** Arrows in the header of a kind move it up or down. The browser
  remembers the order.

### Changed

- The server does not start when its configuration refers to an undefined variable, and names the variable.
  Until now the reference itself was used, for example as the password.
- Tool calls are logged by `ToolCallLog` instead of `ToolCallAspect`.

## [1.1.2] - 2026-12-11

### Added

- The log says who sent a tool call. Every MCP client is logged as it connects, with its name,
  version, protocol and capabilities and the whole ID of its session, and with the folder it works
  in once the hub knows it, from the roots it asks the client for once per session. Every line of a
  tool call carries the session in the MDC, which the console shows shortened after the
  environment, `[ORACLE_SALES_DB] [29eeddb4]`, and the folder, which only the log page shows. There
  a *Client* column names both, a *Client* filter ticks sessions, and pointing at a line shows the
  client too. A client without roots, or one that answers late or not at all, only leaves the folder
  out. Tools keep their parameters.

### Changed

- The log page takes the whole width of the window.

## [1.1.1] - 2026-12-10

### Changed

- The log page and an environment's *Log* tab show a new line as soon as it is logged instead of
  on their next update: the hub streams the lines as server-sent events at `/status/log/stream`. A
  browser that loses the stream connects again within a second and gets the lines it missed.
- The log is a list of one row per line, which draws only the rows in view. A click on a line shows
  it whole below the list, its stack trace included, instead of a stack trace folded in the row; *Raw*
  shows the rows as the console writes them, and the new *Copy* copies the lines the filters leave.
- A line of the log shows its time to the millisecond, without the date, and every other row is a shade
  darker; a warning or an error shows in its colour. Pointing at a line shows it whole in a window with
  its class and full date, so the *Class* column is gone. Scrolled away from the newest line, a button
  says how many new ones came and goes back to them.
- A tool call in the log shows its number, the tool, its arguments by name and how long it took,
  coloured once it takes a second or ten. SQL and the answer of a failed call stand apart in a box, SQL
  with its keywords, quoted text and numbers marked, and the window over a line lays SQL out clause by
  clause. A probe shows the state as a badge, and a write is marked as one. They are logged with
  key-value pairs for it, which the console does not show; other lines get quoted text, error codes,
  paths and numbers with a unit marked.
- The console line of a tool call names each argument, `#7 → run_sql_query(sql=select 1, rows=10)`,
  and leaves out the environment, which the line is tagged with already.
- A copy button shows a tick for a moment, *Copy* on the log also how many lines it copied, or says
  that the browser refused. A click on a line of the log brings its detail below the list into view, and
  every button gives way under the pointer.
- Links to other sites, the release notes and GitHub in the version panel, open in a new tab and
  carry an icon that says so.
- Pages and JSON answers go compressed to a client that accepts it (`server.compression`).

### Fixed

- A full log no longer slows its pages down. With 50000 lines, the browser took about half a second
  to lay the table out again after every new line, during which the page did not respond.

## [1.1.0] - 2026-12-10

### Added

- The log on the status pages: the *Log* button in the header opens the latest lines of the whole
  log, filtered by text and by any levels and environments ticked, and an environment's detail
  shows its own lines with a text filter on a *Log* tab next to its *Tools*. A click on *Time* turns
  the order, a stack trace stays folded under its message, warnings and errors are coloured, and
  both lists update themselves; the log page fetches only the lines that are new. A *Raw* switch
  shows the lines as the console writes them. Only lines since the last start are kept, 50000 in all
  and 5000 per environment by default; `mcp-hub.log.lines` and `mcp-hub.log.environment-lines`
  change that.

### Changed

- The probe's log lines carry the environment's tag, like those of a tool call, and leave its name
  out of the text: `Reachable`, `Unreachable: …`, `Waits: …` and `Connecting`.

## [1.0.0] - 2026-12-07

### Changed

- The status page groups the environments into a folding section per kind, databases first, each
  with the product's logo and how many of its environments are down. A filter searches names and
  descriptions, two buttons fold or unfold every section at once, a column header sorts a section,
  and the browser remembers the filter, the sort and the folded sections. A whole row opens the
  environment's detail.
- The status page and the detail of an environment update themselves in place instead of
  reloading, so a typed filter or a folded section stays as it is; without JavaScript they still
  reload. The browser tab's icon is the hub's mark, red while an environment is down, yellow while one is
  connecting and green otherwise.
- The header of the status page has the hub's own mark, and the time of the last check moved next
  to *Check now*. The version opens a panel with when it was released or built, since when the
  hub runs, the configuration file it was started with and the state of the release check; a newer
  release turns the version into its announcement instead of a banner.
- While the hub does not answer, the pages say since when and dim what they show, instead of a
  second line next to a time that no longer moves.
- An Entra account waiting for its sign-in no longer has a banner of its own above its card: the
  card takes the colour of its state, says how many environments cannot connect until the sign-in
  and offers it.
- The detail of an environment shows its state, pool usage, Entra account and last error, checks
  it with *Check now* and stays on the detail, and filters its tools.
- A log line names its logger by the class alone instead of its whole package, and a line logged
  during a tool call carries the environment the tool works on, as `[ORACLE_SALES_DB]` after
  `[mcphub]`.

## [0.9.0] - 2026-12-02

### Added

- Microsoft SQL Server and Azure SQL Database as the environment type `MSSQL`, with every database
  tool: queries, table descriptions, schema search, the source of procedures, functions, triggers
  and views, and SQL Server's estimated plan. SQL Server has no read-only transaction, so a query
  runs in a transaction that is always rolled back; values drawn from a sequence or an `IDENTITY`
  column and effects outside the database are not undone, and the README says to give such an
  environment a login that may only read.
- Azure SQL Database signs in with Microsoft Entra ID too: the token for it follows from the same
  sign-in on the status page.

### Changed

- The status page shows the Entra accounts above the environments, because an account waiting for
  its sign-in is why its databases are down.
- `execute_write_statement` reports the rows of every statement of a batch, not of the first
  alone, and refuses a batch in which a later statement returns rows, as it already refused a
  first one.
- The `jq` filter of the tools that return an API's answer knows jq 1.6's date functions, which the
  jackson-jq library it runs on leaves out: `todate`, `date`, `fromdate`, `gmtime`, `localtime`,
  `mktime`, `strftime`, `strflocaltime` and `strptime`. Without them a filter such as
  `.[0] | todate` on a Loki answer failed with `Function todate/0 does not exist`.
- The `jq` parameter and the README say what the filter is, where it runs, which functions it has
  and which it lacks.

## [0.8.1] - 2026-12-01

### Added

- The name of each environment on the status page opens its detail: type, description, access and
  every tool a client can use on it, with its mode, description and parameters as the client is
  offered them. Writing tools on a read-only environment are marked unavailable.

## [0.8.0] - 2026-12-01

### Added

- Jira Cloud as a sixth kind of environment, signed in with an e-mail address and an API token
  and spoken to through REST API version 2, whose text is wiki markup rather than Atlassian
  Document Format.
- Reading: `get_jira_issue` reads up to 10 issues whole in one call, with custom fields under
  their names, links, children, attachments, remote links, comments, worklogs and the transitions
  available now, and leaves out empty fields, so an issue costs several times fewer tokens than
  the raw API answer. `search_jira_issues` runs JQL, answers in TOON and says about how many issues
  match. `find_similar_jira_issues` finds issues alike in meaning through Atlassian Rovo.
  `list_jira_worklogs`, `download_jira_attachment` and `jira_api_request` read the rest.
- Writing, on a writable environment and for the issues of its `projects` only:
  `create_jira_issue`, `update_jira_issue` (labels and components added and removed one by one),
  `transition_jira_issue`, `comment_jira_issue`, `link_jira_issues`, `worklog_jira_issue`,
  `upload_jira_attachment`, `delete_jira_attachment`, and `jira_api_write` for anything else
  whose issues the request tells.
- A refused API token or Jira's demand for a CAPTCHA stops the hub from signing in until *Try once*
  on the status page, as for a database; a rate limit is waited out once for a read, never for a
  change.
- `mcp-hub.jira.attachment-dir` names the folder Jira attachments pass through, with
  `client-attachment-dir` for the path clients see; downloads are deleted after
  `download-retention-hours`, uploaded files once Jira holds them.

## [0.7.0] - 2026-11-23

### Added

- JFrog Artifactory as a fifth kind of environment, signed in with an access token, with
  `list_artifactory_docker_tags`, `list_artifactory_maven_versions`, `artifactory_aql_search` and
  `artifactory_api_request`.

## [0.6.0] - 2026-10-21

### Added

- `default-format` makes `toon` the format of query answers for all environments or for one; a
  call's `format` still decides for itself.

## [0.5.1] - 2026-10-21

### Changed

- The status page shows the version at the right of its header with the date and time of the
  release, or of a local build, instead of how long ago it was built.

## [0.5.0] - 2026-10-21

### Added

- `run_sql_query` takes `rows` and `textValueCharacters`, which raise or lower the row limit and
  the length text values are shortened to, up to the environment's ceilings.
- `run_sql_query` with `format: toon` returns the answer in TOON, a more compact text format.
- The status page shows the running version, linked to its release on GitHub, and when it was
  built, and announces a newer release with a link to its notes. `update-check: false` turns the
  check off.

### Changed

- `max-rows` is now the ceiling a call may ask for, 5000 by default; the new `default-rows`, 500 by
  default, is what a query returns without asking. A default above the ceiling is lowered to it,
  so an existing `max-rows` keeps limiting every query as before.
- Text values are shortened to 200 characters by default instead of 4000 (`default-text-value-characters`),
  end with `…(+N)` giving the characters left out, and `notes` names the columns that were shortened.

## [0.4.1] - 2026-10-08

### Changed

- While the network does not reach a database, for example with the VPN disconnected, the
  connection pool no longer logs a warning with a stack trace at every retry. The environment going
  down is still logged once, with the reason.
- A tool call's arguments are logged up to 2000 characters each instead of 160, so most queries
  appear in the log whole.

## [0.4.0] - 2026-09-29

### Added

- Harbor registries as a fourth kind of environment, signed in with a robot account.
  `list_harbor_artifacts` lists the versions of an image with their tags, push and pull times, size
  and vulnerabilities by severity, and `harbor_api_request` reads any endpoint of the Harbor API.
- Once a database refuses the credentials of an environment signing in with a password, the server
  stops signing in to it, so that repeated attempts cannot lock a shared account. The status page
  shows a banner with a *Try once* button, and `list_environments` reports the refusal as
  `credentialRefusal`.

### Changed

- The server reads `secrets.env` itself at every start, so restarting the container is enough after
  changing a credential. `compose.yaml` no longer passes it with `env_file`, and `docker run` no
  longer needs `--env-file`. The file is read as a Java properties file: quotes around a value
  become part of it, and a backslash starts an escape sequence. On Linux, run the container as
  yourself to keep the file readable by you only.
- A PostgreSQL `boolean` comes back as `true` or `false` instead of `t` or `f`.
- A date-time at a full minute keeps its seconds, for example `2026-03-15T00:00:00` instead of
  `2026-03-15T00:00`.
- An Oracle `TIMESTAMP WITH TIME ZONE` comes back in ISO-8601 with its offset, a `TIMESTAMP WITH
  LOCAL TIME ZONE` in UTC, and an interval the way Oracle writes it, for example
  `+01 02:03:04.500000`.
- An environment waiting for its Entra sign-in is logged once at `INFO`, and the connection pool no
  longer repeats a stack trace while it waits.

### Fixed

- A PostgreSQL `numeric` holding `NaN` or `Infinity` failed the whole query.
- A PostgreSQL `infinity` date or timestamp came back as the largest date Java can hold; it now
  reads `infinity` or `-infinity`.
- An Oracle `BOOLEAN` that is null came back as `false`.
- An Oracle `XMLTYPE` value failed the query, as the driver lacked Oracle's XML libraries.

## [0.3.2] - 2026-09-25

### Added

- An environment that is up but lacks something the tools need carries a note, shown on the status
  page and reported by `list_environments`; a Grafana instance whose token sees no Loki datasource
  gets one.

### Fixed

- A Grafana instance whose token was deleted or had expired showed as up, because the probe asked
  the health endpoint, which needs no token. The probe now uses the token and reports such an
  instance as down.

## [0.3.1] - 2026-09-25

### Fixed

- Queries returning a PostgreSQL `timestamptz` column, such as `now()`, failed; the value now comes
  back with its offset, for example `2026-09-25T07:55:07Z`.

## [0.3.0] - 2026-09-24

### Added

- `pgpass-file` on an Entra account writes its current token into a PostgreSQL password file, so
  that psql, an IDE or another client reaches the same databases without a sign-in of its own.
- The status page shows for each Entra account where it writes its token, when it last did and why
  it could not.

### Fixed

- Building from a checkout on a machine without the git command failed; the version is then
  0.0.0-dev, as for a build without git history.

## [0.2.0] - 2026-09-24

### Added

- Microsoft Entra ID sign-in for Azure Database for PostgreSQL: `authentication: ENTRA`,
  `mcp-hub.entra-accounts`, sign-in on the status page, automatic token renewal, connections tagged
  with the signed-in user, `expected-user`.
- Status page: Entra accounts with sign-in and sign-out, a banner for accounts waiting for their
  sign-in, *Check now* and *Check* per environment, a spinner while checking, relative local times.
- `list_environments` reports the sign-in state of Entra environments; `mcp-hub.status-page-url`.
- Requests addressed to a foreign host name or sent from a foreign web page are refused;
  `mcp-hub.additional-allowed-hosts`.
- A GitHub Release for every version tag.

### Fixed

- Queries returning a PostgreSQL `date` column failed.

## [0.1.1] - 2026-09-24

### Changed

- The image listens on every interface and reads `/config/application.yaml` on its own, so the
  quick start is a single `docker run` without a clone or a Compose file.

## [0.1.0] - 2026-09-24

### Added

- First release: one MCP server for Oracle, PostgreSQL and Grafana environments, with read-only
  queries, schema tools including views, execution plans, Grafana and Loki tools, a status page
  and parallel connection probes.
- Versions come from git tags; images for `linux/amd64` and `linux/arm64` are published to
  `ghcr.io/lubos-svoboda/mcp-hub`.

[Unreleased]: https://github.com/lubos-svoboda/mcp-hub/compare/v1.3.1...HEAD
[1.3.1]: https://github.com/lubos-svoboda/mcp-hub/compare/v1.3.0...v1.3.1
[1.3.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v1.2.0...v1.3.0
[1.2.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v1.1.2...v1.2.0
[1.1.2]: https://github.com/lubos-svoboda/mcp-hub/compare/v1.1.1...v1.1.2
[1.1.1]: https://github.com/lubos-svoboda/mcp-hub/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.9.0...v1.0.0
[0.9.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.8.1...v0.9.0
[0.8.1]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.8.0...v0.8.1
[0.8.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.7.0...v0.8.0
[0.7.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.6.0...v0.7.0
[0.6.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.5.1...v0.6.0
[0.5.1]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.5.0...v0.5.1
[0.5.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.4.1...v0.5.0
[0.4.1]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.4.0...v0.4.1
[0.4.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.3.2...v0.4.0
[0.3.2]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.3.1...v0.3.2
[0.3.1]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.3.0...v0.3.1
[0.3.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.1.1...v0.2.0
[0.1.1]: https://github.com/lubos-svoboda/mcp-hub/compare/v0.1.0...v0.1.1
[0.1.0]: https://github.com/lubos-svoboda/mcp-hub/releases/tag/v0.1.0
