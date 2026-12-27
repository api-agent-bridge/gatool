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

import java.util.concurrent.atomic.AtomicReference;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpServerSession;
import io.modelcontextprotocol.spec.McpServerTransportProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerAutoConfiguration;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerJsonMapperAutoConfiguration;
import org.springframework.ai.mcp.server.webmvc.autoconfigure.McpServerStreamableHttpWebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;

import io.gatool.boot.autoconfigure.GAToolAutoConfiguration;
import io.gatool.boot.mcp.autoconfigure.GAToolMcpAutoConfiguration;
import io.gatool.boot.mcp.internal.server.ImmediateExecution;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The thread a stdio server runs each tool call on.
 *
 * <p>
 * The MCP SDK runs a call on its thread pool, so a call that waits for the API leaves the
 * thread that reads stdin free for the next message. Spring AI sets
 * {@code immediateExecution(true)} in a servlet application, which holds each call on the
 * reader thread there.
 *
 * <p>
 * The context holds a transport provider of its own, so the SDK leaves the standard input
 * of this JVM alone.
 */
class McpStdioImmediateExecutionTests {

	private static final String[] PROPERTIES = { "spring.application.name=movies",
			"gatool.api.url=http://127.0.0.1:1/graphql",
			"gatool.api.schema.location=classpath:io/gatool/fixtures/movies/movies.graphqls" };

	private final ApplicationContextRunner stdio = new ApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(HttpClientAutoConfiguration.class, RestClientAutoConfiguration.class,
				GAToolAutoConfiguration.class, McpServerJsonMapperAutoConfiguration.class,
				McpServerAutoConfiguration.class, GAToolMcpAutoConfiguration.class))
		.withPropertyValues(PROPERTIES)
		.withPropertyValues("spring.ai.mcp.server.protocol=STREAMABLE", "spring.ai.mcp.server.stdio=true")
		.withUserConfiguration(OwnStdioProvider.class);

	// A servlet application that serves stdio, which the environment post-processor
	// leaves possible: it sets spring.main.web-application-type=none only while that
	// property is unset. Spring AI's own customizer applies here.
	private final WebApplicationContextRunner servletStdio = new WebApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(HttpClientAutoConfiguration.class, RestClientAutoConfiguration.class,
				GAToolAutoConfiguration.class, McpServerJsonMapperAutoConfiguration.class,
				McpServerStreamableHttpWebMvcAutoConfiguration.class, McpServerAutoConfiguration.class,
				GAToolMcpAutoConfiguration.class))
		.withPropertyValues(PROPERTIES)
		.withPropertyValues("spring.ai.mcp.server.protocol=STREAMABLE", "spring.ai.mcp.server.stdio=true")
		.withUserConfiguration(OwnStdioProvider.class);

	@Test
	void mcpSyncServer_overStdioInAServletApplication_shouldBeBuiltWithImmediateExecution() {
		this.servletStdio.run((context) -> {
			assertThat(context).hasNotFailed();

			McpSyncServer server = context.getBean(McpSyncServer.class);

			assertThat(ImmediateExecution.of(server))
				.as("immediateExecution on the server bean of a servlet application serving stdio")
				.isTrue();
		});
	}

	@Test
	void mcpSyncServer_overStdio_shouldRunToolCallsOnTheThreadPool() {
		this.stdio.run((context) -> {
			assertThat(context).hasNotFailed();

			McpSyncServer server = context.getBean(McpSyncServer.class);

			assertThat(ImmediateExecution.of(server)).as("immediateExecution on the stdio server bean").isFalse();
		});
	}

	@Test
	void startup_overStdioUnderACustomizerWithImmediateExecution_shouldStartWhereNoToolAsksTheUser() {
		this.stdio.withUserConfiguration(OwnCustomizer.class).run((context) -> assertThat(context).hasNotFailed());
	}

	/**
	 * A customizer of an application's own, which asks for immediate execution.
	 */
	@Configuration(proxyBeanMethods = false)
	static class OwnCustomizer {

		@Bean
		McpServerCustomizer<McpServer.SyncSpecification<?>> ownServerCustomizer() {
			return (server) -> server.immediateExecution(true);
		}

	}

	/**
	 * A provider that stands in for the SDK's stdio provider, which reads the standard
	 * input of the process it runs in.
	 */
	@Configuration(proxyBeanMethods = false)
	static class OwnStdioProvider {

		@Bean
		McpServerTransportProvider ownStdioProvider() {
			return new RecordingStdioProvider();
		}

	}

	private static final class RecordingStdioProvider implements McpServerTransportProvider {

		private final AtomicReference<McpServerSession.@Nullable Factory> sessionFactory = new AtomicReference<>();

		@Override
		public void setSessionFactory(McpServerSession.Factory sessionFactory) {
			this.sessionFactory.set(sessionFactory);
		}

		@Override
		public Mono<Void> notifyClients(String method, Object params) {
			return Mono.empty();
		}

		@Override
		public Mono<Void> closeGracefully() {
			return Mono.empty();
		}

	}

}
