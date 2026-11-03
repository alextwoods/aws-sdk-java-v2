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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.codegen.poet.PoetMatchers.generatesTo;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import org.hamcrest.MatcherAssert;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.codegen.model.config.customization.CustomizationConfig;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeType;
import software.amazon.awssdk.codegen.poet.ClassSpec;
import software.amazon.awssdk.codegen.poet.schema.SchemaCodegen;
import software.amazon.awssdk.codegen.poet.schema.SchemaSerdeModel;
import software.amazon.awssdk.codegen.schema.RuntimeCompiler;
import software.amazon.awssdk.codegen.schema.TraitInitializers;
import software.amazon.awssdk.codegen.smithy.SmithyIntermediateModelBuilder;
import software.amazon.awssdk.codegen.smithy.SmithyModels;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.protocol.MarshallLocation;
import software.amazon.awssdk.core.schema.SdkFieldsFromSchema;
import software.amazon.awssdk.core.schema.SdkFieldsFromSchema.HttpBindingMode;
import software.amazon.awssdk.core.traits.LocationTrait;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.schema.SmithyEnum;
import software.amazon.awssdk.schema.serde.ShapeSerializer;
import software.amazon.awssdk.schema.serde.SpecificShapeSerializer;
import software.amazon.awssdk.utils.builder.SdkBuilder;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.shapes.ShapeId;

/**
 * Model classes of a schema-enabled service (task 3.7): golden files for each kind of class, and the generated model
 * package compiled with {@code --release 8} and exercised: {@code SerializableStruct} members, builders, enums,
 * schema-derived {@code SdkField}s and {@code toString}.
 */
class SchemaSerdeModelClassTest {
    private static final String PACKAGE = "software.amazon.awssdk.services.demo.model";
    private static final String MODEL =
        "$version: \"2.0\"\nnamespace demo\n\n"
        + "use aws.api#service\n"
        + "use aws.auth#sigv4\n"
        + "use aws.protocols#restJson1\n"
        + "@service(sdkId: \"Demo\")\n"
        + "@sigv4(name: \"demo\")\n"
        + "@restJson1\n"
        + "service DemoService { version: \"2024-01-01\", operations: [GetThing, DeleteThing], errors: [ThingNotFound] }\n"
        + "@http(method: \"POST\", uri: \"/things/{Id}\")\n"
        + "operation GetThing { input: GetThingRequest, output: GetThingResponse }\n"
        + "@http(method: \"POST\", uri: \"/things/delete\")\n"
        + "operation DeleteThing { input: DeleteThingRequest }\n"
        + "structure GetThingRequest {\n"
        + "  @required @httpLabel Id: String\n"
        + "  @httpHeader(\"x-token\") Token: String\n"
        + "  @httpQuery(\"v\") Version: Integer\n"
        + "  Tags: TagMap\n"
        + "  Names: NameList\n"
        + "  Color: Color\n"
        + "  @jsonName(\"when\") When: Timestamp\n"
        + "  Data: Blob\n"
        + "  Nested: Thing\n"
        + "}\n"
        + "structure GetThingResponse {\n"
        + "  Thing: Thing, Things: ThingList, Choice: Choice, SecretNames: SecretList\n"
        + "  @httpHeader(\"x-count\") Count: Integer\n"
        + "}\n"
        + "structure DeleteThingRequest { Name: String }\n"
        + "structure Thing { Name: String, Secret: SecretString, Count: Long, Enabled: Boolean, Children: ThingList }\n"
        + "@sensitive string SecretString\n"
        + "list ThingList { member: Thing }\n"
        + "list SecretList { member: SecretString }\n"
        + "list NameList { member: String }\n"
        + "map TagMap { key: String, value: NameList }\n"
        + "enum Color { RED, GREEN }\n"
        + "union Choice { Text: String, Number: Integer, Nothing: Unit }\n"
        + "@error(\"client\") @httpError(404) structure ThingNotFound { message: String, Reason: String }\n";

    /**
     * A restJson1 service whose request and response hold one event stream, with an event of header and payload
     * members, an event of implicit payload members and an error member.
     */
    private static final String EVENT_MODEL =
        "$version: \"2.0\"\nnamespace demo\n\n"
        + "use aws.api#service\n"
        + "use aws.auth#sigv4\n"
        + "use aws.protocols#restJson1\n"
        + "@service(sdkId: \"Demo\")\n"
        + "@sigv4(name: \"demo\")\n"
        + "@restJson1\n"
        + "service DemoService { version: \"2024-01-01\", operations: [StreamThings] }\n"
        + "@http(method: \"POST\", uri: \"/things/stream\")\n"
        + "operation StreamThings { input: StreamThingsRequest, output: StreamThingsResponse }\n"
        + "structure StreamThingsRequest {\n"
        + "  @httpHeader(\"x-name\") Name: String\n"
        + "  @httpPayload Events: ThingStream\n"
        + "}\n"
        + "structure StreamThingsResponse {\n"
        + "  @httpHeader(\"x-id\") Id: String\n"
        + "  @httpPayload Events: ThingStream\n"
        + "}\n"
        + "@streaming union ThingStream { EventOne: EventOne, EventTwo: EventTwo, Failed: ThingFailed }\n"
        + "structure EventOne {\n"
        + "  @eventHeader Kind: String\n"
        + "  @eventHeader Count: Integer\n"
        + "  @eventHeader When: Timestamp\n"
        + "  @eventPayload Data: Blob\n"
        + "}\n"
        + "structure EventTwo { Name: String, Size: Long }\n"
        + "@error(\"client\") structure ThingFailed { message: String }\n";

