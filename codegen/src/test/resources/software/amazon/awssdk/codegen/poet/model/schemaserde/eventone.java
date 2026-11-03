package software.amazon.awssdk.services.demo.model;

import java.io.Serializable;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.Mutable;
import software.amazon.awssdk.annotations.NotThreadSafe;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.schema.SchemaSerdeSupport;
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
import software.amazon.awssdk.schema.traits.EventHeaderTrait;
import software.amazon.awssdk.schema.traits.EventPayloadTrait;
import software.amazon.awssdk.utils.builder.CopyableBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;

/**
 */
@Generated("software.amazon.awssdk:codegen")
public class EventOne implements SdkPojo, Serializable, ToCopyableBuilder<EventOne.Builder, EventOne>, SerializableStruct, ThingStream {
  /**
   * The schema of this shape.
   */
  public static final Schema SCHEMA = Schema.structureBuilder(ShapeId.fromParts("demo", "EventOne"))
    .putMember("Kind", PreludeSchemas.STRING, EventHeaderTrait.INSTANCE)
    .putMember("Count", PreludeSchemas.INTEGER, EventHeaderTrait.INSTANCE)
    .putMember("When", PreludeSchemas.TIMESTAMP, EventHeaderTrait.INSTANCE)
    .putMember("Data", PreludeSchemas.BLOB, EventPayloadTrait.INSTANCE)
    .builderSupplier(EventOne::newShapeBuilder)
    .shapeClass(EventOne.class)
    .build();

  /**
   * Member {@code Kind}.
   */
  static final Schema M0 = SCHEMA.member("Kind");

  /**
   * Member {@code Count}.
   */
  static final Schema M1 = SCHEMA.member("Count");

  /**
   * Member {@code When}.
   */
  static final Schema M2 = SCHEMA.member("When");

  /**
   * Member {@code Data}.
   */
  static final Schema M3 = SCHEMA.member("Data");

  private static final long serialVersionUID = 1L;

  final String kind;

  final Integer count;

  final Instant when;

  final SdkBytes data;

  protected EventOne(BuilderImpl builder) {
    this.kind = builder.kind;
    this.count = builder.count;
    this.when = builder.when;
    this.data = builder.data;
  }

  /**
   * Returns the value of the Kind property for this object.
   * @return The value of the Kind property for this object.
   */
  public final String kind() {
    return kind;
  }

  /**
   * Returns the value of the Count property for this object.
   * @return The value of the Count property for this object.
   */
  public final Integer count() {
    return count;
  }

  /**
   * Returns the value of the When property for this object.
   * @return The value of the When property for this object.
   */
  public final Instant when() {
    return when;
  }

  /**
   * Returns the value of the Data property for this object.
   * @return The value of the Data property for this object.
   */
  public final SdkBytes data() {
    return data;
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
    hashCode = 31 * hashCode + Objects.hashCode(kind());
    hashCode = 31 * hashCode + Objects.hashCode(count());
    hashCode = 31 * hashCode + Objects.hashCode(when());
    hashCode = 31 * hashCode + Objects.hashCode(data());
    return hashCode;
  }

  @Override
  public final boolean equals(Object obj) {
    return equalsBySdkFields(obj);
  }

