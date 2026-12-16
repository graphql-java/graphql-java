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
 * to run on each request as per https://github.com/graphql-java/graphql-java/issues/3435, so this uses SecureRandom
 * at application start and then the cheaper ThreadLocalRandom each call after that.
 */
package graphql.util;

import graphql.Internal;

import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * An id generator that takes two secret values from {@link SecureRandom} once and mixes them with the numbers of {@link ThreadLocalRandom}
 * thereafter. This provides a better balance between securely random ids and performance.
 * <p>
 * Threads share nothing that changes, so they do not slow each other down, and nothing is kept per thread, which matters when each request
 * has a virtual thread of its own.  The secret values make the ids of different processes independent, and without them nobody can tell the
 * next id from the ones before.  The ids are meant for correlation, not for anything that has to be a secret.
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

    private final long secretHigh;
    private final long secretLow;


    public IdGenerator() {
        SecureRandom secureRandom = new SecureRandom();
        this.secretHigh = secureRandom.nextLong();
        this.secretLow = secureRandom.nextLong();
    }


    public UUID generateId() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return new UUID(random.nextLong() ^ secretHigh, random.nextLong() ^ secretLow);
    }

}