    private static IntermediateModel model;
    private static SchemaCodegen codegen;
    private static IntermediateModel generatedEqualsModel;
    private static SchemaCodegen generatedEqualsCodegen;
    private static IntermediateModel eventModel;
    private static SchemaCodegen eventCodegen;
    private static IntermediateModel legacyEventSchemeModel;
    private static SchemaCodegen legacyEventSchemeCodegen;

    @TempDir
    Path dir;

    @BeforeAll
    static void generate() {
        Model smithy = Model.assembler()
                            .discoverModels(Model.class.getClassLoader())
                            .addUnparsedModel("demo.smithy", MODEL)
                            .assemble()
                            .unwrap();
        model = intermediateModel(smithy, CustomizationConfig.create());
        codegen = SchemaCodegen.create(model, TraitInitializers.load(SchemaSerdeModelClassTest.class.getClassLoader()));

        CustomizationConfig generatedEquals = CustomizationConfig.create();
        generatedEquals.setGeneratedEqualsAndHashCode(true);
        generatedEqualsModel = intermediateModel(smithy, generatedEquals);
        generatedEqualsCodegen = SchemaCodegen.create(generatedEqualsModel,
                                                      TraitInitializers.load(SchemaSerdeModelClassTest.class.getClassLoader()));

        Model eventSmithy = Model.assembler()
                                 .discoverModels(Model.class.getClassLoader())
                                 .addUnparsedModel("demo-events.smithy", EVENT_MODEL)
                                 .assemble()
                                 .unwrap();
        eventModel = intermediateModel(eventSmithy, CustomizationConfig.create());
        eventCodegen = SchemaCodegen.create(eventModel,
                                            TraitInitializers.load(SchemaSerdeModelClassTest.class.getClassLoader()));

        // The legacy event generation scheme: the event classes themselves are the union members' classes.
        CustomizationConfig legacyEventScheme = CustomizationConfig.create();
        legacyEventScheme.setUseLegacyEventGenerationScheme(
            Collections.singletonMap("ThingStream", Arrays.asList("EventOne", "EventTwo")));
        legacyEventSchemeModel = intermediateModel(eventSmithy, legacyEventScheme);
        legacyEventSchemeCodegen = SchemaCodegen.create(
            legacyEventSchemeModel, TraitInitializers.load(SchemaSerdeModelClassTest.class.getClassLoader()));
    }

    private static IntermediateModel intermediateModel(Model smithy, CustomizationConfig customizationConfig) {
        return new SmithyIntermediateModelBuilder(SmithyModels.builder()
                                                              .model(smithy)
                                                              .customizationConfig(customizationConfig)
                                                              .build())
            .build();
    }

    private static ClassSpec modelClass(String shapeName) {
        return ModelPackageCompiler.modelClass(model, codegen, shapeName);
    }

    /**
     * The model class generated with the {@code generatedEqualsAndHashCode} customization, which keeps the per-member
     * {@code hashCode} and {@code equalsBySdkFields}.
     */
    private static ClassSpec generatedEqualsModelClass(String shapeName) {
        return ModelPackageCompiler.modelClass(generatedEqualsModel, generatedEqualsCodegen, shapeName);
    }

    private static ClassSpec schemaClass(String simpleName) {
        return codegen.classSpecs().stream().filter(s -> s.className().simpleName().equals(simpleName)).findFirst()
                      .orElseThrow(() -> new AssertionError(simpleName));
    }

    @Test
    void everyStructureEnumAndSyntheticClassHasSchemaSerdeMembers() {
        assertThat(codegen.serde().entries().keySet())
            .containsExactlyInAnyOrder("GetThingRequest", "GetThingResponse", "DeleteThingRequest", "DeleteThingResponse",
                                       "Thing", "Choice", "Unit", "ThingNotFoundException");
        assertThat(codegen.serde().entry("DeleteThingResponse").isSynthetic()).isTrue();
        assertThat(codegen.serde().entry("Unit").isUnit()).isTrue();
        assertThat(codegen.serde().entry("Unit").hasOwnSchema()).isTrue();
    }

