# Para repository

## Build and tests

- Use JDK 21 or later and Maven. The root POM compiles with `--release 21`; the README's JDK 8 claim is stale.
- Run `mvn test` from the root for unit tests. Run `mvn verify` to include Failsafe integration tests (`*IT`). Checkstyle runs in `validate` using `para-core/src/main/resources/checkstyle.xml`.
- Run one server test and its reactor dependencies with `mvn -pl para-server -am -Dtest=AppTest -Dsurefire.failIfNoSpecifiedTests=false test`; replace `AppTest` with the test class. Many tests of core classes live in `para-server/src/test`, not `para-core`.
- Server tests can start an embedded server and write local data and credentials. `RestUtilsTest` uses port 8080; `ParaIntegrationsIT` uses 8081. Keep these ports free and treat generated `para-application.conf` as secret.
- `mvn clean` also deletes `para-server/data` through the server POM. Check for data to preserve before running it.
- The default package is not the executable server. Build the standalone server with `mvn -pl para-server -am -Pfatjar,sql,lucene package`. The `fatjar` profile sets `ParaServer` as the entrypoint; other profiles select plugins.

## Code boundaries

- `para-core` owns domain objects, interfaces, configuration, and the `Para`/`CoreUtils` service facade; `para-server` supplies the Spring server, REST/security layers, and built-in implementations. `para-client` is the Java API client.
- Runtime initialization starts at `para-server/.../ParaServer.java` and calls `Para.initialize()`; `CoreUtils` provides the active DAO, search, cache, queue, and file store. External implementations are plugins, not necessarily in this repository.
- Maven generates the core version class from `para-core/src/main/java-templates` and filters `para-server/src/main/resources/plugin-versions.properties` from server POM properties. Edit those sources, not `target/`.
- For Helm changes, also follow `helm/AGENTS.md`.
