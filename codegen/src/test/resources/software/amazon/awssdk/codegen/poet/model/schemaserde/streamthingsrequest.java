package software.amazon.awssdk.services.demo.model;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.Mutable;
import software.amazon.awssdk.annotations.NotThreadSafe;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.schema.SdkFieldsFromSchema;
import software.amazon.awssdk.schema.PreludeSchemas;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SchemaUtils;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.serde.ShapeDeserializer;
import software.amazon.awssdk.schema.serde.ShapeSerializer;
import software.amazon.awssdk.schema.serde.ToStringSerializer;
import software.amazon.awssdk.schema.traits.HttpHeaderTrait;
import software.amazon.awssdk.schema.traits.HttpPayloadTrait;
import software.amazon.awssdk.utils.builder.CopyableBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;

/**
 */
@Generated("software.amazon.awssdk:codegen")
public final class StreamThingsRequest extends DemoRequest implements ToCopyableBuilder<StreamThingsRequest.Builder, StreamThingsRequest>, SerializableStruct {
  /**
   * The schema of this shape.
   */
  public static final Schema SCHEMA = Schema.structureBuilder(ShapeId.fromParts("demo", "StreamThingsRequest"))
    .putMember("Name", PreludeSchemas.STRING, new HttpHeaderTrait("x-name"))
    .putMember("Events", DemoSchemaHolders.H0.THING_STREAM, HttpPayloadTrait.INSTANCE)
    .builderSupplier(StreamThingsRequest::newShapeBuilder)
    .shapeClass(StreamThingsRequest.class)
    .build();

  /**
   * Member {@code Name}.
   */
  static final Schema M0 = SCHEMA.member("Name");

  /**
   * Member {@code Events}.
   */
  static final Schema M1 = SCHEMA.member("Events");

  final String name;

  StreamThingsRequest(BuilderImpl builder) {
    super(builder);
    this.name = builder.name;
  }

  /**
   * Returns the value of the Name property for this object.
   * @return The value of the Name property for this object.
   */
  public final String name() {
    return name;
  }

  @Override
  public Builder toBuilder() {
    return new BuilderImpl(this);
  }

  public static Builder builder() {
    return new BuilderImpl();
  }

  public static Class<? extends Builder> serializableBuilderClass() {
    return BuilderImpl.class;
  }

  @Override
  public final int hashCode() {
    int hashCode = 1;
    hashCode = 31 * hashCode + super.hashCode();
    hashCode = 31 * hashCode + Objects.hashCode(name());
    return hashCode;
  }

  @Override
  public final boolean equals(Object obj) {
    return super.equals(obj) && equalsBySdkFields(obj);
  }

  @Override
  public final boolean equalsBySdkFields(Object obj) {
    if (this == obj) {
      return true;
    }
    if (obj == null) {
      return false;
    }
    if (!(obj instanceof StreamThingsRequest)) {
      return false;
    }
    StreamThingsRequest other = (StreamThingsRequest) obj;
    return Objects.equals(name(), other.name());
  }

  /**
   * Returns a string representation of this object. This is useful for testing and debugging. Sensitive data will be redacted from this string using a placeholder value. 
   */
  @Override
  public final String toString() {
    return ToStringSerializer.serialize(this);
  }

  public final <T> Optional<T> getValueForField(String fieldName, Class<T> clazz) {
    switch (fieldName) {
      case "Name":return Optional.ofNullable(clazz.cast(name()));
      default:return Optional.empty();
    }
  }

  @Override
  public final List<SdkField<?>> sdkFields() {
    return SdkFieldsFromSchema.inheritedFields(this);
  }

  @Override
  public final Map<String, SdkField<?>> sdkFieldNameToField() {
    return SdkFieldsFromSchema.inheritedFieldsByName(this);
  }

  @Override
  public Schema sdkSchema() {
    return SCHEMA;
  }

  @Override
  public void serializeMembers(ShapeSerializer serializer) {
    if (this.name != null) {
      serializer.writeString(M0, this.name);
    }
  }

  @Override
  @SuppressWarnings("unchecked")
  public <T> T getMemberValue(Schema member) {
    SchemaUtils.validateMemberOf(SCHEMA, member);
    switch (member.memberIndex()) {
      case 0:
        return (T) this.name;
      case 1:
        return (T) null;
      default:
        throw SchemaUtils.notAMember(SCHEMA, member);
    }
  }

  static ShapeBuilder<StreamThingsRequest> newShapeBuilder() {
    return new BuilderImpl();
  }

  @Mutable
  @NotThreadSafe
  public interface Builder extends DemoRequest.Builder, SdkPojo, CopyableBuilder<Builder, StreamThingsRequest> {
    /**
     * Sets the value of the Name property for this object.
     *
     * @param name The new value for the Name property for this object.
     * @return Returns a reference to this object so that method calls can be chained together.
     */
    Builder name(String name);

    @Override
    Builder overrideConfiguration(AwsRequestOverrideConfiguration overrideConfiguration);

    @Override
    Builder overrideConfiguration(
        Consumer<AwsRequestOverrideConfiguration.Builder> builderConsumer);
  }

  static final class BuilderImpl extends DemoRequest.BuilderImpl implements ShapeDeserializer.StructMemberConsumer<Object>, Builder, ShapeBuilder<StreamThingsRequest> {
    String name;

    BuilderImpl() {
    }

    BuilderImpl(StreamThingsRequest model) {
      super(model);name(model.name);
    }

    public final String getName() {
      return name;
    }

    public final void setName(String name) {
      this.name = name;
    }

    @Override
    public final Builder name(String name) {
      this.name = name;
      return this;
    }

    @Override
    public Builder overrideConfiguration(AwsRequestOverrideConfiguration overrideConfiguration) {
      super.overrideConfiguration(overrideConfiguration);
      return this;
    }

    @Override
    public Builder overrideConfiguration(
        Consumer<AwsRequestOverrideConfiguration.Builder> builderConsumer) {
      super.overrideConfiguration(builderConsumer);
      return this;
    }

    @Override
    public StreamThingsRequest build() {
      return new StreamThingsRequest(this);
    }

    @Override
    public Schema sdkSchema() {
      return SCHEMA;
    }

    @Override
    public ShapeBuilder<StreamThingsRequest> deserialize(ShapeDeserializer deserializer) {
      deserializer.readStruct(SCHEMA, this, this);
      return this;
    }

    @Override
    public ShapeBuilder<StreamThingsRequest> deserializeMember(ShapeDeserializer deserializer,
        Schema schema) {
      deserializer.readStruct(schema.assertMemberTargetIs(SCHEMA), this, this);
      return this;
    }

    @Override
    public void setMemberValue(Schema member, Object value) {
      SchemaUtils.validateMemberOf(SCHEMA, member);
      switch (member.memberIndex()) {
        case 0:
          name((String) value);
          break;
        case 1:
          break;
        default:
          throw SchemaUtils.notAMember(SCHEMA, member);
      }
    }

    @Override
    public void accept(Object state, Schema member, ShapeDeserializer deserializer) {
      switch (member.memberIndex()) {
        case 0:
          this.name = deserializer.readString(member);
          break;
        case 1:
          deserializer.readBlob(member);
          break;
        default:
          break;
      }
    }
  }
}
