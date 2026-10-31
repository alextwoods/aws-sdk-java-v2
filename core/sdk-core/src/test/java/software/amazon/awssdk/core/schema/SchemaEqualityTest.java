/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *  http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package software.amazon.awssdk.core.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.util.DefaultSdkAutoConstructList;
import software.amazon.awssdk.core.util.SdkAutoConstructList;
import software.amazon.awssdk.schema.PreludeSchemas;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.serde.ShapeSerializer;

class SchemaEqualityTest {
    private static final Schema NAMES = Schema.listBuilder(ShapeId.fromParts("test", "Names"))
                                              .putMember("member", PreludeSchemas.STRING)
                                              .build();
    private static final Schema SCHEMA = Schema.structureBuilder(ShapeId.fromParts("test", "Thing"))
                                               .putMember("Name", PreludeSchemas.STRING)
                                               .putMember("Names", NAMES)
                                               .putMember("Count", PreludeSchemas.INTEGER)
                                               .build();

    @Test
    void equalsAndHashCode_matchTheGeneratedMethods() {
        List<Thing> things = new ArrayList<>();
        for (String name : Arrays.asList(null, "a", "b")) {
            for (List<String> names : Arrays.<List<String>>asList(null, DefaultSdkAutoConstructList.getInstance(),
                                                                  new ArrayList<>(), Arrays.asList("x"))) {
                for (Integer count : Arrays.asList(null, 1)) {
                    things.add(new Thing(name, names, count));
                }
            }
        }
        for (Thing a : things) {
            assertThat(SchemaEquality.hashCode(a)).isEqualTo(a.generatedHashCode());
            assertThat(SchemaEquality.hashCode(31 + 7, a)).isEqualTo(a.generatedHashCode(7));
            assertThat(SchemaEquality.equals(a, a)).isTrue();
            assertThat(SchemaEquality.equals(a, null)).isFalse();
            assertThat(SchemaEquality.equals(a, "a")).isFalse();
            for (Thing b : things) {
                assertThat(SchemaEquality.equals(a, b)).as("%s vs %s", a, b).isEqualTo(a.generatedEquals(b));
                assertThat(SchemaEquality.equals(a, new Thing(b.name, b.names, b.count)))
                    .isEqualTo(a.generatedEquals(b));
            }
        }
    }

    /**
     * A structure with the members of a generated class, and that class's generated {@code hashCode} and
     * {@code equalsBySdkFields} as the reference.
     */
    private static final class Thing implements SerializableStruct {
        private final String name;
        private final List<String> names;
        private final Integer count;

        private Thing(String name, List<String> names, Integer count) {
            this.name = name;
            this.names = names;
            this.count = count;
        }

        private boolean hasNames() {
            return names != null && !(names instanceof SdkAutoConstructList);
        }

        int generatedHashCode() {
            int hashCode = 1;
            hashCode = 31 * hashCode + Objects.hashCode(name);
            hashCode = 31 * hashCode + Objects.hashCode(hasNames() ? names : null);
            hashCode = 31 * hashCode + Objects.hashCode(count);
            return hashCode;
        }

        int generatedHashCode(int superHashCode) {
            int hashCode = 1;
            hashCode = 31 * hashCode + superHashCode;
            hashCode = 31 * hashCode + Objects.hashCode(name);
            hashCode = 31 * hashCode + Objects.hashCode(hasNames() ? names : null);
            hashCode = 31 * hashCode + Objects.hashCode(count);
            return hashCode;
        }

        boolean generatedEquals(Thing other) {
            return Objects.equals(name, other.name) && hasNames() == other.hasNames()
                   && Objects.equals(names, other.names) && Objects.equals(count, other.count);
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMemberValue(Schema member) {
            switch (member.memberIndex()) {
                case 0:
                    return (T) name;
                case 1:
                    return (T) names;
                case 2:
                    return (T) count;
                default:
                    throw new IllegalArgumentException(member.toString());
            }
        }

        @Override
        public String toString() {
            return name + "/" + (names == null ? "null" : names.getClass().getSimpleName() + names) + "/" + count;
        }
    }
}
