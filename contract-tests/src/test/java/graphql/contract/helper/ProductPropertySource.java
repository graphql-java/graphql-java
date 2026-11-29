package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.DataFetchingEnvironment;

import java.util.List;
import java.util.Map;

@Internal
public final class ProductPropertySource {
    public List<Map<String, String>> getProducts(DataFetchingEnvironment environment) {
        boolean reverse = environment.getArgument("reverseNames");
        return List.of(product("Prado", "GLX", reverse), product("Camry", "Momento", reverse));
    }

    private Map<String, String> product(String name, String model, boolean reverse) {
        return Map.of("name", reverse ? new StringBuilder(name).reverse().toString() : name, "model", model);
    }
}