    @Test
    void unit_matchesGoldenFile() {
        MatcherAssert.assertThat(modelClass("Unit"), generatesTo("schemaserde/unit.java"));
    }

    @Test
    void request_matchesGoldenFile() {
        MatcherAssert.assertThat(modelClass("GetThingRequest"), generatesTo("schemaserde/getthingrequest.java"));
    }

    @Test
    void structure_matchesGoldenFile() {
        MatcherAssert.assertThat(modelClass("Thing"), generatesTo("schemaserde/thing.java"));
    }

    @Test
    void generatedEqualsAndHashCode_request_matchesGoldenFile() {
        MatcherAssert.assertThat(generatedEqualsModelClass("GetThingRequest"),
                                 generatesTo("schemaserde/getthingrequest-generatedequals.java"));
    }

    @Test
    void generatedEqualsAndHashCode_structure_matchesGoldenFile() {
        MatcherAssert.assertThat(generatedEqualsModelClass("Thing"), generatesTo("schemaserde/thing-generatedequals.java"));
    }

    @Test
    void union_matchesGoldenFile() {
        MatcherAssert.assertThat(modelClass("Choice"), generatesTo("schemaserde/choice.java"));
    }

    @Test
    void exception_matchesGoldenFile() {
        MatcherAssert.assertThat(modelClass("ThingNotFoundException"), generatesTo("schemaserde/thingnotfoundexception.java"));
    }

    @Test
    void syntheticResponse_matchesGoldenFile() {
        MatcherAssert.assertThat(modelClass("DeleteThingResponse"), generatesTo("schemaserde/deletethingresponse.java"));
    }

    @Test
    void enum_matchesGoldenFile() {
        MatcherAssert.assertThat(modelClass("Color"), generatesTo("schemaserde/color.java"));
    }

    @Test
    void sharedSerde_matchesGoldenFile() {
        MatcherAssert.assertThat(schemaClass("DemoSharedSerde"), generatesTo("schemaserde/demosharedserde.java"));
    }

    @Test
    void operations_useTheModelClasses() {
        MatcherAssert.assertThat(schemaClass("DemoOperations"), generatesTo("schemaserde/demooperations.java"));
    }

    @Test
    void eventStream_eventsAndTheClassesHoldingTheStreamHaveSchemaSerdeMembers() {
        assertThat(eventCodegen.serde().entries().keySet())
            .containsExactlyInAnyOrder("StreamThingsRequest", "StreamThingsResponse", "EventOne", "EventTwo",
                                       "ThingFailedException");
        for (String holder : new String[] {"StreamThingsRequest", "StreamThingsResponse"}) {
            SchemaSerdeModel.MemberBinding events =
                eventCodegen.serde().entry(holder).members().stream()
                            .filter(m -> m.memberName().equals("Events"))
                            .findFirst()
                            .orElseThrow(AssertionError::new);
            assertThat(events.isStreaming()).as(holder).isTrue();
            assertThat(events.member()).as(holder).isNull();
        }
        assertThat(eventCodegen.serde().operation(ShapeId.from("demo#StreamThings"))).isNotNull();
        assertThat(legacyEventSchemeCodegen.serde().entries().keySet())
            .isEqualTo(eventCodegen.serde().entries().keySet());
    }

    @Test
    void event_matchesGoldenFile() {
        MatcherAssert.assertThat(ModelPackageCompiler.modelClass(eventModel, eventCodegen, "EventOne"),
                                 generatesTo("schemaserde/eventone.java"));
    }

    @Test
    void defaultEventSubclass_matchesGoldenFile() {
        MatcherAssert.assertThat(eventSpec(eventModel, "DefaultEventOne"), generatesTo("schemaserde/defaulteventone.java"));
    }

    @Test
    void eventStreamRequest_matchesGoldenFile() {
        MatcherAssert.assertThat(ModelPackageCompiler.modelClass(eventModel, eventCodegen, "StreamThingsRequest"),
                                 generatesTo("schemaserde/streamthingsrequest.java"));
    }

