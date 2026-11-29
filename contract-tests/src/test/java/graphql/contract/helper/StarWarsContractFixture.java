package graphql.contract.helper;

import graphql.GraphQL;
import graphql.Internal;
import graphql.schema.DataFetcher;
import graphql.schema.idl.RuntimeWiring;

import java.util.List;
import java.util.Map;


@Internal
public final class StarWarsContractFixture {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/star-wars-documents.yaml");

    private static final List<String> ALL_EPISODES = List.of("NEWHOPE", "EMPIRE", "JEDI");
    private static final Map<String, Map<String, Object>> CHARACTERS = Map.of(
            "1000", Map.of("id", "1000", "name", "Luke Skywalker", "homePlanet", "Tatooine", "appearsIn", ALL_EPISODES,
                    "friends", List.of("1002", "1003", "2000", "2001")),
            "1001", Map.of("id", "1001", "name", "Darth Vader", "homePlanet", "Tatooine", "appearsIn", ALL_EPISODES,
                    "friends", List.of("1004")),
            "1002", Map.of("id", "1002", "name", "Han Solo", "appearsIn", ALL_EPISODES,
                    "friends", List.of("1000", "1003", "2001")),
            "1003", Map.of("id", "1003", "name", "Leia Organa", "homePlanet", "Alderaan", "appearsIn", ALL_EPISODES,
                    "friends", List.of("1000", "1002", "2000", "2001")),
            "1004", Map.of("id", "1004", "name", "Wilhuff Tarkin", "appearsIn", List.of("NEWHOPE"),
                    "friends", List.of("1001")),
            "2000", Map.of("id", "2000", "name", "C-3PO", "primaryFunction", "Protocol", "appearsIn", ALL_EPISODES,
                    "friends", List.of("1000", "1002", "1003", "2001")),
            "2001", Map.of("id", "2001", "name", "R2-D2", "primaryFunction", "Astromech", "appearsIn", ALL_EPISODES,
                    "friends", List.of("1000", "1002", "1003")));

    private StarWarsContractFixture() {
    }

    public static GraphQL graphQL() {
        DataFetcher<List<Map<String, Object>>> friends = environment -> {
            Map<String, List<String>> character = environment.getSource();
            return character.get("friends").stream().map(CHARACTERS::get).toList();
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("QueryType", query -> query.dataFetcher("hero", environment -> CHARACTERS.get("2001"))
                        .dataFetcher("human", environment -> getCharacter(environment.getArgument("id"), "1"))
                        .dataFetcher("droid", environment -> getCharacter(environment.getArgument("id"), "2")))
                .type("MutationType", mutation -> mutation.dataFetcher("createHuman", environment -> CHARACTERS.get("2001")))
                .type("Human", type -> type.dataFetcher("friends", friends))
                .type("Droid", type -> type.dataFetcher("friends", friends))
                .type("Character", type -> type.typeResolver(environment -> {
                    Map<String, Object> source = environment.getObject();
                    String runtimeType = source.containsKey("primaryFunction") ? "Droid" : "Human";
                    return environment.getSchema().getObjectType(runtimeType);
                })).build();
        return ContractSchema.graphQL(DOCUMENTS.text("star-wars-schema"), wiring);
    }

    private static Map<String, Object> getCharacter(String id, String prefix) {
        return id.startsWith(prefix) ? CHARACTERS.get(id) : null;
    }

}
