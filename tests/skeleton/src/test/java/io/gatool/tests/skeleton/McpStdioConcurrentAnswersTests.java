/*
 * Copyright 2026-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.gatool.tests.skeleton;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Many tool calls written to a stdio server at once each get their answer.
 *
 * <p>
 * The MCP SDK runs the calls on its thread pool, so their answers reach the one queue
 * behind stdout from several threads. Up to MCP Java SDK 2.0.0 an answer emitted beside
 * another was dropped and closed the transport (java-sdk issue 686), and later releases
 * send them one after another. The test writes the messages itself, so an SDK client does
 * not order them on the way.
 */
class McpStdioConcurrentAnswersTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final int CALLS = 200;

	@Test
	void callTool_manyCallsWrittenAtOnce_shouldAnswerEachOfThem() throws Exception {
		Process server = new ProcessBuilder(List.of(System.getProperty("java.home") + "/bin/java", "-cp",
				System.getProperty("java.class.path"), StdioServerApplication.class.getName(),
				"--spring.ai.mcp.server.stdio=true", "--spring.application.name=gatool-skeleton-tests",
				"--gatool.api.url=" + MoviesApiServer.graphQlUrl(), "--gatool.mcp.rate-limit.calls-per-minute=1000",
				"--gatool.api.schema.location=classpath:io/gatool/fixtures/movies/movies.graphqls"))
			.redirectError(ProcessBuilder.Redirect.DISCARD)
			.start();
		try (BufferedWriter in = server.outputWriter(StandardCharsets.UTF_8);
				BufferedReader out = server.inputReader(StandardCharsets.UTF_8)) {
			in.write("{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":"
					+ "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},"
					+ "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}\n");
			in.flush();
			assertThat(readAnswers(out, 1)).containsExactly(0);

			in.write("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n");
			in.write(IntStream.rangeClosed(1, CALLS)
				.mapToObj((id) -> "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":"
						+ "{\"name\":\"topRatedMovies\",\"arguments\":{\"first\":1}}}\n")
				.collect(Collectors.joining()));
			in.flush();

			assertThat(readAnswers(out, CALLS))
				.containsExactlyElementsOf(IntStream.rangeClosed(1, CALLS).boxed().toList());
		}
		finally {
			server.destroyForcibly();
		}
	}

	// Returns the ids answered with a successful result, once the given number of lines
	// arrived or stdout ended. A server that stays silent fails the bounded wait.
	private static Set<Integer> readAnswers(BufferedReader out, int count) throws Exception {
		return CompletableFuture.supplyAsync(() -> {
			Set<Integer> answered = new TreeSet<>();
			try {
				String line;
				for (int i = 0; i < count && (line = out.readLine()) != null; i++) {
					JsonNode answer = JSON.readTree(line);
					if (answer.has("result") && !answer.path("result").path("isError").asBoolean(false)) {
						answered.add(answer.path("id").asInt());
					}
				}
			}
			catch (IOException ex) {
				throw new IllegalStateException(ex);
			}
			return answered;
		}).get(60, TimeUnit.SECONDS);
	}

}
