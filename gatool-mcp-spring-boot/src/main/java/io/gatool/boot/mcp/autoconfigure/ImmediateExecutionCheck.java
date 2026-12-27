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

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.ResolvableType;

import io.gatool.boot.mcp.internal.server.ImmediateExecution;

/**
 * The startup check that every MCP server bean was built with the immediate-execution
 * setting its transport needs, and the reports it writes.
 *
 * <p>
 * {@link GAToolMcpAutoConfiguration.RequestThreadCheck} requires
 * {@code immediateExecution(true)} for a servlet application. Over stdio
 * {@link GAToolMcpAutoConfiguration.Stateful} requires the setting off where a tool asks
 * the user, because the answer arrives on the thread that reads stdin. The class holds
 * the check and its reports so that the auto-configuration keeps its bean methods and
 * little else. The log line keeps the auto-configuration's category, so a level set on
 * that class still covers it.
 *
 * @author Željko Kozina
 */
final class ImmediateExecutionCheck {

	private static final Log logger = LogFactory.getLog(GAToolMcpAutoConfiguration.class);

	// The customizer bean Spring AI contributes in a servlet application, which sets
	// immediateExecution(true) on the stateful server and runs ahead of every other. The
	// startup report names the beans beside it, because one of those changed the setting.
	private static final String SPRING_AI_SERVER_CUSTOMIZER = "servletMcpSyncServerCustomizer";

	// The type Spring AI's stateful server bean collects its customizers by. A bean of
	// the
	// deprecated McpSyncServerCustomizer extends it, so the lookup finds both.
	private static final ResolvableType SERVER_CUSTOMIZER = ResolvableType
		.forType(new ParameterizedTypeReference<McpServerCustomizer<McpServer.SyncSpecification<?>>>() {
		});

	private ImmediateExecutionCheck() {
	}

	/**
	 * Stops startup for every server bean of the type that was built without immediate
	 * execution, and warns once for a bean whose setting could not be read.
	 * @param beanFactory the bean factory that holds the server beans and the customizers
	 * @param serverType the server type to check every bean of
	 * @param reports builds the report for a bean name and the customizer beans of the
	 * application
	 */
	static void requireImmediateExecution(ConfigurableListableBeanFactory beanFactory, Class<?> serverType,
			BiFunction<String, List<String>, ImmediateExecutionReport> reports) {
		requireSetting(beanFactory, serverType, true, reports);
	}

	/**
	 * Stops startup for every server bean of the type that was built with immediate
	 * execution, and warns once for a bean whose setting could not be read. A stdio
	 * server whose tools ask the user needs each tool call off the thread that reads
	 * stdin, because the answer arrives on that thread.
	 * @param beanFactory the bean factory that holds the server beans and the customizers
	 * @param serverType the server type to check every bean of
	 * @param reports builds the report for a bean name and the customizer beans of the
	 * application
	 */
	static void requireWorkerThreadExecution(ConfigurableListableBeanFactory beanFactory, Class<?> serverType,
			BiFunction<String, List<String>, ImmediateExecutionReport> reports) {
		requireSetting(beanFactory, serverType, false, reports);
	}

	// The beans exist by now, because a SmartInitializingSingleton runs after every
	// singleton was created and both server beans are excluded from lazy
	// initialization. The loop asks for every bean of the type, so a server bean an
	// application declared lazily is created here, at startup instead of on its first
	// use. A read that fails leaves the server as it is: over HTTP, the refusal a call
	// meets when it arrives off the request thread is the guard underneath this one.
	private static void requireSetting(ConfigurableListableBeanFactory beanFactory, Class<?> serverType,
			boolean required, BiFunction<String, List<String>, ImmediateExecutionReport> reports) {
		for (String beanName : beanFactory.getBeanNamesForType(serverType, true, false)) {
			requireSetting(beanFactory, beanName, required, reports);
		}
	}