    /**
     * The {@code Default*} subclasses of schema serde events compile against the event classes and their protected
     * builders, build through the union's builder methods (the builders the event stream decoders fill), and inherit
     * the schema serde members, including {@code sdkFields()} with event header locations, although their package has no
     * {@code SdkFieldsSettings}.
     */
    @Test
    void eventModelPackage_compilesAndTheDefaultEventSubclassesUseSchemaSerde() throws Exception {
        try (URLClassLoader loader = RuntimeCompiler.classLoader(ModelPackageCompiler.compile(eventModel, eventCodegen,
                                                                                              dir))) {
            Class<?> eventOneClass = loader.loadClass(PACKAGE + ".EventOne");
            Schema eventOneSchema = (Schema) eventOneClass.getField("SCHEMA").get(null);
            Class<?> defaultEventOneClass = loader.loadClass(PACKAGE + ".thingstream.DefaultEventOne");

            SdkBytes data = SdkBytes.fromUtf8String("hi");
            Object eventOneBuilder = unionEventBuilder(loader, "eventOneBuilder");
            assertThat(eventOneBuilder).isInstanceOf(ShapeBuilder.class);
            Class<?> builderType = loader.loadClass(PACKAGE + ".EventOne$Builder");
            invoke(builderType, eventOneBuilder, "kind", String.class, "k");
            invoke(builderType, eventOneBuilder, "count", Integer.class, 3);
            invoke(builderType, eventOneBuilder, "data", SdkBytes.class, data);
            SerializableStruct eventOne = (SerializableStruct) ((SdkBuilder<?, ?>) eventOneBuilder).build();
            assertThat(eventOne.getClass()).isSameAs(defaultEventOneClass);
            assertThat(eventOne.sdkSchema()).isSameAs(eventOneSchema);
            assertThat((String) eventOne.getMemberValue(eventOneSchema.member("Kind"))).isEqualTo("k");
            assertThat(eventOne.toString()).isEqualTo("EventOne(Kind=k, Count=3, Data=SdkBytes(bytes=0x6869))");

            List<String> written = new ArrayList<>();
            eventOne.serializeMembers(new SpecificShapeSerializer() {
                @Override
                public void writeString(Schema schema, String value) {
                    written.add(schema.memberName() + "=" + value);
                }

                @Override
                public void writeInteger(Schema schema, int value) {
                    written.add(schema.memberName() + "=" + value);
                }

                @Override
                public void writeBlob(Schema schema, byte[] value) {
                    written.add(schema.memberName() + "=" + value.length);
                }
            });
            assertThat(written).containsExactly("Kind=k", "Count=3", "Data=2");

            // The decoders fill the union's builders through setMemberValue; the subclass's builder inherits it.
            ShapeBuilder<?> decoded = (ShapeBuilder<?>) unionEventBuilder(loader, "eventOneBuilder");
            decoded.setMemberValue(eventOneSchema.member("Kind"), "k");
            decoded.setMemberValue(eventOneSchema.member("Count"), 3);
            decoded.setMemberValue(eventOneSchema.member("Data"), data);
            Object decodedEvent = decoded.build();
            assertThat(decodedEvent.getClass()).isSameAs(defaultEventOneClass);
            assertThat(decodedEvent).isEqualTo(eventOne);
            assertThat(decodedEvent.hashCode()).isEqualTo(eventOne.hashCode());

            // A Default* event equals an event with the same members built through the event class's own builder, in
            // both directions, as in the legacy event classes.
            Object publicBuilder = eventOneClass.getMethod("builder").invoke(null);
            invoke(builderType, publicBuilder, "kind", String.class, "k");
            invoke(builderType, publicBuilder, "count", Integer.class, 3);
            invoke(builderType, publicBuilder, "data", SdkBytes.class, data);
            Object builtEvent = ((SdkBuilder<?, ?>) publicBuilder).build();
            assertThat(builtEvent.getClass()).isSameAs(eventOneClass);
            assertThat(eventOne).isEqualTo(builtEvent);
            assertThat(builtEvent).isEqualTo(eventOne);
            assertThat(builtEvent.hashCode()).isEqualTo(eventOne.hashCode());

            // The schema's own builder builds the event class itself.
            assertThat(eventOneSchema.shapeBuilder().build().getClass()).isSameAs(eventOneClass);

            List<String> expectedLocations = Arrays.asList("Kind=HEADER", "Count=HEADER", "When=HEADER", "Data=PAYLOAD");
            assertThat(locations(((SdkPojo) eventOne).sdkFields())).isEqualTo(expectedLocations);
            assertThat(((SdkPojo) eventOne).sdkFieldNameToField()).containsOnlyKeys("Kind", "Count", "When", "Data");
            Object copyBuilder = eventOneClass.getMethod("toBuilder").invoke(eventOne);
            assertThat(locations(((SdkPojo) copyBuilder).sdkFields())).isEqualTo(expectedLocations);
            assertThat(((SdkPojo) copyBuilder).sdkFieldNameToField()).containsOnlyKeys("Kind", "Count", "When", "Data");

            Object eventTwo = ((SdkBuilder<?, ?>) unionEventBuilder(loader, "eventTwoBuilder")).build();
            assertThat(eventTwo.getClass().getName()).isEqualTo(PACKAGE + ".thingstream.DefaultEventTwo");
            assertThat(locations(((SdkPojo) eventTwo).sdkFields())).containsExactly("Name=PAYLOAD", "Size=PAYLOAD");

            assertStreamHoldersLeaveTheStreamOut(loader);
        }
    }

