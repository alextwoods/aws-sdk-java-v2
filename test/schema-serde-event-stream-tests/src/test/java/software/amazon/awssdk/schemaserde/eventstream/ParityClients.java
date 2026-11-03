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

package software.amazon.awssdk.schemaserde.eventstream;

import static java.util.stream.Collectors.toList;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.AwsResponse;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.client.builder.SdkAsyncClientBuilder;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.auth.aws.scheme.AwsV4AuthScheme;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.http.auth.spi.signer.AsyncSignRequest;
import software.amazon.awssdk.http.auth.spi.signer.AsyncSignedRequest;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.http.auth.spi.signer.SignRequest;
import software.amazon.awssdk.http.auth.spi.signer.SignedRequest;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.identity.spi.IdentityProvider;
import software.amazon.awssdk.identity.spi.IdentityProviders;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.DefaultRetryStrategy;
import software.amazon.awssdk.services.legacyeventstreamjson.LegacyEventStreamJsonAsyncClient;
import software.amazon.awssdk.services.legacyeventstreamrestjson.LegacyEventStreamRestJsonAsyncClient;
import software.amazon.awssdk.services.legacyeventstreamrestxml.LegacyEventStreamRestXmlAsyncClient;
import software.amazon.awssdk.services.legacyeventstreamrpcv2cbor.LegacyEventStreamRpcV2CborAsyncClient;
import software.amazon.awssdk.services.schemaeventstreamjson.SchemaEventStreamJsonAsyncClient;
import software.amazon.awssdk.services.schemaeventstreamrestjson.SchemaEventStreamRestJsonAsyncClient;
import software.amazon.awssdk.services.schemaeventstreamrestxml.SchemaEventStreamRestXmlAsyncClient;
import software.amazon.awssdk.services.schemaeventstreamrpcv2cbor.SchemaEventStreamRpcV2CborAsyncClient;
import software.amazon.awssdk.utils.SdkAutoCloseable;

/**
 * The legacy and schema clients of one protocol, built alike so that their requests are comparable byte for byte:
 * fixed credentials, region and endpoint, no retries, and a SigV4 auth scheme whose signer fixes the
 * {@code amz-sdk-invocation-id} header and the {@link HttpSigner#SIGNING_CLOCK}. The event-stream frame signer takes
 * the same clock for the {@code :date} header of each signed envelope, so the whole signed body is deterministic.
 *
 * <p>The two copies of a model generate classes with the same simple names in different packages, so a
 * {@link ServiceCopy} drives either client through reflection: it builds requests and events from member values and
 * calls an operation by name.
 */
final class ParityClients implements SdkAutoCloseable {
    static final Instant SIGNING_INSTANT = Instant.parse("2024-11-01T12:00:00Z");
    static final String INVOCATION_ID = "00000000-0000-4000-8000-000000000000";
    private static final Clock SIGNING_CLOCK = Clock.fixed(SIGNING_INSTANT, ZoneOffset.UTC);
    private static final URI ENDPOINT = URI.create("http://localhost:8080");

    private final ServiceCopy legacy;
    private final ServiceCopy schema;

    private ParityClients(ServiceCopy legacy, ServiceCopy schema) {
        this.legacy = legacy;
        this.schema = schema;
    }

    static ParityClients create(WireProtocol protocol, SdkAsyncHttpClient http) {
        switch (protocol) {
            case REST_JSON:
                return new ParityClients(
                    copy(protocol.legacyServiceId(), LegacyEventStreamRestJsonAsyncClient.class,
                         build(LegacyEventStreamRestJsonAsyncClient.builder(), http)),
                    copy(protocol.schemaServiceId(), SchemaEventStreamRestJsonAsyncClient.class,
                         build(SchemaEventStreamRestJsonAsyncClient.builder(), http)));
            case REST_XML:
                return new ParityClients(
                    copy(protocol.legacyServiceId(), LegacyEventStreamRestXmlAsyncClient.class,
                         build(LegacyEventStreamRestXmlAsyncClient.builder(), http)),
                    copy(protocol.schemaServiceId(), SchemaEventStreamRestXmlAsyncClient.class,
                         build(SchemaEventStreamRestXmlAsyncClient.builder(), http)));
            case AWS_JSON:
                return new ParityClients(
                    copy(protocol.legacyServiceId(), LegacyEventStreamJsonAsyncClient.class,
                         build(LegacyEventStreamJsonAsyncClient.builder(), http)),
                    copy(protocol.schemaServiceId(), SchemaEventStreamJsonAsyncClient.class,
                         build(SchemaEventStreamJsonAsyncClient.builder(), http)));
            case RPC_V2_CBOR:
                return new ParityClients(
                    copy(protocol.legacyServiceId(), LegacyEventStreamRpcV2CborAsyncClient.class,
                         build(LegacyEventStreamRpcV2CborAsyncClient.builder(), http)),
                    copy(protocol.schemaServiceId(), SchemaEventStreamRpcV2CborAsyncClient.class,
                         build(SchemaEventStreamRpcV2CborAsyncClient.builder(), http)));
            default:
                throw new IllegalArgumentException(protocol.name());
        }
    }

