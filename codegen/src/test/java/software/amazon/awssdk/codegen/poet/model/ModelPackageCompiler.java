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

package software.amazon.awssdk.codegen.poet.model;

import com.squareup.javapoet.JavaFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.awscore.AwsRequest;
import software.amazon.awssdk.codegen.emitters.GeneratorTaskParams;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.intermediate.MemberModel;
import software.amazon.awssdk.codegen.model.intermediate.OperationModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeType;
import software.amazon.awssdk.codegen.poet.ClassSpec;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.awssdk.codegen.poet.common.EnumClass;
import software.amazon.awssdk.codegen.poet.eventstream.EventStreamResponseHandlerBuilderImplSpec;
import software.amazon.awssdk.codegen.poet.eventstream.EventStreamResponseHandlerSpec;
import software.amazon.awssdk.codegen.poet.eventstream.EventStreamVisitorBuilderImplSpec;
import software.amazon.awssdk.codegen.poet.schema.SchemaCodegen;
import software.amazon.awssdk.codegen.poet.schema.SchemaSerdeModel;
import software.amazon.awssdk.codegen.schema.RuntimeCompiler;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.endpoints.EndpointProvider;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.auth.spi.scheme.AuthScheme;
import software.amazon.awssdk.identity.spi.IdentityProvider;
import software.amazon.awssdk.metrics.MetricPublisher;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.schema.serde.ShapeSerializer;
import software.amazon.awssdk.utils.builder.SdkBuilder;

/**
 * Generates the model package of a schema-enabled IntermediateModel (model classes, enums, base request, response and
 * exception classes, copiers, event stream classes, the schema classes and the {@code package-info}) and compiles it
 * with {@code --release 8}.
 */
public final class ModelPackageCompiler {
    private ModelPackageCompiler() {
    }

    /**
     * @param model the IntermediateModel
     * @param codegen its Schema_Generator
     * @param shapeName an IntermediateModel shape name
     * @return the class spec of the shape's model class or enum, with schema serde members where the model has them
     */
    public static ClassSpec modelClass(IntermediateModel model, SchemaCodegen codegen, String shapeName) {
        ShapeModel shape = model.getShapes().get(shapeName);
        SchemaSerdeModel serde = codegen.serde();
        if (shape.getShapeType() == ShapeType.Enum) {
            return new EnumClass(model.getMetadata().getFullModelPackageName(), shape, serde.enumSchemaReference(shape),
                                 EnumClass.usesSdkEnums(model));
        }
        return new AwsServiceModel(model, shape, serde);
    }

    /**
     * @return the directory of the compiled classes
     */
    public static Path compile(IntermediateModel model, SchemaCodegen codegen, Path dir) {
        List<JavaFile> files = new ArrayList<>();
        for (ShapeModel shape : model.getShapes().values()) {
            if (!shape.getCustomization().isSkipGeneratingModelClass()) {
                files.add(PoetUtils.buildJavaFile(modelClass(model, codegen, shape.getShapeName())));
            }
        }
        for (ClassSpec spec : eventStreamSpecs(model)) {
            files.add(PoetUtils.buildJavaFile(spec));
        }
        files.add(PoetUtils.buildJavaFile(new AwsServiceBaseRequestSpec(model)));
        files.add(PoetUtils.buildJavaFile(new AwsServiceBaseResponseSpec(model)));
        files.add(PoetUtils.buildJavaFile(new ResponseMetadataSpec(model)));
        if (model.getCustomizationConfig().getSdkModeledExceptionBaseClassName() == null) {
            files.add(PoetUtils.buildJavaFile(new BaseExceptionClass(model)));
        }
        for (ClassSpec copier : new ServiceModelCopiers(model).copierSpecs()) {
            files.add(PoetUtils.buildJavaFile(copier));
        }
        for (ClassSpec spec : codegen.classSpecs()) {
            files.add(PoetUtils.buildJavaFile(spec));
        }
        // The model package's package-info carries the settings of the classes' inherited sdkFields().
        Map<String, String> packageInfo = codegen.packageInfo() == null
                                          ? Collections.emptyMap()
                                          : Collections.singletonMap(model.getMetadata().getFullModelPackageName()
                                                                          .replace('.', '/') + "/package-info.java",
                                                                     codegen.packageInfo());
        return RuntimeCompiler.compileAll(files, packageInfo, dir, Arrays.asList(
            SdkField.class, AwsRequest.class, SdkHttpResponse.class, MetricPublisher.class, IdentityProvider.class,
            AwsCredentialsProvider.class, Region.class, EndpointProvider.class, AuthScheme.class,
            SdkBuilder.class, Publisher.class, ShapeSerializer.class));
    }

    /**
     * The model package classes of the model's event streams, as {@code ModelClassGeneratorTasks} and
     * {@code EventStreamGeneratorTasks} generate them: the {@code Default*} event subclasses (in the event stream's
     * subpackage) and, for each operation with an output event stream, its response handler and visitor classes.
     */
    public static List<ClassSpec> eventStreamSpecs(IntermediateModel model) {
        List<ClassSpec> specs = new ArrayList<>();
        for (ShapeModel eventStream : model.getShapes().values()) {
            if (!eventStream.isEventStream()) {
                continue;
            }
            EventStreamSpecHelper helper = new EventStreamSpecHelper(eventStream, model);
            for (MemberModel event : eventStream.getMembers()) {
                if (event.getShape().isEvent() && !helper.useLegacyGenerationScheme(event)) {
                    specs.add(new EventModelSpec(event, eventStream, model));
                }
            }
        }
        GeneratorTaskParams params = null;
        for (OperationModel operation : model.getOperations().values()) {
            if (operation.hasEventStreamOutput()) {
                if (params == null) {
                    params = GeneratorTaskParams.create(model, "sources/", "tests/", "resources/");
                }
                specs.add(new EventStreamResponseHandlerSpec(params, operation));
                specs.add(new EventStreamResponseHandlerBuilderImplSpec(params, operation));
                specs.add(new EventStreamVisitorBuilderImplSpec(params, operation));
            }
        }
        return specs;
    }
}
