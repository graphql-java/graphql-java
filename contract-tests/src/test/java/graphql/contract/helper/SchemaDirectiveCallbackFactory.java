package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.idl.SchemaDirectiveWiring;
import graphql.schema.idl.SchemaDirectiveWiringEnvironment;
import graphql.schema.idl.WiringFactory;

@Internal
public final class SchemaDirectiveCallbackFactory implements WiringFactory {
    private final SchemaDirectiveWiring wiring;

    public SchemaDirectiveCallbackFactory(SchemaDirectiveWiring wiring) {
        this.wiring = wiring;
    }

    @Override
    public boolean providesSchemaDirectiveWiring(SchemaDirectiveWiringEnvironment environment) {
        return true;
    }

    @Override
    public SchemaDirectiveWiring getSchemaDirectiveWiring(SchemaDirectiveWiringEnvironment environment) {
        return wiring;
    }
}