	private static void requireSetting(ConfigurableListableBeanFactory beanFactory, String beanName, boolean required,
			BiFunction<String, List<String>, ImmediateExecutionReport> reports) {
		Boolean immediate = ImmediateExecution.of(beanFactory.getBean(beanName));
		if (Boolean.valueOf(required).equals(immediate)) {
			return;
		}
		ImmediateExecutionReport report = reports.apply(beanName, customizersOfTheApplication(beanFactory));
		if (immediate == null) {
			logger.warn(report.unreadable());
			return;
		}
		throw new McpSecurityException(report.description(), report.action());
	}

	/**
	 * The report a servlet application reads, where GATool reads the caller of each tool
	 * call on the request thread.
	 * @param beanName the name of the server bean
	 * @param stateful whether the bean is a stateful server, which Spring AI configures
	 * through a customizer
	 * @param ownCustomizers the names of the customizer beans of the application
	 * @return the report for that bean
	 */
	static ImmediateExecutionReport overHttp(String beanName, boolean stateful, List<String> ownCustomizers) {
		return new ImmediateExecutionReport(
				unreadableWarning(beanName,
						"each tool call runs on the request thread, which is where it reads "
								+ "the caller. A call that arrives on another thread is refused when it arrives.",
						"Leave immediateExecution(false) out of this application's McpServerCustomizer beans."),
				describeWorkerThreadServer(beanName, stateful, ownCustomizers),
				actOnWorkerThreadServer(beanName, stateful, ownCustomizers));
	}

	/**
	 * The report a stdio server reads where a tool asks the user, whose answer arrives on
	 * the thread that reads stdin.
	 * @param beanName the name of the server bean
	 * @param ownCustomizers the names of the customizer beans of the application
	 * @return the report for that bean
	 */
	static ImmediateExecutionReport overStdioWhileAsking(String beanName, List<String> ownCustomizers) {
		return new ImmediateExecutionReport(unreadableWarning(beanName,
				"each tool call runs off the thread that reads stdin, which is where the user's answer " + "arrives.",
				"Leave immediateExecution(true) out of this application's McpServerCustomizer beans, because a "
						+ "tool asks the user."),
				describeStdioReaderThreadServer(beanName, ownCustomizers),
				actOnStdioReaderThreadServer(beanName, ownCustomizers));
	}

	// The warning GATool writes where the setting could not be read off a server bean,
	// with the sentences that say what the read would have told it and what to keep in
	// the customizer. Both SDK server classes ship in one jar, so one class names the
	// version for either check.
	private static String unreadableWarning(String beanName, String whatGAToolCannotTell, String advice) {
		return "GATool could not read whether the MCP server bean '" + beanName + "' was built with "
				+ "immediateExecution(true). The MCP Java SDK keeps that setting in a private field, and this "
				+ "application runs against SDK version " + ImmediateExecution.versionOf(McpSyncServer.class)
				+ ", where GATool could not reach it. GATool therefore cannot tell at startup whether "
				+ whatGAToolCannotTell + " " + advice;
	}

	// What the startup report says happened over stdio where a tool asks the user.
	// The first three sentences hold for every shape: what asking needs, what the bean
	// was
	// built with, and why a question then waits until the request timeout. The last one
	// says where the setting came from.
	private static String describeStdioReaderThreadServer(String beanName, List<String> ownCustomizers) {
		return "A tool of this application asks the user before each call, so over stdio the server must run each "
				+ "tool call off the thread that reads stdin. The MCP server bean '" + beanName
				+ "' was built with immediateExecution(true), which runs each tool call on that "
				+ "thread. The user's answer arrives on the same thread, so a tool that asks would hold it while "
				+ "it waits, and every question would end when spring.ai.mcp.server.request-timeout runs out. "
				+ customizersFound(ownCustomizers,
						"This bean was built elsewhere, so the builder that built it set immediate execution.",
						"This context holds the McpServerCustomizer bean '",
						"This context holds the McpServerCustomizer beans '");
	}

	// What the startup report says to change over stdio where a tool asks the user.
	private static String actOnStdioReaderThreadServer(String beanName, List<String> ownCustomizers) {
		if (ownCustomizers.isEmpty()) {
			return "Remove immediateExecution(true) from the builder that builds '" + beanName + "'.";
		}
		return "Remove immediateExecution(true) from " + theCustomizer(ownCustomizers) + ".";
	}

