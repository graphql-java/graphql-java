/*
 * Copyright 2002-2015 the original author or authors.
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
/*
 * This class was taken from Spring https://github.com/spring-projects/spring-framework/blob/main/spring-core/src/main/java/org/springframework/util/AlternativeJdkIdGenerator.java
 * as a way to get a more performant UUID generator for use as request ids.  SecureRandom can be expensive
 * to run on each request. Keep initialization independent from the request path.
 */
package graphql.util;

import graphql.Internal;

import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Generates opaque execution identifiers. These identifiers are for correlation only.
 *
 * @author Rossen Stoyanchev
 * @author Rob Winch
 */
@Internal
public class IdGenerator {

    private static final IdGenerator idGenerator = new IdGenerator();

    public static UUID uuid() {
        return idGenerator.generateId();
    }

    private final long high;
    private final long low;

    public IdGenerator() {
        SecureRandom initial = new SecureRandom();
        high = initial.nextLong();
        low = initial.nextLong();
    }

    // Mix in the generator's random starting values without sharing a mutable random
    // stream across requests or retaining library state on the caller's thread.
    public UUID generateId() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return new UUID(random.nextLong() ^ high, random.nextLong() ^ low);
    }
}
