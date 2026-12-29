/*-
 * ========================LICENSE_START=================================
 * restheart-vtserver
 * %%
 * Copyright (C) 2026 SoftInstigate
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * =========================LICENSE_END==================================
 */
package org.restheart.vtserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks the WebSocket of vtServer against RFC 6455 with the Autobahn test suite: some hundreds of cases, valid and
 * not, sent by a client that runs in a container. It takes some minutes and needs Docker on Linux, so it does not run
 * with the other tests, but with
 *
 * <pre>
 * ./mvnw test -pl commons,vtserver -Dautobahn
 * </pre>
 *
 * The report is in vtserver/target/autobahn/reports/index.html. RESTHeart only sends on a WebSocket, so the server
 * that sends back what it receives, which the suite needs, is here and not in a plugin.
 *
 * <p>Left out: the cases 9, messages of up to 16 megabytes, more than the server accepts, and the cases 12 and 13,
 * on the compression of the messages, which the server does not offer.</p>
 */
public class AutobahnTest {
    private static final String IMAGE = "crossbario/autobahn-testsuite";
    /** behaviours that are not failures: NON-STRICT is allowed by the RFC, INFORMATIONAL has no verdict */
    private static final Set<String> ACCEPTED = Set.of("OK", "NON-STRICT", "INFORMATIONAL");
    private static final Pattern CASE = Pattern.compile("\"(\\d+(?:\\.\\d+)+)\":\\s*\\{([^}]*)\\}");
    private static final Pattern BEHAVIOR = Pattern.compile("\"(behavior|behaviorClose)\":\\s*\"([^\"]*)\"");

    @Test
    @EnabledIfSystemProperty(named = "autobahn", matches = ".*")
    public void theWebSocketPassesTheAutobahnTestSuite(@TempDir final Path dir) throws Exception {
        final var work = Files.createDirectories(Path.of("target", "autobahn").toAbsolutePath());
        final var reports = Files.createDirectories(work.resolve("reports"));
        Files.deleteIfExists(reports.resolve("index.json"));

        try (var server = new TestServer(dir, "", exchange -> exchange.acceptWebSocket(connection -> {
                 final var stream = (WebSocketStream) connection;
                 stream.receiver = (text, message) -> {
                     if (text) {
                         stream.send(new String(message, StandardCharsets.UTF_8));
                     } else {
                         stream.send(message);
                     }
                 };
             }))) {
            Files.writeString(work.resolve("fuzzingclient.json"), """
                    { "outdir": "/a/reports",
                      "servers": [ { "agent": "vtServer", "url": "ws://127.0.0.1:%d" } ],
                      "cases": ["*"], "exclude-cases": ["9.*", "12.*", "13.*"], "exclude-agent-cases": {} }
                    """.formatted(server.port()));

            // as this user, or the report belongs to root and mvn clean cannot delete it
            final var suite = new ProcessBuilder("docker", "run", "--rm", "--network", "host", "--user", output("id", "-u") + ":" + output("id", "-g"),
                    "-v", work + ":/a", IMAGE, "wstest", "-m", "fuzzingclient", "-s", "/a/fuzzingclient.json")
                    .redirectErrorStream(true).redirectOutput(work.resolve("autobahn.log").toFile()).start();
            assertTrue(suite.waitFor(20, TimeUnit.MINUTES), "the suite did not end in 20 minutes");
            assertEquals(0, suite.exitValue(), "the suite failed, see " + work.resolve("autobahn.log"));
        }

        final var failed = new TreeMap<String, String>();
        int cases = 0;
        final var all = CASE.matcher(Files.readString(reports.resolve("index.json")));
        while (all.find()) {
            cases++;
            final var behaviors = BEHAVIOR.matcher(all.group(2));
            while (behaviors.find()) {
                if (!ACCEPTED.contains(behaviors.group(2))) {
                    failed.merge(all.group(1), behaviors.group(1) + " " + behaviors.group(2), (a, b) -> a + ", " + b);
                }
            }
        }
        System.out.println("Autobahn: " + cases + " cases, " + failed.size() + " failed. Report: " + reports.resolve("index.html"));
        assertTrue(cases > 200, "only " + cases + " cases in the report");
        assertTrue(failed.isEmpty(), "failed cases: " + failed);
    }

    private static String output(final String... command) throws Exception {
        final var process = new ProcessBuilder(command).start();
        final var ret = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(0, process.waitFor(), String.join(" ", command));
        return ret;
    }
}