    @Test
    void legacyEventScheme_eventModelPackage_compilesAndTheEventClassesUseSchemaSerde() throws Exception {
        try (URLClassLoader loader = RuntimeCompiler.classLoader(
            ModelPackageCompiler.compile(legacyEventSchemeModel, legacyEventSchemeCodegen, dir))) {
            Class<?> eventOneClass = loader.loadClass(PACKAGE + ".EventOne");
            Schema eventOneSchema = (Schema) eventOneClass.getField("SCHEMA").get(null);

            ShapeBuilder<?> builder = (ShapeBuilder<?>) unionEventBuilder(loader, "eventOneBuilder");
            builder.setMemberValue(eventOneSchema.member("Kind"), "k");
            SerializableStruct eventOne = (SerializableStruct) builder.build();
            assertThat(eventOne.getClass()).isSameAs(eventOneClass);
            assertThat((String) eventOne.getMemberValue(eventOneSchema.member("Kind"))).isEqualTo("k");
            assertThat(locations(((SdkPojo) eventOne).sdkFields()))
                .containsExactly("Kind=HEADER", "Count=HEADER", "When=HEADER", "Data=PAYLOAD");

            assertStreamHoldersLeaveTheStreamOut(loader);
        }
    }

    /**
     * The request and response classes keep the event stream member in their schemas, where the client protocols find
     * it, but neither hold it nor derive an {@code SdkField} for it.
     */
    private static void assertStreamHoldersLeaveTheStreamOut(URLClassLoader loader) throws Exception {
        for (String holder : new String[] {"StreamThingsRequest", "StreamThingsResponse"}) {
            Class<?> type = loader.loadClass(PACKAGE + "." + holder);
            Schema schema = (Schema) type.getField("SCHEMA").get(null);
            assertThat(schema.members().stream().map(Schema::memberName).collect(Collectors.toList())).as(holder)
                .containsExactly(holder.endsWith("Request") ? "Name" : "Id", "Events");
            Object instance = ((SdkBuilder<?, ?>) type.getMethod("builder").invoke(null)).build();
            assertThat((Object) ((SerializableStruct) instance).getMemberValue(schema.member("Events"))).as(holder)
                .isNull();
            assertThat(((SdkPojo) instance).sdkFields().stream().map(SdkField::memberName).collect(Collectors.toList()))
                .as(holder)
                .containsExactly(holder.endsWith("Request") ? "Name" : "Id");
        }
    }

    private static Object unionEventBuilder(URLClassLoader loader, String builderMethod) throws Exception {
        return loader.loadClass(PACKAGE + ".ThingStream").getMethod(builderMethod).invoke(null);
    }

    private static ClassSpec eventSpec(IntermediateModel model, String simpleName) {
        return ModelPackageCompiler.eventStreamSpecs(model).stream()
                                   .filter(s -> s.className().simpleName().equals(simpleName))
                                   .findFirst()
                                   .orElseThrow(() -> new AssertionError(simpleName));
    }