    ServiceCopy legacy() {
        return legacy;
    }

    ServiceCopy schema() {
        return schema;
    }

    @Override
    public void close() {
        legacy.client.close();
        schema.client.close();
    }

    private static <B extends AwsClientBuilder<B, C> & SdkAsyncClientBuilder<B, C>, C> C build(B builder,
                                                                                              SdkAsyncHttpClient http) {
        return builder.httpClient(http)
                      .endpointOverride(ENDPOINT)
                      .region(Region.US_WEST_2)
                      .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("akid", "skid")))
                      .overrideConfiguration(o -> o.retryStrategy(DefaultRetryStrategy.doNotRetry()))
                      .putAuthScheme(new FixedSigV4AuthScheme())
                      .build();
    }

    /**
     * SigV4, with the signing clock fixed and the {@code amz-sdk-invocation-id} header replaced just before signing:
     * the pipeline sets a random one after the request interceptors run, and a custom header from the override
     * configuration is added to it rather than replacing it.
     */
    private static final class FixedSigV4AuthScheme implements AwsV4AuthScheme {
        private final AwsV4AuthScheme delegate = AwsV4AuthScheme.create();

        @Override
        public String schemeId() {
            return delegate.schemeId();
        }

        @Override
        public IdentityProvider<AwsCredentialsIdentity> identityProvider(IdentityProviders providers) {
            return delegate.identityProvider(providers);
        }

        @Override
        public AwsV4HttpSigner signer() {
            AwsV4HttpSigner signer = delegate.signer();
            return new AwsV4HttpSigner() {
                @Override
                public SignedRequest sign(SignRequest<? extends AwsCredentialsIdentity> request) {
                    return signer.sign(fixed(request));
                }

                @Override
                public CompletableFuture<AsyncSignedRequest> signAsync(
                    AsyncSignRequest<? extends AwsCredentialsIdentity> request) {
                    return signer.signAsync(fixed(request));
                }
            };
        }

        private static <T extends AwsCredentialsIdentity> SignRequest<T> fixed(SignRequest<T> request) {
            return request.copy(r -> r.request(fixed(request.request()))
                                      .putProperty(HttpSigner.SIGNING_CLOCK, SIGNING_CLOCK));
        }

        private static <T extends AwsCredentialsIdentity> AsyncSignRequest<T> fixed(AsyncSignRequest<T> request) {
            return request.copy(r -> r.request(fixed(request.request()))
                                      .putProperty(HttpSigner.SIGNING_CLOCK, SIGNING_CLOCK));
        }

        private static SdkHttpRequest fixed(SdkHttpRequest request) {
            return request.toBuilder().putHeader("amz-sdk-invocation-id", INVOCATION_ID).build();
        }
    }

    private static ServiceCopy copy(String serviceId, Class<?> clientInterface, Object client) {
        return new ServiceCopy(serviceId, clientInterface, (SdkAutoCloseable) client);
    }

    /**
     * One generated client and its model package, driven by reflection.
     */
    static final class ServiceCopy {
        private final String serviceId;
        private final Class<?> clientInterface;
        private final String modelPackage;
        private final SdkAutoCloseable client;

        private ServiceCopy(String serviceId, Class<?> clientInterface, SdkAutoCloseable client) {
            this.serviceId = serviceId;
            this.clientInterface = clientInterface;
            this.modelPackage = clientInterface.getPackage().getName() + ".model";
            this.client = client;
        }

        String serviceId() {
            return serviceId;
        }

        /**
         * Builds {@code <Operation>Request} with the given member values (C2J member names).
         */
        Object request(String operation, Map<String, Object> members) {
            Object builder = invokeStatic(modelClass(operation + "Request"), "builder");
            return build(builder, members);
        }

        /**
         * Builds the event of the input union member with the given member values (C2J member names); a value that
         * is a {@link Map} is a nested structure.
         */
        Object inputEvent(String unionMember, Map<String, Object> values) {
            Object builder = invokeStatic(modelClass("InputEvents"), lowerCamel(unionMember) + "Builder");
            return build(builder, values);
        }

        /**
         * An implementation of the input union interface that is not one of its generated event classes.
         */
        Object unregisteredInputEvent() {
            Class<?> union = modelClass("InputEvents");
            return Proxy.newProxyInstance(union.getClassLoader(), new Class<?>[] {union}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "toString":
                        return "UnregisteredEvent";
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    case "equals":
                        return proxy == args[0];
                    default:
                        throw new UnsupportedOperationException(method.toString());
                }
            });
        }

        Object unknownOutputEvent() {
            try {
                return modelClass("OutputEvents").getField("UNKNOWN").get(null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        /**
         * Calls the operation: with the request, the event publisher if it has an input stream, and a response handler
         * that records into {@code recorder} if it has an output stream.
         */
        CompletableFuture<?> call(WireProtocol protocol, String operation, Object request, Publisher<?> events,
                                  ResponseRecorder recorder) {
            List<Object> args = new ArrayList<>();
            args.add(request);
            if (protocol.hasInputStream(operation)) {
                args.add(events);
            }
            if (protocol.hasOutputStream(operation)) {
                args.add(recorder.as(modelClass(operation + "ResponseHandler")));
            }
            Method method = clientMethod(lowerCamel(operation), request.getClass(), args.size());
            return (CompletableFuture<?>) invoke(method, client, args.toArray());
        }

        /**
         * A comparable form of a model value: a structure, event or exception as its class simple name, event type
         * and member values by C2J member name; the unknown event as {@code UNKNOWN}; bytes as base64. The service ID
         * of the copy is replaced by {@code <Service>} in names and messages.
         */
        Object describe(Object value) {
            if (value == null) {
                return null;
            }
            if (value == unknownOutputEvent()) {
                return "UNKNOWN";
            }
            if (value instanceof SdkPojo) {
                Map<String, Object> described = new LinkedHashMap<>();
                described.put("@class", normalize(value.getClass().getSimpleName()));
                Method eventType = publicMethod(value.getClass(), "sdkEventType");
                if (eventType != null) {
                    described.put("@eventType", String.valueOf(invoke(eventType, value)));
                }
                for (SdkField<?> field : ((SdkPojo) value).sdkFields()) {
                    described.put(field.memberName(), describe(field.getValueOrDefault(value)));
                }
                return described;
            }
            if (value instanceof SdkBytes) {
                return "bytes:" + Base64.getEncoder().encodeToString(((SdkBytes) value).asByteArray());
            }
            if (value instanceof List) {
                return ((List<?>) value).stream().map(this::describe).collect(toList());
            }
            return value;
        }

        /**
         * {@link #describe} of an operation output, with its request ID and HTTP response.
         */
        Object describeResponse(Object response) {
            if (response == null) {
                return null;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> described = (Map<String, Object>) describe(response);
            described.put("@requestId", ((AwsResponse) response).responseMetadata().requestId());
            described.put("@sdkHttpResponse", describe(((SdkResponse) response).sdkHttpResponse()));
            return described;
        }

        /**
         * A comparable form of a failure, without the {@link CompletionException} and {@link ExecutionException}
         * wrappers: class simple name and message, the service exception fields and every {@link AwsErrorDetails}
         * field, the modeled members, and the cause.
         */
        Map<String, Object> describeThrowable(Throwable throwable) {
            Throwable t = unwrap(throwable);
            Map<String, Object> described = new LinkedHashMap<>();
            described.put("@class", normalize(t.getClass().getSimpleName()));
            described.put("message", normalize(t.getMessage()));
            if (t instanceof AwsServiceException) {
                AwsServiceException e = (AwsServiceException) t;
                described.put("statusCode", e.statusCode());
                described.put("requestId", e.requestId());
                described.put("extendedRequestId", e.extendedRequestId());
                AwsErrorDetails details = e.awsErrorDetails();
                if (details != null) {
                    described.put("errorCode", details.errorCode());
                    described.put("errorMessage", details.errorMessage());
                    described.put("serviceName", normalize(details.serviceName()));
                    described.put("rawResponse", details.rawResponse() == null
                                                 ? null : describe(details.rawResponse()));
                    described.put("sdkHttpResponse", describe(details.sdkHttpResponse()));
                }
                if (t instanceof SdkPojo) {
                    for (SdkField<?> field : ((SdkPojo) t).sdkFields()) {
                        described.put("member " + field.memberName(), describe(field.getValueOrDefault(t)));
                    }
                }
            }
            if (t.getCause() != null && t.getCause() != t) {
                described.put("cause", describeThrowable(t.getCause()));
            }
            return described;
        }

        private Map<String, Object> describe(SdkHttpResponse response) {
            if (response == null) {
                return null;
            }
            Map<String, Object> described = new LinkedHashMap<>();
            described.put("statusCode", response.statusCode());
            described.put("headers", new TreeMap<>(response.headers()));
            return described;
        }

        String normalize(String text) {
            return text == null ? null : text.replace(serviceId, "<Service>");
        }

        private Class<?> modelClass(String simpleName) {
            try {
                return Class.forName(modelPackage + "." + simpleName);
            } catch (ClassNotFoundException e) {
                throw new IllegalArgumentException("No class " + simpleName + " in " + modelPackage, e);
            }
        }

        private Method clientMethod(String name, Class<?> requestClass, int parameterCount) {
            for (Method method : clientInterface.getMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == parameterCount
                    && method.getParameterTypes()[0] == requestClass) {
                    return method;
                }
            }
            throw new IllegalArgumentException("No method " + name + "(" + requestClass.getSimpleName() + ", ...) with "
                                               + parameterCount + " parameters on " + clientInterface.getName());
        }

        private static Object build(Object builder, Map<String, Object> values) {
            values.forEach((member, value) -> set(builder, lowerCamel(member), value));
            return invoke(publicMethod(builder.getClass(), "build"), builder);
        }

        private static void set(Object builder, String setter, Object value) {
            for (Method method : builder.getClass().getMethods()) {
                if (!method.getName().equals(setter) || method.getParameterCount() != 1) {
                    continue;
                }
                Class<?> type = method.getParameterTypes()[0];
                if (type == Consumer.class) {
                    continue;
                }
                if (value instanceof Map && hasStaticBuilder(type)) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> members = (Map<String, Object>) value;
                    invoke(method, builder, build(invokeStatic(type, "builder"), members));
                    return;
                }
                if (boxed(type).isInstance(value)) {
                    invoke(method, builder, value);
                    return;
                }
            }
            throw new IllegalArgumentException("No setter " + setter + " for " + value + " on " + builder.getClass());
        }

        private static boolean hasStaticBuilder(Class<?> type) {
            Method builder = publicMethod(type, "builder");
            return builder != null && Modifier.isStatic(builder.getModifiers());
        }

        private static Class<?> boxed(Class<?> type) {
            if (type == int.class) {
                return Integer.class;
            }
            if (type == long.class) {
                return Long.class;
            }
            if (type == boolean.class) {
                return Boolean.class;
            }
            return type;
        }

        private static Method publicMethod(Class<?> type, String name) {
            for (Method method : type.getMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == 0) {
                    return method;
                }
            }
            return null;
        }

        private static Object invokeStatic(Class<?> type, String name) {
            Method method = publicMethod(type, name);
            if (method == null) {
                throw new IllegalArgumentException("No method " + name + "() on " + type.getName());
            }
            return invoke(method, null);
        }

        private static Object invoke(Method method, Object target, Object... args) {
            try {
                method.setAccessible(true);
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof RuntimeException) {
                    throw (RuntimeException) e.getCause();
                }
                throw new IllegalStateException(e.getCause());
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        private static String lowerCamel(String name) {
            return name.substring(0, 1).toLowerCase(Locale.ENGLISH) + name.substring(1);
        }
    }

    static Throwable unwrap(Throwable t) {
        Throwable current = t;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
               && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
