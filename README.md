# Methodologist — Backend Service

![Java](https://img.shields.io/badge/Java-21-blue.svg)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.x-brightgreen.svg)
![Maven](https://img.shields.io/badge/Maven-Build-blue)
![Status](https://img.shields.io/badge/Status-Active-success.svg)
![Keycloak](https://img.shields.io/badge/Auth-Keycloak-orange.svg)
![Docker](https://img.shields.io/badge/Supports-Docker-blue.svg)
![Tests](https://img.shields.io/badge/Tests-JUnit5%20%7C%20Mockito-yellow.svg)

A Spring Boot backend that validates EMF metamodels, manages VSUM structures, and integrates with Keycloak for
authentication and authorization.

This README describes how to build, configure, and run the application locally, with the shared Keycloak of
[VitruvAuthService](https://github.com/vitruv-tools/VitruvAuthService).

---

## Table of contents

- About
- Requirements
- Build
- Run (development)
- Configuration
    - Collaboration server notifications
    - Version history
- Health checks
- Keycloak setup (REQUIRED)
- Testing
- Troubleshooting
- Useful Docker commands

---

## About

Methodologist provides REST APIs for metamodel validation and VSUM management. It relies on Keycloak for authentication
and role-based access control.

---

## Requirements

- Java 21
- Maven (recommended to use the included Maven Wrapper `./mvnw`)
- Docker & Docker Compose (for Keycloak and integration testing)
- Git (for cloning the repository)

---

## Build

From the project root, build the project using the Maven Wrapper or your system Maven:

```bash
# Recommended (uses project Maven wrapper)
./mvnw clean package -DskipTests

# Or with system Maven
mvn clean package -DskipTests
```

Run tests:

```bash
./mvnw test
```

The runnable JAR will be created under `target/` (for example: `target/methodologist.jar`).

---

## Run (development)

Run the packaged JAR with a custom configuration directory:

```bash
java -jar target/methodologist.jar --spring.config.location=file:/absolute/path/to/config/
```

The directory provided to `spring.config.location` must contain `application.properties` or `application.yml`. Use
`application-dev.properties` in the repository as a reference.

---

## Configuration

Important configuration areas:

- `server.port` — HTTP port used by the application
- Keycloak settings — issuer URI, client id, client secret
- Datasource — JDBC URL, username, password (H2 can be used for local testing)

See `src/main/resources/application-dev.properties` for example values used during development.

### Collaboration server notifications

After a user changes a project through a user endpoint (sync changes, meta model rename or Ecore save, history
revert), the backend asks the collaboration server to reload the project, so its next writeback does not undo the
change. The request is `POST {collaboration.url}/internal/projects/{id}/reload`, sent in the background after the
change is committed, authenticated with a token of the backend's own Keycloak service account. Changes the
collaboration server writes back through the internal endpoints send no notification.

After the owner moves a project to the trash or deletes it permanently, the backend sends
`POST {collaboration.url}/internal/projects/{id}/close` the same way. The collaboration server then drops the
project's shared document without writing it back and disconnects the users who still have it open, instead of
letting them keep editing a project whose writebacks fail with `404`. Projects deleted by the 30-day trash cleanup
send no notification; they were closed when they were moved to the trash. The collaboration server drops a project's
document only after the backend's internal details endpoint answers `404` for it, so a close that arrives late, e.g.
after the project was restored, does no harm.

Before a publish takes its snapshot, the backend sends `POST {collaboration.url}/internal/projects/{id}/flush` the
same way, after checking that the caller may publish, and waits for the answer. The collaboration server writes the
project's latest changes back right away instead of seconds later, so the published version includes the last edits
made on the canvas. If they cannot be written back, it answers `409` with the reason, and the publish is rejected
with `422` and the message "The latest changes could not be saved: ‹reason›" (not `409`, which clients read as "a
publish is already running"). Other failures are retried like the notifications. **Deploy the collaboration server
first:** an older one answers `404`, and every publish fails until it is updated.

After the owner removes a member or viewer from a project, the backend sends
`POST {collaboration.url}/internal/projects/{id}/check-access` the same way. After a user removes their own account,
it sends `POST {collaboration.url}/internal/users/{id}/check-access` with the backend's user ID, one notification
however many projects the user is in. Neither has a body. Without them, a removed user would keep editing through a
connection opened before the removal, because the collaboration server checks the role only when a user connects.

- **Checked against the current state.** A check-access notification only means "check again now". The collaboration
  server asks the backend for the project's members with `GET /api/internal/v1/vsums/{id}/members` and closes the
  connections of users who are no longer members (close code `4403`) and of users who could edit and may now only
  view (`4412`). Because it decides from the backend's current state, late, repeated or reordered notifications do no
  harm, e.g. for a member who was added again in the meantime.
- **Members endpoint.** `GET /api/internal/v1/vsums/{id}/members` may only be called by the collaboration server's
  service account (realm role `collaboration-service`). It answers
  `{"data":[{"userId":7,"role":"OWNER"},{"userId":9,"role":"MEMBER"},{"userId":12,"role":"VIEWER"}],"message":null}`
  with the active users of an active project (users who removed their account are left out), and `404` if the
  project is missing or in the trash. Every user is listed once: a user with several memberships in the project gets
  the most privileged of their roles (`OWNER`, then `MEMBER`, then `VIEWER`), the same role the details endpoint
  returns to them.
- **User ID in the details.** `GET /api/v1/vsums/{id}/details` also returns the caller's user ID as `data.userId`,
  next to `data.role`. The collaboration server reads both when a user connects and identifies the connection's user
  by the ID. Both are `null` in the internal details endpoint's answer.
- **Deploy the backend first.** A collaboration server that handles check-access notifications refuses connections
  when the details have no `data.userId`. An older collaboration server answers check-access notifications with
  `404`, which is logged and not retried.
- **New ways to lose access.** Today a user loses access to a project only when the owner removes them, when they
  remove their account, or when the project is removed (see the close notification above). Any future code path that
  takes access or write access away, e.g. leaving a project, changing a role or transferring the ownership, must
  publish a `VsumAccessChangedEvent`; one that removes users must publish a `UserRemovedEvent`. Granting access needs
  no notification.

When a publish starts (its snapshot is taken) or ends (its build succeeded and the version got its number, or the
build failed, was abandoned for a new publish or was interrupted by a restart), the backend sends
`POST {collaboration.url}/internal/projects/{id}/publish-status` the same way, without a body. The collaboration server
then reads the project's publish status and shares it with everyone who has the project open, so they see that a
publish is running and get the new version without reloading.

- **Publish status endpoint.** `GET /api/internal/v1/vsums/{id}/publish-status` may only be called by the
  collaboration server's service account. It answers
  `{"data":{"running":true,"startedBy":"Jane Doe","latestVersion":3},"message":null}`: whether a publish is running
  (from its snapshot until its build has finished), the first and last name of the user who started it (`null` if
  none runs), and the number of the newest version (`null` if nothing has been published yet). It answers `404` if
  the project is missing or in the trash.
- **Checked against the current state.** Like a check-access notification, a publish-status notification only means
  "read the status again now", so late or repeated notifications do no harm. A publish that replaces an abandoned
  one sends two.
- **Older collaboration servers** answer the notification with `404`, which is logged and not retried; publishing
  works as before.

| Property                         | Meaning                                                                    |
|----------------------------------|----------------------------------------------------------------------------|
| `collaboration.url`              | Base URL of the collaboration server. Empty or unset disables the feature. |
| `keycloak.backend.client-id`     | Keycloak client of the backend's service account (`methodologist-backend`). |
| `keycloak.backend.client-secret` | Secret of that client.                                                     |
| `collaboration.reload.max-retries` | How often a failed notification is sent again (default `5`; `0` sends it once). |
| `collaboration.reload.first-retry-delay` | Delay before the first retry (default `1s`); it doubles with every failure, up to 10 s. |

- **Disabled by default.** Without `collaboration.url`, or without the client ID or secret, no notification is sent
  and the backend works as before; the reason is logged once at startup.
- **Retried.** A notification the collaboration server couldn't take (not reachable, no answer within 3 s, `5xx` or
  `429`) is sent again with a growing delay, so the collaboration server's next writeback doesn't undo the change and
  a removed project doesn't stay open. If the collaboration server rejects the token (`401`), a new token is fetched
  and the notification is sent once more. Other answers (e.g. `400`) are not retried. Reload, close, check-access and
  publish-status notifications share one thread, its queue and the retry settings, so they are sent in the order of
  the commits;
  retries run on that thread, so later notifications wait for them.
- **Best effort.** A notification that still fails, or a failing Keycloak, is only logged; the user's request still
  succeeds. If a check-access notification is lost this way, a removed user keeps an open connection until it
  reconnects.
- **Keycloak.** The realm of VitruvAuthService (`realm/methodologist.json`) contains the confidential client
  `methodologist-backend` (client credentials grant) and the realm role `methodologist-backend` assigned to its service
  account, so a fresh local Keycloak needs no manual setup. The collaboration server requires that role on its internal endpoints.
- **Same Keycloak URL.** The collaboration server checks the token's issuer, which is the URL the backend requested
  the token from. Its `KEYCLOAK_URL` must therefore equal the backend's `third_api.keycloak.base_url`; otherwise
  every notification is rejected with `401` (logged as a warning by the backend).
- **Secrets.** The secret in VitruvAuthService's `.env.example` and in `application-dev.properties` is for local
  development only.
  Outside development, regenerate the client secret in Keycloak (client `methodologist-backend` → *Credentials*) and
  pass it through external configuration or an environment variable; never commit it.

### Version history

Before a user changes a project through `PUT /api/v1/vsums/{id}/sync-changes` or renames one of its meta models, and
before a revert, the backend stores the project's current state as a version history entry, so users can go back to
it. Writebacks of the collaboration server (`PUT /api/internal/v1/vsums/{id}/sync-changes`) come every few seconds
while users edit, so a writeback that changes the project stores an entry unless the project's latest entry is also
from a writeback and younger than `vsum.history.collaboration-interval`:

- While users edit a project together, its writeback entries are at least that interval apart. The changes between
  two of them are recorded only together, also when users paused in between: a writeback within the interval after
  the latest writeback entry stores none, even when it starts a new editing session.
- An entry stored before a user's change or a revert holds the state before it; the next writeback that changes the
  project stores the state right after it.
- Writeback entries have the project's owner as their creator, since their changes can't be attributed to one user.
- Entries hold the project's meta models (model library ID and name), relations and views, but neither the layout
  (the positions on the canvas) nor the project's own Ecore changes. A revert keeps both, saving an Ecore stores no
  entry, and neither does a change, from a user or a writeback, that only moves elements.
- Like all entries, writeback entries are deleted oldest first once a project reaches the history limit.

| Property                              | Meaning                                                                                                   |
|---------------------------------------|-----------------------------------------------------------------------------------------------------------|
| `vsum.history.limit`                  | When a project has more entries than this, its oldest entry is deleted before a new one is stored. A revert never deletes the entry it reverts to. |
| `vsum.history.collaboration-interval` | Minimum age of a writeback entry before the next writeback stores a new one (default `5m`).              |

---

## API documentation (Swagger UI)

After the application is running, the Swagger/OpenAPI UI is available at:

- `http://localhost:9811/swagger-ui/index.html`
- (alternative) `http://localhost:9811/swagger-ui.html`

If your application runs on a different port, replace `9811` with the configured `server.port`.

---

## Health checks

The backend exposes Spring Boot Actuator health and info endpoints:

| Endpoint | Token | What it reports |
|---|---|---|
| `GET /actuator/health/liveness` | no | Whether the JVM is alive. Used by the Docker `HEALTHCHECK`. |
| `GET /actuator/health/readiness` | no | Whether the backend can serve requests: PostgreSQL, Keycloak and the setup-service must all be reachable. `503` otherwise. |
| `GET /actuator/health` | no | Overall status. With a token, also each component (`db`, `keycloak`, `setupService`, ...). |
| `GET /actuator/info` | yes | Version, build time and the git commit the running instance was built from. |

No other actuator endpoint is exposed. Keycloak and setup-service probes time out after
`health.upstream.timeout` (default `3s`).

```bash
curl http://localhost:9811/actuator/health/readiness
```

The Docker Compose services have health checks too, so you can wait for the database before starting the backend
(Keycloak runs from VitruvAuthService, see [Keycloak setup](#keycloak-setup-required)):

```bash
docker compose up -d --wait methodologist-postgresdb
```

---

## Architecture (ASCII)

A minimal overview of the main components:

```
  +--------+        +------------+        +------------+
  | Client | <--->  | API (REST) | <--->  | Keycloak   |
  | (UI)   |        | Spring     |        | (AuthN/Z)  |
  +--------+        | Boot App   |        +------------+
                   /| Services   |\
                  / | Repositories| \
                 v  +------------+  v
              +--------+        +--------+
              | DB     |        | File   |
              |(Postgres/H2)|   |Storage |
              +--------+        +--------+
```

- The Spring Boot application exposes REST endpoints used by the frontend.
- Keycloak provides JWTs for authentication; the app validates tokens and enforces roles.
- Persistent storage (Postgres in production, H2 for local tests) stores VSUMs, metamodels, and history.
- File storage entries point to uploaded files stored in the database (file table) or external storage.

---

## Directory structure (top-level)

A simplified view of the repository layout (important folders only):

```
/ (repo root)
├─ src/
│  ├─ main/
│  │  ├─ java/            # application sources
│  │  └─ resources/       # application properties, static resources
│  └─ test/               # unit and integration tests
├─ app/                   # module (if present in your clone)
├─ builder/               # build tooling (if present)
├─ pom.xml                # Maven parent POM
└─ README.md
```

Adjust the structure above to match any additional modules in your clone.

---

## Keycloak setup (REQUIRED)

The backend needs the `methodologist` realm of the shared Keycloak, which has its own repository,
[VitruvAuthService](https://github.com/vitruv-tools/VitruvAuthService) (realm `realm/methodologist.json`). Its local
setup runs Keycloak on `http://localhost:7668`, the address `application-dev.properties` expects, and Mailpit for the
e-mails Keycloak sends on `http://localhost:8025`:

```bash
git clone https://github.com/vitruv-tools/VitruvAuthService.git
cd VitruvAuthService
cp .env.example .env
docker compose -f compose.yaml -f compose.local.yaml up -d
```

The realm has what the backend uses: the client `normal-customer-mobile-app` for the password sign-in of
`POST /api/v1/users/login`, the client `methodologist-backend` for the backend's service account, and the realm role
`user`. The admin login and the secret of `methodologist-backend` in its `.env.example` are the ones in
`application-dev.properties`. Sign up in the frontend, or create users in Keycloak's admin console
(`http://localhost:7668/admin/`).

Users of the Keycloak that this repository's `docker-compose.yaml` used to start don't carry over; sign up again.

---

## Testing

- Unit tests: JUnit 5 + Mockito. Run with:

```bash
./mvnw test
```

- Most tests that need a database use H2, with a schema that Hibernate creates from the entities. Tests annotated with
  `@PostgresTest` run on PostgreSQL in a Docker container (Testcontainers), with the schema of the Flyway migrations, and
  check that the entities match it. Use it for anything only PostgreSQL has, such as partial indexes or `jsonb`. They
  are skipped if Docker is not running, except on CI. To run only them:

```bash
./mvnw test -pl app -Dtest='*PostgresTest'
```

---

## Troubleshooting

- Keycloak unreachable: verify the container is running `docker ps` and that the port mappings match your configuration.
- Realm problems: run VitruvAuthService's `scripts/check.sh`, which starts its own Keycloak and checks the realm (see
  its README).
- Token / OAuth problems: verify client configuration (client id/secret, redirect URIs) in the `methodologist` realm and
  ensure application properties match.

---

## Useful Docker commands

Stop and remove all containers:

```bash
docker rm -f $(docker ps -aq)
```

Remove unused volumes:

```bash
docker volume prune -f
```

List running containers:

```bash
docker ps
```

---
