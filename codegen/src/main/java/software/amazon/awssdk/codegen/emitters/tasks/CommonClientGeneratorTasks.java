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

package software.amazon.awssdk.codegen.emitters.tasks;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import software.amazon.awssdk.codegen.emitters.GeneratorTask;
import software.amazon.awssdk.codegen.emitters.GeneratorTaskParams;
import software.amazon.awssdk.codegen.poet.builder.BaseClientBuilderClass;
import software.amazon.awssdk.codegen.poet.builder.BaseClientBuilderInterface;
import software.amazon.awssdk.codegen.poet.builder.ProtocolEnumClass;
import software.amazon.awssdk.codegen.poet.model.ServiceClientConfigurationBuilderClass;
import software.amazon.awssdk.codegen.poet.model.ServiceClientConfigurationClass;
import software.amazon.awssdk.codegen.poet.schema.ClientProtocolSelection;

/**
 * Task for classes shared by {@link AsyncClientGeneratorTasks} and {@link SyncClientGeneratorTasks}.
 */
public class CommonClientGeneratorTasks extends BaseGeneratorTasks {
    private final GeneratorTaskParams params;

    public CommonClientGeneratorTasks(GeneratorTaskParams dependencies) {
        super(dependencies);
        this.params = dependencies;
    }

    @Override
    protected List<GeneratorTask> createTasks() throws Exception {
        List<GeneratorTask> tasks = new ArrayList<>();
        tasks.add(createBaseBuilderTask());
        tasks.add(createBaseBuilderInterfaceTask());
        tasks.add(createServiceClientConfigurationTask());
        tasks.add(createServiceClientConfigurationBuilderTask());
        if (ClientProtocolSelection.forModel(model).isPresent()) {
            tasks.add(createPoetGeneratorTask(new ProtocolEnumClass(model)));
        }
        return tasks;
    }

    private GeneratorTask createBaseBuilderTask() throws IOException {
        return createPoetGeneratorTask(new BaseClientBuilderClass(model, params.getSchemaCodegen()));
    }

    private GeneratorTask createBaseBuilderInterfaceTask() throws IOException {
        return createPoetGeneratorTask(new BaseClientBuilderInterface(model));
    }

    private GeneratorTask createServiceClientConfigurationTask() throws IOException {
        return createPoetGeneratorTask(new ServiceClientConfigurationClass(model));
    }

    private GeneratorTask createServiceClientConfigurationBuilderTask() throws IOException {
        return createPoetGeneratorTask(new ServiceClientConfigurationBuilderClass(model));
    }
}
