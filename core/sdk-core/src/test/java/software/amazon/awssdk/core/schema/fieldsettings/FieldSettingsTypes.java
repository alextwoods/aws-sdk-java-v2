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

package software.amazon.awssdk.core.schema.fieldsettings;

import java.util.Optional;
import software.amazon.awssdk.core.RequestOverrideConfiguration;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.exception.SdkServiceException;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.schema.PreludeSchemas;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.serde.ShapeDeserializer;
import software.amazon.awssdk.schema.serde.ShapeSerializer;
import software.amazon.awssdk.schema.traits.HttpHeaderTrait;
import software.amazon.awssdk.schema.traits.HttpQueryTrait;
import software.amazon.awssdk.schema.traits.HttpResponseCodeTrait;
import software.amazon.awssdk.schema.traits.JsonNameTrait;
import software.amazon.awssdk.schema.traits.RequiredTrait;

/**
 * Hand-written stand-ins for the generated classes of a model package, one per role: a plain structure, a request, a
 * response and a modeled exception, each with a builder. None overrides {@code sdkFields()} or
 * {@code sdkFieldNameToField()}, so they all inherit the fields that {@code SdkFieldsFromSchema} derives with this
 * package's settings. They share one schema with an HTTP header, query and response code member, so the role shows in
 * the derived locations.
 */
public final class FieldSettingsTypes {
    public static final Schema SCHEMA =
        Schema.structureBuilder(ShapeId.fromParts("test", "Settings"))
              .putMember("Plain", PreludeSchemas.STRING, new JsonNameTrait("plainJson"), RequiredTrait.INSTANCE)
              .putMember("Header", PreludeSchemas.STRING, new HttpHeaderTrait("x-header"))
              .putMember("Query", PreludeSchemas.STRING, new HttpQueryTrait("q"))
              .putMember("Status", PreludeSchemas.INTEGER, HttpResponseCodeTrait.INSTANCE)
              .build();

    private FieldSettingsTypes() {
    }

    public static final class Struct implements SerializableStruct, SdkPojo {
        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
        }

        @Override
        public <T> T getMemberValue(Schema member) {
            return null;
        }
    }

    public static final class StructBuilder implements ShapeBuilder<Struct>, SdkPojo {
        @Override
        public Struct build() {
            return new Struct();
        }

        @Override
        public ShapeBuilder<Struct> deserialize(ShapeDeserializer decoder) {
            return this;
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }
    }

    public static final class Request extends SdkRequest implements SerializableStruct {
        @Override
        public Optional<? extends RequestOverrideConfiguration> overrideConfiguration() {
            return Optional.empty();
        }

        @Override
        public RequestBuilder toBuilder() {
            return new RequestBuilder();
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
        }

        @Override
        public <T> T getMemberValue(Schema member) {
            return null;
        }
    }

    public static final class RequestBuilder implements SdkRequest.Builder, ShapeBuilder<Request>, SdkPojo {
        @Override
        public RequestOverrideConfiguration overrideConfiguration() {
            return null;
        }

        @Override
        public Request build() {
            return new Request();
        }

        @Override
        public ShapeBuilder<Request> deserialize(ShapeDeserializer decoder) {
            return this;
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }
    }

    public static final class Response extends SdkResponse implements SerializableStruct {
        Response(ResponseBuilder builder) {
            super(builder);
        }

        @Override
        public ResponseBuilder toBuilder() {
            return new ResponseBuilder();
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
        }

        @Override
        public <T> T getMemberValue(Schema member) {
            return null;
        }
    }

    public static final class ResponseBuilder implements SdkResponse.Builder, ShapeBuilder<Response>, SdkPojo {
        private SdkHttpResponse sdkHttpResponse;

        @Override
        public ResponseBuilder sdkHttpResponse(SdkHttpResponse sdkHttpResponse) {
            this.sdkHttpResponse = sdkHttpResponse;
            return this;
        }

        @Override
        public SdkHttpResponse sdkHttpResponse() {
            return sdkHttpResponse;
        }

        @Override
        public Response build() {
            return new Response(this);
        }

        @Override
        public ShapeBuilder<Response> deserialize(ShapeDeserializer decoder) {
            return this;
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }
    }

    public static final class ServiceError extends SdkServiceException implements SerializableStruct {
        private static final long serialVersionUID = 1L;

        ServiceError(ErrorBuilder builder) {
            super(builder);
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
        }

        @Override
        public <T> T getMemberValue(Schema member) {
            return null;
        }

        public static final class ErrorBuilder extends SdkServiceException.BuilderImpl implements ShapeBuilder<ServiceError> {
            public ErrorBuilder() {
            }

            @Override
            public ServiceError build() {
                return new ServiceError(this);
            }

            @Override
            public ShapeBuilder<ServiceError> deserialize(ShapeDeserializer decoder) {
                return this;
            }

            @Override
            public Schema sdkSchema() {
                return SCHEMA;
            }
        }
    }
}
