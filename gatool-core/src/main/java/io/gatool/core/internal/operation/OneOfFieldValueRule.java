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

package io.gatool.core.internal.operation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import graphql.language.Argument;
import graphql.language.ArrayValue;
import graphql.language.AstPrinter;
import graphql.language.Directive;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.ListType;
import graphql.language.NonNullType;
import graphql.language.NullValue;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.language.Type;
import graphql.language.TypeName;
import graphql.language.Value;
import graphql.language.VariableDefinition;
import graphql.language.VariableReference;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import org.jspecify.annotations.Nullable;

/**
 * The two OneOf rules the GraphQL specification states and graphql-java 26.2 leaves out:
 * the one field of a OneOf Input Object literal holds a value other than the null
 * literal, and a variable that supplies it counts as Non-Null.
 *
 * <p>
 * A OneOf Input Object takes exactly one field, and that field always holds a value.
 * graphql-java refuses zero fields and two fields, and accepts the null literal and a
 * nullable variable, which a conforming API then refuses on every call. The
 * specification's variable rule treats the field as a Non-Null position: a nullable
 * variable is allowed there when its definition carries a default other than null, and
 * refused otherwise. The check runs here beside graphql-java's rules, so a document fails
 * at startup for the same reason a conforming API would refuse it.
 *
 * <p>
 * graphql-java 26 does not offer a way to add a rule to its validator, so this class
 * walks the document itself, on graphql-java's public API. A name the schema does not
 * define leaves the type of the values below it unknown, and the walk passes over those
 * values, because graphql-java reports the name.
 *
 * <p>
 * The default-value exception is kept where the OneOf object fills a Non-Null argument or
 * input field, and dropped where it fills a nullable one. That distinction is the one
 * graphql-js 17 makes: its {@code VariablesInAllowedPositionRule} (read at tag v17.0.2)
 * refuses a nullable variable in a OneOf field when the enclosing position is the bare
 * object type, default or not, and skips the check when the position is Non-Null. Under
 * that rule, {@code movie(by: Lookup)} refuses {@code $id: ID = "1"}, and
 * {@code movie(by: Lookup!)} takes it. graphql-js 16 (read at tag v16.11.0) refuses the
 * nullable variable in both positions, through a second check in
 * {@code ValuesOfCorrectTypeRule} that 17 dropped.
 *
 * <p>
 * The September 2025 edition of the specification, section 5.8.5, allows the default in
 * both positions: its {@code IsVariableUsageAllowed} counts a OneOf field as a Non-Null
 * position and then lets a nullable variable fill it when
 * {@code hasNonNullVariableDefaultValue} holds. GATool refuses the document the
 * specification accepts in the nullable position, siding with graphql-js by decision,
 * because a document GATool accepts is then one the most common server accepts too, and
 * because a default fills a variable the caller leaves out while a caller can still send
 * null for it.
 *
 * @author Željko Kozina
 */
final class OneOfFieldValueRule {

	private static final String OF_THE_ONE_OF_INPUT_OBJECT = "' of the OneOf input object '";

	private final GraphQLSchema schema;

	private final Map<String, FragmentDefinition> fragments = new HashMap<>();

	private final List<ValidationError> errors = new ArrayList<>();

	// The two fields below belong to the operation being walked.
	private final Map<String, VariableDefinition> variables = new HashMap<>();

	private final Set<String> visitedFragments = new HashSet<>();

	private OneOfFieldValueRule(GraphQLSchema schema, Document document) {
		this.schema = schema;
		for (FragmentDefinition fragment : document.getDefinitionsOfType(FragmentDefinition.class)) {
			this.fragments.putIfAbsent(fragment.getName(), fragment);
		}
	}

	/**
	 * Checks every OneOf literal the operations of a document reach.
	 * @param schema the schema to read the types from
	 * @param document the parsed document, which may hold problems of other kinds
	 * @return the errors, empty when every OneOf literal follows both rules
	 */
	static List<ValidationError> check(GraphQLSchema schema, Document document) {
		OneOfFieldValueRule rule = new OneOfFieldValueRule(schema, document);
		document.getDefinitionsOfType(OperationDefinition.class).forEach(rule::checkOperation);
		return rule.errors;
	}

	private void checkOperation(OperationDefinition operation) {
		this.variables.clear();
		this.visitedFragments.clear();
		for (VariableDefinition definition : operation.getVariableDefinitions()) {
			this.variables.put(definition.getName(), definition);
		}
		for (VariableDefinition definition : operation.getVariableDefinitions()) {
			checkValue(definition.getDefaultValue(), typeOf(definition.getType()));
			checkDirectives(definition.getDirectives());
		}
		checkDirectives(operation.getDirectives());
		checkSelections(operation.getSelectionSet(), rootType(operation.getOperation()));
	}

	private @Nullable GraphQLType rootType(OperationDefinition.Operation operation) {
		return switch (operation) {
			case QUERY -> this.schema.getQueryType();
			case MUTATION -> this.schema.getMutationType();
			case SUBSCRIPTION -> this.schema.getSubscriptionType();
		};
	}

	private void checkSelections(@Nullable SelectionSet selections, @Nullable GraphQLType parent) {
		if (selections == null) {
			return;
		}
		for (Selection<?> selection : selections.getSelections()) {
			if (selection instanceof Field field) {
				checkField(field, parent);
			}
			else if (selection instanceof InlineFragment fragment) {
				checkDirectives(fragment.getDirectives());
				TypeName condition = fragment.getTypeCondition();
				checkSelections(fragment.getSelectionSet(),
						(condition != null) ? this.schema.getType(condition.getName()) : parent);
			}
			else if (selection instanceof FragmentSpread spread) {
				checkDirectives(spread.getDirectives());
				checkFragment(this.fragments.get(spread.getName()));
			}
		}
	}