  @Override
  public final boolean equalsBySdkFields(Object obj) {
    if (this == obj) {
      return true;
    }
    if (obj == null) {
      return false;
    }
    if (!(obj instanceof EventOne)) {
      return false;
    }
    EventOne other = (EventOne) obj;
    return Objects.equals(kind(), other.kind()) && Objects.equals(count(), other.count())
        && Objects.equals(when(), other.when()) && Objects.equals(data(), other.data());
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
      case "Kind":return Optional.ofNullable(clazz.cast(kind()));
      case "Count":return Optional.ofNullable(clazz.cast(count()));
      case "When":return Optional.ofNullable(clazz.cast(when()));
      case "Data":return Optional.ofNullable(clazz.cast(data()));
      default:return Optional.empty();
    }
  }

  @Override
  public final EventOne copy(Consumer<? super Builder> modifier) {
    return ToCopyableBuilder.super.copy(modifier);
  }

  @Override
  public final List<SdkField<?>> sdkFields() {
    return SdkFieldsFromSchema.settingsFor(EventOne.class).fields(SCHEMA);
  }

  @Override
  public final Map<String, SdkField<?>> sdkFieldNameToField() {
    return SdkFieldsFromSchema.settingsFor(EventOne.class).fieldsByName(SCHEMA);
  }

  @Override
  public Schema sdkSchema() {
    return SCHEMA;
  }

  @Override
  public void serializeMembers(ShapeSerializer serializer) {
    if (this.kind != null) {
      serializer.writeString(M0, this.kind);
    }
    if (this.count != null) {
      serializer.writeInteger(M1, this.count);
    }
    if (this.when != null) {
      serializer.writeTimestamp(M2, this.when);
    }
    if (this.data != null) {
      serializer.writeBlob(M3, this.data.asByteArrayUnsafe());
    }
  }

  @Override
  @SuppressWarnings("unchecked")
  public <T> T getMemberValue(Schema member) {
    SchemaUtils.validateMemberOf(SCHEMA, member);
    switch (member.memberIndex()) {
      case 0:
        return (T) this.kind;
      case 1:
        return (T) this.count;
      case 2:
        return (T) this.when;
      case 3:
        return (T) this.data;
      default:
        throw SchemaUtils.notAMember(SCHEMA, member);
    }
  }

  static ShapeBuilder<EventOne> newShapeBuilder() {
    return new BuilderImpl();
  }

  /**
   * Calls the appropriate visit method depending on the subtype of {@link EventOne}.
   *
   * @param visitor Visitor to invoke.
   */
  @Override
  public void accept(StreamThingsResponseHandler.Visitor visitor) {
    throw new UnsupportedOperationException();
  }

  @Mutable
  @NotThreadSafe
  public interface Builder extends SdkPojo, CopyableBuilder<Builder, EventOne> {
    /**
     * Sets the value of the Kind property for this object.
     *
     * @param kind The new value for the Kind property for this object.
     * @return Returns a reference to this object so that method calls can be chained together.
     */
    Builder kind(String kind);

    /**
     * Sets the value of the Count property for this object.
     *
     * @param count The new value for the Count property for this object.
     * @return Returns a reference to this object so that method calls can be chained together.
     */
    Builder count(Integer count);

    /**
     * Sets the value of the When property for this object.
     *
     * @param when The new value for the When property for this object.
     * @return Returns a reference to this object so that method calls can be chained together.
     */
    Builder when(Instant when);

    /**
     * Sets the value of the Data property for this object.
     *
     * @param data The new value for the Data property for this object.
     * @return Returns a reference to this object so that method calls can be chained together.
     */
    Builder data(SdkBytes data);
  }

  protected static class BuilderImpl implements ShapeDeserializer.StructMemberConsumer<Object>, Builder, ShapeBuilder<EventOne> {
    String kind;

    Integer count;

    Instant when;

    SdkBytes data;

    protected BuilderImpl() {
    }

    protected BuilderImpl(EventOne model) {
      kind(model.kind);
      count(model.count);
      when(model.when);
      data(model.data);
    }

    public final String getKind() {
      return kind;
    }

    public final void setKind(String kind) {
      this.kind = kind;
    }

    @Override
    public final Builder kind(String kind) {
      this.kind = kind;
      return this;
    }

    public final Integer getCount() {
      return count;
    }

    public final void setCount(Integer count) {
      this.count = count;
    }

    @Override
    public final Builder count(Integer count) {
      this.count = count;
      return this;
    }

    public final Instant getWhen() {
      return when;
    }

    public final void setWhen(Instant when) {
      this.when = when;
    }

    @Override
    public final Builder when(Instant when) {
      this.when = when;
      return this;
    }

    public final ByteBuffer getData() {
      return data == null ? null : data.asByteBuffer();
    }

    public final void setData(ByteBuffer data) {
      data(data == null ? null : SdkBytes.fromByteBuffer(data));
    }

    @Override
    public final Builder data(SdkBytes data) {
      this.data = data;
      return this;
    }

    @Override
    public EventOne build() {
      return new EventOne(this);
    }

    @Override
    public List<SdkField<?>> sdkFields() {
      return SdkFieldsFromSchema.settingsFor(EventOne.class).fields(SCHEMA);
    }

    @Override
    public Map<String, SdkField<?>> sdkFieldNameToField() {
      return SdkFieldsFromSchema.settingsFor(EventOne.class).fieldsByName(SCHEMA);
    }

    @Override
    public Schema sdkSchema() {
      return SCHEMA;
    }

    @Override
    public ShapeBuilder<EventOne> deserialize(ShapeDeserializer deserializer) {
      deserializer.readStruct(SCHEMA, this, this);
      return this;
    }

    @Override
    public ShapeBuilder<EventOne> deserializeMember(ShapeDeserializer deserializer, Schema schema) {
      deserializer.readStruct(schema.assertMemberTargetIs(SCHEMA), this, this);
      return this;
    }

    @Override
    public void setMemberValue(Schema member, Object value) {
      SchemaUtils.validateMemberOf(SCHEMA, member);
      switch (member.memberIndex()) {
        case 0:
          kind((String) value);
          break;
        case 1:
          count((Integer) value);
          break;
        case 2:
          when((Instant) value);
          break;
        case 3:
          data((SdkBytes) value);
          break;
        default:
          throw SchemaUtils.notAMember(SCHEMA, member);
      }
    }

    @Override
    public void accept(Object state, Schema member, ShapeDeserializer deserializer) {
      switch (member.memberIndex()) {
        case 0:
          this.kind = deserializer.readString(member);
          break;
        case 1:
          this.count = deserializer.readInteger(member);
          break;
        case 2:
          this.when = deserializer.readTimestamp(member);
          break;
        case 3:
          this.data = SchemaSerdeSupport.toSdkBytes(deserializer.readBlob(member));
          break;
        default:
          break;
      }
    }
  }
}
