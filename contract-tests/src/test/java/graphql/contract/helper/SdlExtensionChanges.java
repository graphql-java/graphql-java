package graphql.contract.helper;

import graphql.Internal;
import graphql.language.EnumValueDefinition;
import graphql.language.FieldDefinition;
import graphql.language.InputValueDefinition;
import graphql.language.Node;
import graphql.language.NodeVisitorStub;
import graphql.language.OperationTypeDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.SchemaExtensionDefinition;
import graphql.language.TypeName;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import java.util.List;

import static graphql.util.TraversalControl.CONTINUE;
import static graphql.util.TreeTransformerUtil.changeNode;

@Internal
public final class SdlExtensionChanges extends NodeVisitorStub {
    @Override
    public TraversalControl visitFieldDefinition(FieldDefinition field, TraverserContext<Node> context) {
        if (field.getName().equals("login")) {
            return changeNode(context, field.transform(builder -> builder.name("signin")));
        }
        return CONTINUE;
    }

    @Override
    public TraversalControl visitInputValueDefinition(InputValueDefinition field, TraverserContext<Node> context) {
        if (field.getName().equals("login")) {
            return changeNode(context, field.transform(builder -> builder.name("signin")));
        }
        return CONTINUE;
    }

    @Override
    public TraversalControl visitEnumValueDefinition(EnumValueDefinition value, TraverserContext<Node> context) {
        if (value.getName().equals("MONDAY")) {
            return changeNode(context, value.transform(builder -> builder.name("TUESDAY")));
        }
        return CONTINUE;
    }

    @Override
    public TraversalControl visitSchemaDefinition(SchemaDefinition schema, TraverserContext<Node> context) {
        if (schema instanceof SchemaExtensionDefinition extension) {
            var operation = OperationTypeDefinition.newOperationTypeDefinition().name("myQuery")
                    .typeName(TypeName.newTypeName("MyQuery").build()).build();
            return changeNode(context, extension.transformExtension(builder -> builder.operationTypeDefinitions(List.of(operation))));
        }
        return CONTINUE;
    }
}
