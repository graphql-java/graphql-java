package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.idl.RuntimeWiring;
import org.dataloader.BatchLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

@Internal
public final class NestedBatchFixture {

    private final List<List<String>> shopBatches = new CopyOnWriteArrayList<>();
    private final List<List<Integer>> departmentBatches = new CopyOnWriteArrayList<>();
    private final CountDownLatch rootCalls;
    private final CountDownLatch concurrentCompletions;
    private final boolean multipleRoots;
    private final boolean asynchronousBatch;
    private final Executor executor;

    public NestedBatchFixture(boolean multipleRoots, boolean asynchronousBatch, Executor executor) {
        this.multipleRoots = multipleRoots;
        this.asynchronousBatch = asynchronousBatch;
        this.executor = executor;
        this.rootCalls = new CountDownLatch(multipleRoots ? 2 : 1);
        this.concurrentCompletions = new CountDownLatch(multipleRoots ? 2 : 0);
    }

    public DataLoaderRegistry registry() {
        BatchLoader<String, List<Map<String, Object>>> departments = keys ->
                load(keys, shopBatches, key -> departments(shopNumber(key), false));
        BatchLoader<Integer, List<Map<String, Object>>> products = keys ->
                load(keys, departmentBatches, key -> List.of(product(key, false)));
        return new DataLoaderRegistry().register("departments", DataLoaderFactory.newDataLoader(departments))
                .register("products", DataLoaderFactory.newDataLoader(products));
    }

    public RuntimeWiring wiring() {
        DataFetcher<?> departments = this::loadDepartments;
        DataFetcher<?> products = environment -> {
            int department = environment.<Map<String, Integer>>getSource().get("number");
            return environment.getDataLoader("products").load(department);
        };
        return RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("shops", environment -> shops("shop", "Shop"))
                        .dataFetcher("expensiveShops", environment -> shops("exshop", "ExShop")))
                .type("Shop", shop -> shop.dataFetcher("departments", departments).dataFetcher("expensiveDepartments", departments))
                .type("Department", department -> department.dataFetcher("products", products).dataFetcher("expensiveProducts", products))
                .build();
    }

    public List<List<String>> getShopBatches() {
        return List.copyOf(shopBatches);
    }

    public List<List<Integer>> getDepartmentBatches() {
        return List.copyOf(departmentBatches);
    }

    public Map<String, Object> expected() {
        List<Map<String, Object>> shops = expectedShops("shop", "Shop", multipleRoots);
        if (!multipleRoots) {
            return Map.of("shops", shops);
        }
        return Map.of("shops", shops, "expensiveShops", expectedShops("exshop", "ExShop", true));
    }

    private CompletableFuture<List<Map<String, Object>>> shops(String idPrefix, String namePrefix) {
        return CompletableFuture.supplyAsync(() -> {
            rootCalls.countDown();
            await(rootCalls);
            return indexed(1, 4, index -> Map.of("id", idPrefix + "-" + index, "name", namePrefix + " " + index));
        }, executor);
    }

    private Object loadDepartments(DataFetchingEnvironment environment) {
        String shop = environment.<Map<String, String>>getSource().get("id");
        if (multipleRoots && shop.endsWith("-1") && environment.getFieldDefinition().getName().equals("departments")) {
            concurrentCompletions.countDown();
            await(concurrentCompletions);
        }
        return environment.getDataLoader("departments").load(shop);
    }

    private <K, V> CompletableFuture<List<V>> load(List<K> keys, List<List<K>> batches, Function<K, V> values) {
        batches.add(List.copyOf(keys));
        if (asynchronousBatch) {
            return CompletableFuture.supplyAsync(() -> keys.stream().map(values).toList(), executor);
        }
        return CompletableFuture.completedFuture(keys.stream().map(values).toList());
    }

    private static int shopNumber(String key) {
        return Integer.parseInt(key.substring(key.indexOf('-') + 1));
    }

    private static List<Map<String, Object>> departments(int shop, boolean namesOnly) {
        return indexed(3 * shop - 2, 3 * shop + 1, department -> {
            String name = "Department " + department;
            if (namesOnly) {
                List<Map<String, Object>> products = List.of(product(department, true));
                return Map.of("name", name, "products", products, "expensiveProducts", products);
            }
            return Map.of("number", department, "id", "department-" + department, "name", name,
                    "products", List.of(product(department, false)));
        });
    }

    private static Map<String, Object> product(int number, boolean namesOnly) {
        return namesOnly ? Map.of("name", "Product " + number)
                : Map.of("id", "product-" + number, "name", "Product " + number);
    }

    private static List<Map<String, Object>> expectedShops(String idPrefix, String namePrefix, boolean multipleRoots) {
        return indexed(1, 4, shop -> {
            List<Map<String, Object>> departments = departments(shop, multipleRoots);
            if (multipleRoots) {
                return Map.of("name", namePrefix + " " + shop, "departments", departments, "expensiveDepartments", departments);
            }
            List<Map<String, Object>> selectedDepartments = departments.stream().map(department -> Map.of(
                    "id", department.get("id"), "name", department.get("name"), "products", department.get("products"))).toList();
            return Map.of("id", idPrefix + "-" + shop, "name", namePrefix + " " + shop, "departments", selectedDepartments);
        });
    }

    private static <T> List<T> indexed(int start, int end, IntFunction<T> function) {
        return IntStream.range(start, end).mapToObj(function).toList();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for concurrent batch fetches");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for concurrent batch fetches", interrupted);
        }
    }
}