    @Test
    void generatedModelPackage_compilesAndImplementsSchemaSerde() throws Exception {
        try (URLClassLoader loader = RuntimeCompiler.classLoader(compileModelPackage())) {
            Class<?> thingClass = loader.loadClass(PACKAGE + ".Thing");
            Class<?> requestClass = loader.loadClass(PACKAGE + ".GetThingRequest");
            Class<?> colorClass = loader.loadClass(PACKAGE + ".Color");

            Schema thingSchema = (Schema) thingClass.getField("SCHEMA").get(null);
            assertThat(thingSchema.shapeClass()).isSameAs(thingClass);
            assertThat(SerializableStruct.class).isAssignableFrom(thingClass);

            // Build a Thing through the schema builder and setMemberValue.
            ShapeBuilder<?> thingBuilder = thingSchema.shapeBuilder();
            thingBuilder.setMemberValue(thingSchema.member("Name"), "n");
            thingBuilder.setMemberValue(thingSchema.member("Secret"), "s");
            thingBuilder.setMemberValue(thingSchema.member("Count"), 3L);
            SerializableStruct thing = (SerializableStruct) thingBuilder.build();
            assertThat((String) thing.getMemberValue(thingSchema.member("Name"))).isEqualTo("n");
            assertThat((Long) thing.getMemberValue(thingSchema.member("Count"))).isEqualTo(3L);
            assertThat((Object) thing.getMemberValue(thingSchema.member("Enabled"))).isNull();
            assertThat(thing.toString()).isEqualTo("Thing(Name=n, Secret=*** Sensitive Data Redacted ***, Count=3)");
            assertThatThrownBy(() -> thing.getMemberValue(Schema.createString(
                software.amazon.awssdk.schema.ShapeId.from("demo#Other"))))
                .isInstanceOf(IllegalArgumentException.class);

            // serializeMembers writes set members once, in member order; unset lists are not written.
            List<String> written = new ArrayList<>();
            thing.serializeMembers(new SpecificShapeSerializer() {
                @Override
                public void writeString(Schema schema, String value) {
                    written.add(schema.memberName() + "=" + value);
                }

                @Override
                public void writeLong(Schema schema, long value) {
                    written.add(schema.memberName() + "=" + value);
                }
            });
            assertThat(written).containsExactly("Name=n", "Secret=s", "Count=3");

            // A request built with its public builder; toString and sdkFields match the previous generator.
            Method builderMethod = requestClass.getMethod("builder");
            Class<?> builderType = builderMethod.getReturnType();
            Object requestBuilder = builderMethod.invoke(null);
            invoke(builderType, requestBuilder, "id", String.class, "i-1");
            invoke(builderType, requestBuilder, "token", String.class, "t");
            invoke(builderType, requestBuilder, "names", java.util.Collection.class, Arrays.asList("a", "b"));
            invoke(builderType, requestBuilder, "color", String.class, "RED");
            invoke(builderType, requestBuilder, "when", Instant.class, Instant.EPOCH);
            SdkBytes data = SdkBytes.fromUtf8String("hi");
            invoke(builderType, requestBuilder, "data", SdkBytes.class, data);
            Object request = ((SdkBuilder<?, ?>) requestBuilder).build();
            assertThat(request.toString())
                .isEqualTo("GetThingRequest(Id=i-1, Token=t, Names=[a, b], Color=RED, When=1970-01-01T00:00:00Z, "
                           + "Data=SdkBytes(bytes=0x6869))");

            // The blob member reaches writeBlob(Schema, byte[]) as the SdkBytes array itself, not a copy or a
            // ByteBuffer (SpecificShapeSerializer rejects the ByteBuffer write).
            List<byte[]> blobs = new ArrayList<>();
            ((SerializableStruct) request).serializeMembers(new SpecificShapeSerializer() {
                @Override
                public void writeString(Schema schema, String value) {
                }

                @Override
                public <T> void writeList(Schema schema, T listState, int size, BiConsumer<T, ShapeSerializer> consumer) {
                }

                @Override
                public void writeTimestamp(Schema schema, Instant value) {
                }

                @Override
                public void writeBlob(Schema schema, byte[] value) {
                    blobs.add(value);
                }
            });
            assertThat(blobs).hasSize(1);
            assertThat(blobs.get(0)).isSameAs(data.asByteArrayUnsafe());

            List<SdkField<?>> fields = ((SdkPojo) request).sdkFields();
            assertThat(fields.stream().map(SdkField::memberName).collect(Collectors.toList()))
                .containsExactly("Id", "Token", "Version", "Tags", "Names", "Color", "When", "Data", "Nested");
            assertThat(fields.get(0).getRequiredTrait(LocationTrait.class).location()).isEqualTo(MarshallLocation.PATH);
            assertThat(fields.get(1).getRequiredTrait(LocationTrait.class).locationName()).isEqualTo("x-token");
            assertThat(fields.get(6).getRequiredTrait(LocationTrait.class).locationName()).isEqualTo("when");
            assertThat(fields.get(4).getValueOrDefault(request)).isEqualTo(Arrays.asList("a", "b"));

            // A class with a sensitive collection keeps the previous toString, which redacts the unset collection.
            Class<?> responseClass = loader.loadClass(PACKAGE + ".GetThingResponse");
            Method responseBuilder = responseClass.getMethod("builder");
            Object emptyResponse = responseBuilder.getReturnType().getMethod("build")
                                                  .invoke(responseBuilder.invoke(null));
            assertThat(emptyResponse.toString())
                .isEqualTo("GetThingResponse(SecretNames=*** Sensitive Data Redacted ***)");

            // Enums implement SmithyEnum.
            SmithyEnum red = (SmithyEnum) colorClass.getMethod("fromValue", String.class).invoke(null, "RED");
            assertThat(red.getValue()).isEqualTo("RED");
            assertThat(red.sdkSchema()).isSameAs(colorClass.getField("SCHEMA").get(null));

            assertUnitUnionMember(loader);
        }
    }

