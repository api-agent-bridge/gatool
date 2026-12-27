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

package io.gatool.boot.mcp.autoconfigure;

import io.modelcontextprotocol.server.McpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ConfigurationClassPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNoException;

/**
 * The stdio reports of the immediate-execution check, read off server beans that stand in
 * for the SDK's: one keeps the setting in the field the check reads, and one leaves the
 * field out, which is what an SDK that renamed the field looks like.
 */
@ExtendWith(OutputCaptureExtension.class)
class ImmediateExecutionCheckTests {

	private final DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();

	@Test
	void requireWorkerThreadExecution_serverBuiltElsewhereWithImmediateExecution_shouldStopNamingTheBuilder() {
		this.beanFactory.registerSingleton("stdioServer", new ServerWithTheSetting(true));

		assertThatExceptionOfType(McpSecurityException.class)
			.isThrownBy(() -> ImmediateExecutionCheck.requireWorkerThreadExecution(this.beanFactory,
					ServerWithTheSetting.class, ImmediateExecutionCheck::overStdioWhileAsking))
			.satisfies((stop) -> {
				assertThat(stop.getMessage()).startsWith("A tool of this application asks the user before each call")
					.contains("The MCP server bean 'stdioServer' was built with immediateExecution(true)")
					.endsWith("This bean was built elsewhere, so the builder that built it set immediate execution.");
				assertThat(stop.action())
					.isEqualTo("Remove immediateExecution(true) from the builder that builds 'stdioServer'.");
			});
	}

	@Test
	void requireWorkerThreadExecution_severalApplicationCustomizers_shouldNameEachOfThem() {
		this.beanFactory.registerSingleton("stdioServer", new ServerWithTheSetting(true));
		// The lookup reads the generic type, which a singleton instance does not carry,
		// so the two
		// beans are registered the way a bean method registers them.
		new AnnotatedBeanDefinitionReader(this.beanFactory).register(TwoCustomizers.class);
		new ConfigurationClassPostProcessor().postProcessBeanFactory(this.beanFactory);

		assertThatExceptionOfType(McpSecurityException.class)
			.isThrownBy(() -> ImmediateExecutionCheck.requireWorkerThreadExecution(this.beanFactory,
					ServerWithTheSetting.class, ImmediateExecutionCheck::overStdioWhileAsking))
			.satisfies((stop) -> {
				assertThat(stop.getMessage()).endsWith("This context holds the McpServerCustomizer beans "
						+ "'firstCustomizer', 'secondCustomizer', one of which changed the setting.");
				assertThat(stop.action())
					.isEqualTo("Remove immediateExecution(true) from the customizer that sets it.");
			});
	}

	@Test
	void requireWorkerThreadExecution_serverWithoutImmediateExecution_shouldPass() {
		this.beanFactory.registerSingleton("stdioServer", new ServerWithTheSetting(false));

		assertThatNoException().isThrownBy(() -> ImmediateExecutionCheck.requireWorkerThreadExecution(this.beanFactory,
				ServerWithTheSetting.class, ImmediateExecutionCheck::overStdioWhileAsking));
	}

	@Test
	void requireWorkerThreadExecution_settingThatCannotBeRead_shouldWarnAndLetStartupGoOn(CapturedOutput output) {
		this.beanFactory.registerSingleton("stdioServer", new ServerWithoutTheSetting());

		assertThatNoException().isThrownBy(() -> ImmediateExecutionCheck.requireWorkerThreadExecution(this.beanFactory,
				ServerWithoutTheSetting.class, ImmediateExecutionCheck::overStdioWhileAsking));

		assertThat(output).contains("WARN")
			.contains("GATool could not read whether the MCP server bean 'stdioServer' was built with "
					+ "immediateExecution(true).")
			.contains("GATool therefore cannot tell at startup whether each tool call runs off the thread that "
					+ "reads stdin, which is where the user's answer arrives. Leave immediateExecution(true) out of "
					+ "this application's McpServerCustomizer beans, because a tool asks the user.");
	}

	@Test
	void requireImmediateExecution_statefulServerUnderACustomizerThatTurnsItOff_shouldNameTheCustomizer() {
		this.beanFactory.registerSingleton("mcpSyncServer", new ServerWithTheSetting(false));
		new AnnotatedBeanDefinitionReader(this.beanFactory).register(OneCustomizer.class);
		new ConfigurationClassPostProcessor().postProcessBeanFactory(this.beanFactory);

		assertThatExceptionOfType(McpSecurityException.class)
			.isThrownBy(() -> ImmediateExecutionCheck.requireImmediateExecution(this.beanFactory,
					ServerWithTheSetting.class, (name, own) -> ImmediateExecutionCheck.overHttp(name, true, own)))
			.satisfies((stop) -> {
				assertThat(stop.getMessage()).endsWith("'servletMcpSyncServerCustomizer', which runs first, and this "
						+ "context holds a second bean of that type, 'onlyCustomizer', which changed the setting.");
				assertThat(stop.action()).isEqualTo("Remove immediateExecution(false) from that customizer, and the "
						+ "setting of Spring AI's own customizer stays on.");
			});
	}

	@Test
	void requireImmediateExecution_statelessServer_shouldNameBothWaysTheSettingIsLost() {
		this.beanFactory.registerSingleton("mcpStatelessSyncServer", new ServerWithTheSetting(false));

		assertThatExceptionOfType(McpSecurityException.class)
			.isThrownBy(() -> ImmediateExecutionCheck.requireImmediateExecution(this.beanFactory,
					ServerWithTheSetting.class, (name, own) -> ImmediateExecutionCheck.overHttp(name, false, own)))
			.withMessageEndingWith("so either a McpServerCustomizer bean of this application turned it off, or this "
					+ "bean was built elsewhere and the builder that built it left the setting out.");
	}

	@Configuration(proxyBeanMethods = false)
	static class TwoCustomizers {

		@Bean
		McpServerCustomizer<McpServer.SyncSpecification<?>> firstCustomizer() {
			return (server) -> server.immediateExecution(true);
		}

		@Bean
		McpServerCustomizer<McpServer.SyncSpecification<?>> secondCustomizer() {
			return (server) -> server.instructions("Movies");
		}

	}

	@Configuration(proxyBeanMethods = false)
	static class OneCustomizer {

		@Bean
		McpServerCustomizer<McpServer.SyncSpecification<?>> onlyCustomizer() {
			return (server) -> server.immediateExecution(false);
		}

	}

	/**
	 * A server that keeps the setting in the field the check reads, as both SDK server
	 * classes do.
	 */
	static final class ServerWithTheSetting {

		final boolean immediateExecution;

		ServerWithTheSetting(boolean immediateExecution) {
			this.immediateExecution = immediateExecution;
		}

	}

	/**
	 * A server without that field, which is what an SDK that renamed it looks like.
	 */
	static final class ServerWithoutTheSetting {

	}

}
