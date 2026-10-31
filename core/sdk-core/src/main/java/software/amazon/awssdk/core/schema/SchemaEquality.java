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

import java.util.List;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.core.util.SdkAutoConstructList;
import software.amazon.awssdk.core.util.SdkAutoConstructMap;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;

/**
 * Schema-driven {@code equalsBySdkFields} and {@code hashCode} for generated schema serde model classes, in place of a
 * generated comparison of every member. A service keeps the generated comparison by setting
 * {@code generatedEqualsAndHashCode} in its {@code customization.config}.
 *
 * <p>Both walk the members of {@link SerializableStruct#sdkSchema()} in member index order through
 * {@link SerializableStruct#getMemberValue(Schema)}, which returns the field the generated getter returns (the string of
 * an enum member). The results are those of the generated methods: an auto-construct list or map is "not set", so it
 * equals only another auto-construct collection and hashes as {@code null}, and the hash is the same {@code 31 *} fold
 * in the same order. Codegen uses them only for final classes whose schema members are their non-streaming members in
 * declaration order. The loops are indexed, so they allocate no iterator.
 */
@SdkProtectedApi
public final class SchemaEquality {
    private SchemaEquality() {
    }

    /**
     * The generated {@code equalsBySdkFields}: whether {@code obj} is an instance of the class of {@code self} with
     * equal member values.
     *
     * @param self the structure
     * @param obj the object to compare with
     * @return whether every member of {@code obj} equals the member of {@code self}
     */
    public static boolean equals(SerializableStruct self, Object obj) {
        if (self == obj) {
            return true;
        }
        if (obj == null || obj.getClass() != self.getClass()) {
            return false;
        }
        SerializableStruct other = (SerializableStruct) obj;
        List<Schema> members = self.sdkSchema().members();
        for (int i = 0; i < members.size(); i++) {
            Schema member = members.get(i);
            Object value = self.getMemberValue(member);
            Object otherValue = other.getMemberValue(member);
            if (isSet(value) != isSet(otherValue) || !(value == null ? otherValue == null : value.equals(otherValue))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The generated {@code hashCode} of a class that does not extend a request or response: the fold of the member
     * hashes, starting from 1.
     *
     * @param self the structure
     * @return the hash code
     */
    public static int hashCode(SerializableStruct self) {
        return hashCode(1, self);
    }

    /**
     * The generated {@code hashCode} fold of the member hashes, starting from {@code seed}. A request or response class
     * passes {@code 31 + super.hashCode()}, the generated first step.
     *
     * @param seed the hash before the first member
     * @param self the structure
     * @return the hash code
     */
    public static int hashCode(int seed, SerializableStruct self) {
        int hashCode = seed;
        List<Schema> members = self.sdkSchema().members();
        for (int i = 0; i < members.size(); i++) {
            Object value = self.getMemberValue(members.get(i));
            hashCode = 31 * hashCode + (isSet(value) ? value.hashCode() : 0);
        }
        return hashCode;
    }

    /**
     * The generated {@code hasX()} for a collection member: not null and not an auto-construct collection. For any
     * other member it is a null check, which the {@code equals} comparison implies.
     */
    private static boolean isSet(Object value) {
        return value != null && !(value instanceof SdkAutoConstructList) && !(value instanceof SdkAutoConstructMap);
    }
}
