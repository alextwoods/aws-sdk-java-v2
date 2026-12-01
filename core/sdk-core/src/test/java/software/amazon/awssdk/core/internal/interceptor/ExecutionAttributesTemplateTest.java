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

package software.amazon.awssdk.core.internal.interceptor;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.interceptor.ExecutionAttribute;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;

class ExecutionAttributesTemplateTest {
    private static final ExecutionAttribute<String> A = new ExecutionAttribute<>("TemplateTestA");
    private static final ExecutionAttribute<String> B = new ExecutionAttribute<>("TemplateTestB");
    private static final ExecutionAttribute<String> C = new ExecutionAttribute<>("TemplateTestC");

    @Test
    void of_whenAttributesWerePut_capturesEachOneIncludingNullValues() {
        ExecutionAttributes source = new ExecutionAttributes().putAttribute(A, "a").putAttribute(B, null);

        assertThat(ExecutionAttributesTemplate.of(source).size()).isEqualTo(2);
    }

    @Test
    void applyTo_whenTargetHoldsTemplateAttributes_overwritesThemAndLeavesOthers() {
        ExecutionAttributesTemplate template =
            ExecutionAttributesTemplate.of(new ExecutionAttributes().putAttribute(A, "a").putAttribute(B, null));
        ExecutionAttributes target = new ExecutionAttributes().putAttribute(A, "override")
                                                              .putAttribute(B, "override")
                                                              .putAttribute(C, "c");

        template.applyTo(target);

        assertThat(target.getAttribute(A)).isEqualTo("a");
        assertThat(target.getAttribute(B)).isNull();
        assertThat(target.getAttribute(C)).isEqualTo("c");
    }

    @Test
    void applyTo_whenComparedWithTheSamePuts_producesEqualAttributes() {
        ExecutionAttributes viaPuts = new ExecutionAttributes().putAttribute(C, "c")
                                                               .putAttribute(A, "a")
                                                               .putAttribute(B, null);
        ExecutionAttributes viaTemplate = new ExecutionAttributes().putAttribute(C, "c");

        ExecutionAttributesTemplate.of(new ExecutionAttributes().putAttribute(A, "a").putAttribute(B, null))
                                   .applyTo(viaTemplate);

        assertThat(viaTemplate).isEqualTo(viaPuts);
        assertThat(viaTemplate.getAttributes()).containsKey(B);
    }

    @Test
    void of_whenSourceChangesAfterwards_keepsTheCapturedValues() {
        ExecutionAttributes source = new ExecutionAttributes().putAttribute(A, "a");
        ExecutionAttributesTemplate template = ExecutionAttributesTemplate.of(source);
        source.putAttribute(A, "changed").putAttribute(B, "added");

        ExecutionAttributes target = new ExecutionAttributes();
        template.applyTo(target);

        assertThat(target.getAttribute(A)).isEqualTo("a");
        assertThat(target.getAttributes()).doesNotContainKey(B);
    }
}
