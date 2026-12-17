package graphql.contract.helper;

import graphql.Internal;
import graphql.analysis.values.ValueTraverser;
import graphql.analysis.values.ValueVisitor;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputValueDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.SchemaDirectiveWiring;
import graphql.schema.idl.SchemaDirectiveWiringEnvironment;
import org.jspecify.annotations.Nullable;

@Internal
public final class StripHtmlInputWiring implements SchemaDirectiveWiring, ValueVisitor {

    @Override
    public GraphQLFieldDefinition onField(SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition> environment) {
        if (!(environment.getFieldsContainer() instanceof GraphQLObjectType)) {
            return environment.getElement();
        }
        DataFetcher<?> original = environment.getFieldDataFetcher();
        return environment.setFieldDataFetcher(input -> original.get(ValueTraverser.visitPreOrder(input, this)));
    }

    @Override
    public @Nullable Object visitScalarValue(@Nullable Object value, GraphQLScalarType type, InputElements elements) {
        GraphQLInputValueDefinition definition = elements.getLastInputValueDefinition();
        if (value instanceof String text && definition != null && definition.hasAppliedDirective("stripHtml")) {
            return text.replaceAll("<!--.*?-->", "").replaceAll("<.*?>", "");
        }
        return value;
    }
}
