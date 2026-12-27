# vtServer

The HTTP server of RESTHeart on virtual threads. It is disabled by default: Undertow is the default server.

To use it:

```yaml
undertowServer:
  enabled: false
vtServer:
  enabled: true
```

or, with the `RHO` environment variable:

```bash
RHO='/undertowServer/enabled->false;/vtServer/enabled->true'
```

Its options are in the `vtServer` section of `core/src/main/resources/restheart-default-config.yml`.

## The native library

HTTP/1.1 is parsed by [llhttp](https://github.com/nodejs/llhttp), a C library, called through the Foreign Function & Memory API of Java. The library is small, between 70 and 160 KB, and one jar has it for every supported platform:

| Platform | File in `src/main/resources/native` |
|---|---|
| Linux x86_64 (glibc and musl) | `linux-x86_64/librhhttp.so` |
| Linux aarch64 (glibc and musl) | `linux-aarch64/librhhttp.so` |
| macOS aarch64 | `mac-aarch64/librhhttp.dylib` |
| Windows x86_64 | `windows-x86_64/rhhttp.dll` |

These are the platforms GraalVM Community is published for.

**The compiled libraries are committed.** A build of RESTHeart packs them in the jar as any other resource, and needs no C compiler.

At startup the server copies the library of its platform to a directory and loads it from there. The directory is the temporary one of the JVM; if it is not writable, or is mounted with `noexec`, choose another one with `/vtServer/native-library-directory`. On a platform that has no library the server does not start, and says which file is missing.

## The C sources

They are in `src/main/native`:

- `rh_http1.c` is ours: the callbacks of llhttp, and the four functions Java calls.
- `llhttp/` has the sources of llhttp 9.5.0, as released, with its license.
- `build.sh` compiles them.

## Compile the library for your machine

After a change to the C sources, to try it on your machine:

```bash
vtserver/src/main/native/build.sh
```

It needs a C compiler: `gcc` on Linux, `clang` on macOS (the Xcode command line tools), `gcc` of MinGW on Windows, from Git Bash. `CC` chooses another compiler. It writes the library of your platform in `src/main/resources/native`, in place of the committed one. Then build and test as usual:

```bash
./mvnw clean package -pl commons,vtserver
```

Do not commit a library compiled on your machine: the committed ones come from the workflow below, which builds each one on a known system and checks it there.

## Update the libraries of all the platforms

The workflow `.github/workflows/vtserver-native.yml` ("vtServer native libraries") compiles the library on each platform and, on each one, runs the tests that load it and serve requests with it, on the GraalVM of the Docker image. On Linux it also loads the library in Alpine, where the C library is musl.

1. Change the C sources and push. The workflow starts by itself when a file in `vtserver/src/main/native` changes. To start it by hand:

   ```bash
   gh workflow run vtserver-native.yml --ref <branch>
   ```

2. Wait for the run to end, and take its id:

   ```bash
   gh run list --workflow vtserver-native.yml --limit 3
   ```

3. Download the libraries and copy them over the committed ones:

   ```bash
   gh run download <run id> -n vtserver-native -D /tmp/vtserver-native
   cp -r /tmp/vtserver-native/* vtserver/src/main/resources/native/
   ```

4. Commit them, with the change to the sources.

The workflow does not commit. A platform whose tests fail is not in the download: fix it before committing the others, or the jar would have libraries built from different sources.

## Update llhttp

1. Replace the files in `src/main/native/llhttp` with those of the new release of llhttp: `llhttp.h`, `llhttp.c`, `api.c`, `http.c`, the two `llhttp_sse42` files and the license.
2. Compile for your machine and run the tests of the module.
3. Update the libraries of all the platforms, as above.
4. Run the tests that send malformed requests, `ConnectionsTest`, and the integration tests with vtServer enabled.

## Check the WebSocket with Autobahn

WebSocket and Server-Sent Events are implemented in Java, in this module. The WebSocket is checked against RFC 6455 with the Autobahn test suite:

```bash
./mvnw test -pl commons,vtserver -Dautobahn
```

See [docs/BUILD.md](../docs/BUILD.md#check-the-websocket-of-vtserver-with-autobahn). Run it after a change to the WebSocket, and before a release.
