# Build RESTHeart from Source

Build the thin JAR:

```sh
./mvnw clean package
```

Check the build version:

```sh
java -jar core/target/restheart.jar -v
RESTHeart Version 8.0.7-SNAPSHOT Build-Time 2024-07-17
```

To build the fat JAR, add the `shade` Maven profile:

```sh
./mvnw clean package -P shade
```

## Running Integration Tests

To execute the integration test suite:

```sh
./mvnw clean verify
```

The `verify` goal starts the RESTHeart process and a MongoDB Docker container before running the integration tests.

This runs the integration tests of the `core` module only. The optional `mqtt` module has its own, behind the `mqtt-it` profile, and they need core to be built first; see "Run the mqtt module's integration tests" in [CONTRIBUTING.md](../CONTRIBUTING.md#run-the-mqtt-modules-integration-tests).

To avoid starting the MongoDB Docker container, specify the system property `-P-mongodb`.

The integration tests use the MongoDB connection string `mongodb://127.0.0.1` by default. To use a different connection string, specify the property `test-connection-string`.

## Check the WebSocket of vtServer with Autobahn

[Autobahn](https://github.com/crossbario/autobahn-testsuite) is the conformance test suite of WebSocket: a client sends some hundreds of cases of RFC 6455, valid and not, and checks each answer. To run it against vtServer:

```sh
./mvnw test -pl commons,vtserver -Dautobahn
```

It needs Docker, on Linux, and takes less than a minute once the image of the suite is downloaded. The build fails if a case fails. The report, with each case, is `vtserver/target/autobahn/reports/index.html`.

It is not part of `./mvnw clean verify` and the CI does not run it: run it after a change to the WebSocket of vtServer, and before a release.

How to compile the native library of vtServer, and how to update the committed ones, is in [vtserver/README.md](../vtserver/README.md).

## Test with FerretDB

[FerretDB](https://www.ferretdb.com/) allows you to use MongoDB drivers seamlessly with __PostgreSQL__ as the database backend. Use all tools, drivers, UIs, and the same query language and stay open-source. 

Example of running the integration test suite against an instance of FerretDB on `localhost`:

```sh
# Run FerretDB
docker run -d --rm --name ferretdb -p 27017:27017 ghcr.io/ferretdb/all-in-one
# Execute the integration tests
./mvnw clean verify -DskipUTs -P-mongodb -Dtest-connection-string="mongodb://username:password@localhost/ferretdb?authMechanism=PLAIN" -Dkarate.options="--tags ~@requires-replica-set"
```

This example skips tests tagged with `requires-replica-set` (FerretDB so far does not support change stream and transactions) and uses `-DskipUTs` to skip the execution of unit tests.

## Automatic SNAPSHOT Builds

Snapshot Maven artifacts are available from [sonatype.org](https://s01.oss.sonatype.org/content/repositories/snapshots/org/restheart/restheart/) repository.

Docker images of snapshots are also available from [Docker Hub](https://hub.docker.com/r/softinstigate/restheart-snapshot).

```sh
docker pull softinstigate/restheart-snapshot
```

You can even pull a [specific commit](https://hub.docker.com/r/softinstigate/restheart-snapshot/tags).