	private static String theCustomizer(List<String> ownCustomizers) {
		return (ownCustomizers.size() == 1) ? "that customizer" : "the customizer that sets it";
	}

	// Returns the clause that names the customizer beans of the application, built from
	// the three openings a report carries: one for an empty list, one for a single bean,
	// and one for several.
	private static String customizersFound(List<String> ownCustomizers, String forNone, String forOne,
			String forSeveral) {
		if (ownCustomizers.isEmpty()) {
			return forNone;
		}
		if (ownCustomizers.size() == 1) {
			return forOne + ownCustomizers.get(0) + "', which changed the setting.";
		}
		return forSeveral + String.join("', '", ownCustomizers) + "', one of which changed the setting.";
	}

	// Returns the names of the server customizer beans of the application, which are the
	// beans of that type beside the one Spring AI contributes over HTTP.
	private static List<String> customizersOfTheApplication(ConfigurableListableBeanFactory beanFactory) {
		List<String> names = new ArrayList<>(List.of(beanFactory.getBeanNamesForType(SERVER_CUSTOMIZER, true, false)));
		names.remove(SPRING_AI_SERVER_CUSTOMIZER);
		return names;
	}

	// What the startup report says happened.
	// The first three sentences hold for every shape: what the bean was built without,
	// what GATool reads on the request thread, and what a worker thread costs. The last
	// one says where the setting was dropped, which differs between a server Spring AI
	// built
	// under a customizer of the application's own and a server bean the application built
	// itself.
	private static String describeWorkerThreadServer(String beanName, boolean stateful, List<String> ownCustomizers) {
		StringBuilder description = new StringBuilder("The MCP server bean '").append(beanName)
			.append("' was built without immediateExecution(true), so the MCP SDK would run each tool call on a "
					+ "worker thread of Reactor's bounded elastic scheduler. GATool reads the caller of a tool "
					+ "call on the request thread: the rate limiter counts per caller there, and token-exchange "
					+ "and the forwarded token take the caller's token from there. On a worker thread every caller "
					+ "shares one rate limit, and under MODE_INHERITABLETHREADLOCAL a call can reach the API with "
					+ "the token of another caller. ");
		if (!stateful) {
			return description.append("Spring AI sets the setting on the stateless server bean it builds, so either a "
					+ "McpServerCustomizer bean of this application turned it off, or this bean was built elsewhere "
					+ "and the builder that built it left the setting out.")
				.toString();
		}
		return description.append("Spring AI asks for immediate execution through its McpServerCustomizer bean '")
			.append(SPRING_AI_SERVER_CUSTOMIZER)
			.append("', which runs first, and ")
			.append(customizersFound(ownCustomizers,
					"this bean was built elsewhere, so the builder that built it left the setting out.",
					"this context holds a second bean of that type, '",
					"this context holds further beans of that type, '"))
			.toString();
	}

	// What the startup report says to change.
	private static String actOnWorkerThreadServer(String beanName, boolean stateful, List<String> ownCustomizers) {
		if (stateful && !ownCustomizers.isEmpty()) {
			return "Remove immediateExecution(false) from " + theCustomizer(ownCustomizers)
					+ ", and the setting of Spring AI's own customizer stays on.";
		}
		return "Add immediateExecution(true) to the builder that builds '" + beanName + "', or remove that bean, "
				+ "and Spring AI builds the server with the setting on.";
	}

	/**
	 * What a startup check of immediate execution has to say about one server bean. It
	 * holds the warning for a setting the check could not read, and the description and
	 * the action of the stop for a server built on a worker thread.
	 *
	 * @param unreadable the warning for a setting the check could not read
	 * @param description what the startup report says happened
	 * @param action what the startup report says to change
	 */
	// One bean reaches at most one of the three, and the other two cost the string
	// building alone, for a server that is already wrong.
	record ImmediateExecutionReport(String unreadable, String description, String action) {
	}

}