    /**
     * The code generator decides a class's role from its shape type, and {@code SdkFieldsFromSchema.settingsFor} from
     * the compiled class's supertypes at run time; the two meet only here. For every generated model class and its
     * {@code BuilderImpl}, the locations of the inherited {@code sdkFields()} are those the shape type gives: request
     * bindings for a request, response bindings for a response or exception, and payload only for any other shape.
     */
    @Test
    void sdkFieldsRole_matchesTheShapeTypeOfEveryClassAndBuilder() throws Exception {
        try (URLClassLoader loader = RuntimeCompiler.classLoader(compileModelPackage())) {
            Map<String, List<String>> checked = new TreeMap<>();
            for (ShapeModel shape : model.getShapes().values()) {
                HttpBindingMode role = roleOf(shape.getShapeType());
                if (role == null) {
                    continue;
                }
                Class<?> type = loader.loadClass(PACKAGE + "." + shape.getShapeName());
                Schema schema = (Schema) type.getField("SCHEMA").get(null);
                List<String> expected = locations(SdkFieldsFromSchema.builder().httpBindings(role).build().fields(schema));
                ShapeBuilder<?> builder = schema.shapeBuilder();
                assertThat(builder.getClass().getSimpleName()).isEqualTo("BuilderImpl");
                assertThat(locations(((SdkPojo) builder).sdkFields())).as(shape.getShapeName() + ".BuilderImpl")
                                                                      .isEqualTo(expected);
                assertThat(locations(((SdkPojo) builder.build()).sdkFields())).as(shape.getShapeName())
                                                                              .isEqualTo(expected);
                checked.put(shape.getShapeName(), expected);
            }

            // Each role is present and visible in the locations.
            assertThat(checked).containsOnlyKeys("GetThingRequest", "GetThingResponse", "DeleteThingRequest",
                                                 "DeleteThingResponse", "Thing", "Choice", "Unit",
                                                 "ThingNotFoundException");
            assertThat(checked.get("GetThingRequest")).contains("Id=PATH", "Token=HEADER", "Version=QUERY_PARAM");
            assertThat(checked.get("GetThingResponse")).contains("Count=HEADER");
            assertThat(checked.get("Thing")).allMatch(location -> location.endsWith("=PAYLOAD"));
        }
    }

