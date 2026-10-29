package software.amazon.awssdk.services.greedy.model;

import java.util.Arrays;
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
import software.amazon.awssdk.schema.traits.HttpLabelTrait;
import software.amazon.awssdk.schema.traits.HttpQueryTrait;
import software.amazon.awssdk.schema.traits.RequiredTrait;
import software.amazon.awssdk.utils.builder.CopyableBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;

/**
 */
@Generated("software.amazon.awssdk:codegen")
public final class GetObjectRequest extends GreedyRequest implements
        ToCopyableBuilder<GetObjectRequest.Builder, GetObjectRequest>, SerializableStruct {
    /**
     * The schema of this shape.
     */
    public static final Schema SCHEMA = Schema.structureBuilder(ShapeId.fromParts("greedy", "GetObjectRequest"))
            .putMember("Bucket", PreludeSchemas.STRING, HttpLabelTrait.INSTANCE, RequiredTrait.INSTANCE)
            .putMember("Key", PreludeSchemas.STRING, HttpLabelTrait.INSTANCE, RequiredTrait.INSTANCE)
            .putMember("Version", PreludeSchemas.STRING, new HttpQueryTrait("v"))
            .builderSupplier(GetObjectRequest::newShapeBuilder).shapeClass(GetObjectRequest.class).build();

    private static final Schema M_BUCKET = SCHEMA.member("Bucket");

    private static final Schema M_KEY = SCHEMA.member("Key");

    private static final Schema M_VERSION = SCHEMA.member("Version");

    /**
     * The request {@code sdkFields()} settings, with the members bound to a greedy URI label.
     */
    private static final SdkFieldsFromSchema GREEDY_SDK_FIELDS = GreedySharedSerde.REQUEST_SDK_FIELDS.toBuilder()
            .greedyLabels(Arrays.asList("Key")).build();

    private final String bucket;

    private final String key;

    private final String version;

    private GetObjectRequest(BuilderImpl builder) {
        super(builder);
        this.bucket = builder.bucket;
        this.key = builder.key;
        this.version = builder.version;
    }

    /**
     * Returns the value of the Bucket property for this object.
     * 
     * @return The value of the Bucket property for this object.
     */
    public final String bucket() {
        return bucket;
    }

    /**
     * Returns the value of the Key property for this object.
     * 
     * @return The value of the Key property for this object.
     */
    public final String key() {
        return key;
    }

    /**
     * Returns the value of the Version property for this object.
     * 
     * @return The value of the Version property for this object.
     */
    public final String version() {
        return version;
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
        hashCode = 31 * hashCode + Objects.hashCode(bucket());
        hashCode = 31 * hashCode + Objects.hashCode(key());
        hashCode = 31 * hashCode + Objects.hashCode(version());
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
        if (!(obj instanceof GetObjectRequest)) {
            return false;
        }
        GetObjectRequest other = (GetObjectRequest) obj;
        return Objects.equals(bucket(), other.bucket()) && Objects.equals(key(), other.key())
                && Objects.equals(version(), other.version());
    }

    /**
     * Returns a string representation of this object. This is useful for testing and debugging. Sensitive data will be
     * redacted from this string using a placeholder value.
     */
    @Override
    public final String toString() {
        return ToStringSerializer.serialize(this);
    }

    public final <T> Optional<T> getValueForField(String fieldName, Class<T> clazz) {
        switch (fieldName) {
        case "Bucket":
            return Optional.ofNullable(clazz.cast(bucket()));
        case "Key":
            return Optional.ofNullable(clazz.cast(key()));
        case "Version":
            return Optional.ofNullable(clazz.cast(version()));
        default:
            return Optional.empty();
        }
    }

    @Override
    public final List<SdkField<?>> sdkFields() {
        return GREEDY_SDK_FIELDS.fields(SCHEMA);
    }

    @Override
    public final Map<String, SdkField<?>> sdkFieldNameToField() {
        return GREEDY_SDK_FIELDS.fieldsByName(SCHEMA);
    }

    @Override
    public Schema sdkSchema() {
        return SCHEMA;
    }

    @Override
    public void serializeMembers(ShapeSerializer serializer) {
        if (this.bucket != null) {
            serializer.writeString(M_BUCKET, this.bucket);
        }
        if (this.key != null) {
            serializer.writeString(M_KEY, this.key);
        }
        if (this.version != null) {
            serializer.writeString(M_VERSION, this.version);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getMemberValue(Schema member) {
        switch (member.memberIndex()) {
        case 0:
            return (T) SchemaUtils.validateSameMember(M_BUCKET, member, this.bucket);
        case 1:
            return (T) SchemaUtils.validateSameMember(M_KEY, member, this.key);
        case 2:
            return (T) SchemaUtils.validateSameMember(M_VERSION, member, this.version);
        default:
            throw SchemaUtils.notAMember(SCHEMA, member);
        }
    }

    static ShapeBuilder<GetObjectRequest> newShapeBuilder() {
        return new BuilderImpl();
    }

    @Mutable
    @NotThreadSafe
    public interface Builder extends GreedyRequest.Builder, SdkPojo, CopyableBuilder<Builder, GetObjectRequest> {
        /**
         * Sets the value of the Bucket property for this object.
         *
         * @param bucket
         *        The new value for the Bucket property for this object.
         * @return Returns a reference to this object so that method calls can be chained together.
         */
        Builder bucket(String bucket);

        /**
         * Sets the value of the Key property for this object.
         *
         * @param key
         *        The new value for the Key property for this object.
         * @return Returns a reference to this object so that method calls can be chained together.
         */
        Builder key(String key);

        /**
         * Sets the value of the Version property for this object.
         *
         * @param version
         *        The new value for the Version property for this object.
         * @return Returns a reference to this object so that method calls can be chained together.
         */
        Builder version(String version);

        @Override
        Builder overrideConfiguration(AwsRequestOverrideConfiguration overrideConfiguration);

        @Override
        Builder overrideConfiguration(Consumer<AwsRequestOverrideConfiguration.Builder> builderConsumer);
    }

    static final class BuilderImpl extends GreedyRequest.BuilderImpl implements ShapeDeserializer.StructMemberConsumer<Object>,
            Builder, ShapeBuilder<GetObjectRequest> {
        String bucket;

        String key;

        String version;

        private BuilderImpl() {
        }

        private BuilderImpl(GetObjectRequest model) {
            super(model);
            bucket(model.bucket);
            key(model.key);
            version(model.version);
        }

        public final String getBucket() {
            return bucket;
        }

        public final void setBucket(String bucket) {
            this.bucket = bucket;
        }

        @Override
        public final Builder bucket(String bucket) {
            this.bucket = bucket;
            return this;
        }

        public final String getKey() {
            return key;
        }

        public final void setKey(String key) {
            this.key = key;
        }

        @Override
        public final Builder key(String key) {
            this.key = key;
            return this;
        }

        public final String getVersion() {
            return version;
        }

        public final void setVersion(String version) {
            this.version = version;
        }

        @Override
        public final Builder version(String version) {
            this.version = version;
            return this;
        }

        @Override
        public Builder overrideConfiguration(AwsRequestOverrideConfiguration overrideConfiguration) {
            super.overrideConfiguration(overrideConfiguration);
            return this;
        }

        @Override
        public Builder overrideConfiguration(Consumer<AwsRequestOverrideConfiguration.Builder> builderConsumer) {
            super.overrideConfiguration(builderConsumer);
            return this;
        }

        @Override
        public GetObjectRequest build() {
            return new GetObjectRequest(this);
        }

        @Override
        public List<SdkField<?>> sdkFields() {
            return GREEDY_SDK_FIELDS.fields(SCHEMA);
        }

        @Override
        public Map<String, SdkField<?>> sdkFieldNameToField() {
            return GREEDY_SDK_FIELDS.fieldsByName(SCHEMA);
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }

        @Override
        public ShapeBuilder<GetObjectRequest> deserialize(ShapeDeserializer deserializer) {
            deserializer.readStruct(SCHEMA, this, this);
            return this;
        }

        @Override
        public ShapeBuilder<GetObjectRequest> deserializeMember(ShapeDeserializer deserializer, Schema schema) {
            deserializer.readStruct(schema.assertMemberTargetIs(SCHEMA), this, this);
            return this;
        }

        @Override
        public void setMemberValue(Schema member, Object value) {
            switch (member.memberIndex()) {
            case 0:
                bucket((String) SchemaUtils.validateSameMember(M_BUCKET, member, value));
                break;
            case 1:
                key((String) SchemaUtils.validateSameMember(M_KEY, member, value));
                break;
            case 2:
                version((String) SchemaUtils.validateSameMember(M_VERSION, member, value));
                break;
            default:
                throw SchemaUtils.notAMember(SCHEMA, member);
            }
        }

        @Override
        public void accept(Object state, Schema member, ShapeDeserializer deserializer) {
            switch (member.memberIndex()) {
            case 0:
                this.bucket = deserializer.readString(member);
                break;
            case 1:
                this.key = deserializer.readString(member);
                break;
            case 2:
                this.version = deserializer.readString(member);
                break;
            default:
                break;
            }
        }
    }
}