	// A fragment is checked where it is spread, inside the operation whose variables
	// apply to it, which is how graphql-java's own variable rules read a fragment. One
	// visit for each operation covers it, and ends the walk where fragments spread each
	// other.
	private void checkFragment(@Nullable FragmentDefinition fragment) {
		if (fragment != null && this.visitedFragments.add(fragment.getName())) {
			checkDirectives(fragment.getDirectives());
			checkSelections(fragment.getSelectionSet(), this.schema.getType(fragment.getTypeCondition().getName()));
		}
	}

	private void checkField(Field field, @Nullable GraphQLType parent) {
		GraphQLFieldDefinition definition = (parent instanceof GraphQLFieldsContainer container)
				? container.getFieldDefinition(field.getName()) : null;
		for (Argument argument : field.getArguments()) {
			checkArgument(argument, (definition != null) ? definition.getArgument(argument.getName()) : null);
		}
		checkDirectives(field.getDirectives());
		checkSelections(field.getSelectionSet(),
				(definition != null) ? GraphQLTypeUtil.unwrapAll(definition.getType()) : null);
	}

	private void checkDirectives(List<Directive> directives) {
		for (Directive directive : directives) {
			GraphQLDirective definition = this.schema.getDirective(directive.getName());
			for (Argument argument : directive.getArguments()) {
				checkArgument(argument, (definition != null) ? definition.getArgument(argument.getName()) : null);
			}
		}
	}

	private void checkArgument(Argument argument, @Nullable GraphQLArgument definition) {
		checkValue(argument.getValue(), (definition != null) ? definition.getType() : null);
	}

	// The type is the one declared at the value's position: the argument's own type, the
	// input field's, or the element type of a list, each with its Non-Null wrapper where
	// the schema wrote one.
	private void checkValue(@Nullable Value<?> value, @Nullable GraphQLType type) {
		if (value == null || type == null) {
			return;
		}
		if (value instanceof ArrayValue array) {
			GraphQLType elementType = (GraphQLTypeUtil.unwrapNonNull(type) instanceof GraphQLList list)
					? list.getWrappedType() : null;
			array.getValues().forEach((element) -> checkValue(element, elementType));
		}
		else if (value instanceof ObjectValue object
				&& GraphQLTypeUtil.unwrapAll(type) instanceof GraphQLInputObjectType inputObject) {
			if (inputObject.isOneOf()) {
				// The wrapper says whether the OneOf object was reached through a
				// nullable position.
				checkOneOf(object, inputObject, !(type instanceof GraphQLNonNull));
			}
			for (ObjectField field : object.getObjectFields()) {
				GraphQLInputObjectField definition = inputObject.getFieldDefinition(field.getName());
				checkValue(field.getValue(), (definition != null) ? definition.getType() : null);
			}
		}
	}

	// Reads the type a variable definition writes, or null where the schema does not
	// define the name in it.
	private @Nullable GraphQLType typeOf(Type<?> type) {
		if (type instanceof NonNullType nonNull) {
			GraphQLType wrapped = typeOf(nonNull.getType());
			return (wrapped != null) ? GraphQLNonNull.nonNull(wrapped) : null;
		}
		if (type instanceof ListType list) {
			GraphQLType wrapped = typeOf(list.getType());
			return (wrapped != null) ? GraphQLList.list(wrapped) : null;
		}
		return (type instanceof TypeName name) ? this.schema.getType(name.getName()) : null;
	}

	// The specification's IsVariableUsageAllowed lets a nullable variable fill a
	// Non-Null position when its definition holds a default other than null.
	private static boolean hasNonNullDefault(VariableDefinition definition) {
		return definition.getDefaultValue() != null && !(definition.getDefaultValue() instanceof NullValue);
	}

	private void checkOneOf(ObjectValue objectValue, GraphQLInputObjectType inputObject, boolean nullablePosition) {
		for (ObjectField field : objectValue.getObjectFields()) {
			if (field.getValue() instanceof NullValue) {
				addError(field.getSourceLocation(), "The field '" + field.getName() + OF_THE_ONE_OF_INPUT_OBJECT
						+ inputObject.getName() + "' is null, and the one field of a OneOf input object holds a value");
			}
			if (field.getValue() instanceof VariableReference reference) {
				VariableDefinition definition = this.variables.get(reference.getName());
				if (definition == null || definition.getType() instanceof NonNullType) {
					continue;
				}
				if (nullablePosition) {
					addError(field.getSourceLocation(),
							"Variable '$" + reference.getName() + "' supplies the field '" + field.getName()
									+ OF_THE_ONE_OF_INPUT_OBJECT + inputObject.getName()
									+ "' through a nullable argument or input field, so the operation declares it "
									+ AstPrinter.printAstCompact(definition.getType()) + "!; a default does not "
									+ "stand in for that, because a caller can still send null, and graphql-js "
									+ "refuses the document");
				}
				else if (!hasNonNullDefault(definition)) {
					addError(field.getSourceLocation(),
							"Variable '$" + reference.getName() + "' supplies the field '" + field.getName()
									+ OF_THE_ONE_OF_INPUT_OBJECT + inputObject.getName()
									+ "', so the operation declares it Non-Null, or gives it a default");
				}
			}
		}
	}

	private void addError(@Nullable SourceLocation location, String description) {
		this.errors.add(ValidationError.newValidationError()
			.validationErrorType(ValidationErrorType.WrongType)
			.sourceLocation(location)
			.description(description)
			.build());
	}

}