    /**
     * The schema-driven {@code hashCode} and {@code equalsBySdkFields} ({@code SchemaEquality}) see a class's state only
     * through {@code getMemberValue} over {@code sdkSchema().members()}. For every generated model class that is not an
     * exception: the schema has one member per non-streaming member, {@code getMemberValue} of each member returns the
     * very object a declared instance field holds, those fields are all of the class's declared instance fields (except
     * a union's {@code type}, which follows the set member), and an instance with one member set is not equal to, and
     * does not hash like, the empty instance. A field that the walk does not reach would fail here instead of being
     * silently left out of {@code equals} and {@code hashCode}.
     */
    @Test
    void genericEquality_readsEveryMemberField() throws Exception {
        try (URLClassLoader loader = RuntimeCompiler.classLoader(compileModelPackage())) {
            Map<String, Set<String>> checked = new TreeMap<>();
            for (ShapeModel shape : model.getShapes().values()) {
                if (shape.getShapeType() == ShapeType.Exception || roleOf(shape.getShapeType()) == null) {
                    continue;
                }
                String name = shape.getShapeName();
                Class<?> type = loader.loadClass(PACKAGE + "." + name);
                assertThat(SerializableStruct.class).as(name).isAssignableFrom(type);
                Schema schema = (Schema) type.getField("SCHEMA").get(null);
                assertThat(schema.members()).as(name).hasSize(shape.getNonStreamingMembers().size());

                Set<String> expected = new TreeSet<>();
                for (Field field : type.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()
                        && !(shape.isUnion() && "type".equals(field.getName()))) {
                        expected.add(field.getName());
                    }
                }

                Object empty = schema.shapeBuilder().build();
                Set<String> read = new TreeSet<>();
                for (Schema member : schema.members()) {
                    SerializableStruct one = withOnlyMember(schema, member);
                    Object value = one.getMemberValue(member);
                    List<String> holders = new ArrayList<>();
                    for (Field field : type.getDeclaredFields()) {
                        if (!Modifier.isStatic(field.getModifiers()) && expected.contains(field.getName())) {
                            field.setAccessible(true);
                            if (field.get(one) == value) {
                                holders.add(field.getName());
                            }
                        }
                    }
                    String what = name + "." + member.memberName();
                    assertThat(holders).as(what + " is held by exactly one field").hasSize(1);
                    read.addAll(holders);

                    assertThat(one).as(what).isEqualTo(withOnlyMember(schema, member));
                    assertThat(one.hashCode()).as(what).isEqualTo(withOnlyMember(schema, member).hashCode());
                    assertThat(one).as(what).isNotEqualTo(empty);
                    assertThat(empty).as(what).isNotEqualTo(one);
                    assertThat(one.hashCode()).as(what).isNotEqualTo(empty.hashCode());
                }
                assertThat(read).as(name).isEqualTo(expected);
                checked.put(name, read);
            }

            assertThat(checked).containsOnlyKeys("GetThingRequest", "GetThingResponse", "DeleteThingRequest",
                                                 "DeleteThingResponse", "Thing", "Choice", "Unit");
            assertThat(checked.get("GetThingRequest")).hasSize(9);
            assertThat(checked.get("Choice")).containsExactly("nothing", "number", "text");
        }
    }

    /**
     * An instance of the class of {@code schema} with only {@code member} set, through
     * {@code ShapeBuilder.setMemberValue}, to a fresh demo value.
     */
    private static SerializableStruct withOnlyMember(Schema schema, Schema member) {
        ShapeBuilder<?> builder = schema.shapeBuilder();
        builder.setMemberValue(member, demoValue(member));
        return (SerializableStruct) builder.build();
    }

    /**
     * A new value for a member of the demo model, with a non-zero hash code. Fails on a member type the demo model does
     * not use yet.
     */
    private static Object demoValue(Schema member) {
        switch (member.type()) {
            case STRING:
            case ENUM:
                return "v-" + member.memberName();
            case INTEGER:
                return Integer.valueOf(1000 + member.memberIndex());
            case LONG:
                return Long.valueOf(1000L + member.memberIndex());
            case BOOLEAN:
                return Boolean.TRUE;
            case TIMESTAMP:
                return Instant.ofEpochSecond(1000L + member.memberIndex());
            case BLOB:
                return SdkBytes.fromUtf8String("b-" + member.memberName());
            case LIST:
                return Collections.singletonList(demoValue(member.memberTarget().listMember()));
            case MAP:
                return Collections.singletonMap("k", demoValue(member.memberTarget().mapValueMember()));
            case STRUCTURE:
            case UNION:
                Schema target = member.memberTarget();
                return target.members().isEmpty() ? target.shapeBuilder().build()
                                                  : withOnlyMember(target, target.members().get(0));
            default:
                throw new AssertionError("No demo value for " + member.type() + " member " + member.memberName());
        }
    }

    private static HttpBindingMode roleOf(ShapeType shapeType) {
        switch (shapeType) {
            case Request:
                return HttpBindingMode.REQUEST;
            case Response:
            case Exception:
                return HttpBindingMode.RESPONSE;
            case Model:
                return HttpBindingMode.NONE;
            default:
                return null;
        }
    }

    private static List<String> locations(List<SdkField<?>> fields) {
        return fields.stream()
                     .map(f -> f.memberName() + "=" + f.getRequiredTrait(LocationTrait.class).location())
                     .collect(Collectors.toList());
    }

    /**
     * A union member that targets {@code smithy.api#Unit} targets the generated {@code Unit} class's schema, which,
     * unlike {@code PreludeSchemas.UNIT}, builds a {@code Unit}: for schema deserializers and for the derived
     * {@code SdkField} constructor that the legacy unmarshallers call.
     */
    private static void assertUnitUnionMember(URLClassLoader loader) throws Exception {
        Class<?> unitClass = loader.loadClass(PACKAGE + ".Unit");
        Class<?> choiceClass = loader.loadClass(PACKAGE + ".Choice");
        Schema unitSchema = (Schema) unitClass.getField("SCHEMA").get(null);
        Schema choiceSchema = (Schema) choiceClass.getField("SCHEMA").get(null);
        assertThat(unitSchema.id().toString()).isEqualTo("smithy.api#Unit");
        assertThat(unitSchema.shapeClass()).isSameAs(unitClass);
        assertThat(choiceSchema.member("Nothing").memberTarget()).isSameAs(unitSchema);

        Object unit = unitSchema.shapeBuilder().build();
        assertThat(unit).isInstanceOf(unitClass);
        ShapeBuilder<?> choiceBuilder = choiceSchema.shapeBuilder();
        choiceBuilder.setMemberValue(choiceSchema.member("Nothing"), unit);
        SerializableStruct choice = (SerializableStruct) choiceBuilder.build();
        assertThat((Object) choice.getMemberValue(choiceSchema.member("Nothing"))).isSameAs(unit);
        assertThat(choice.toString()).isEqualTo("Choice(Nothing=Unit())");

        List<String> written = new ArrayList<>();
        choice.serializeMembers(new SpecificShapeSerializer() {
            @Override
            public void writeStruct(Schema schema, SerializableStruct struct) {
                written.add(schema.memberName() + "=" + struct.sdkSchema().id());
            }
        });
        assertThat(written).containsExactly("Nothing=smithy.api#Unit");

        SdkField<?> nothing = ((SdkPojo) choice).sdkFieldNameToField().get("Nothing");
        assertThat(((SdkBuilder<?, ?>) nothing.constructor().get()).build()).isInstanceOf(unitClass);
    }

    private static void invoke(Class<?> builderType, Object target, String name, Class<?> type, Object value)
        throws Exception {
        builderType.getMethod(name, type).invoke(target, value);
    }

    private Path compileModelPackage() {
        return ModelPackageCompiler.compile(model, codegen, dir);
    }
}
