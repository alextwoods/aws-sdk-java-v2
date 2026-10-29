package test.ops.model;

import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.ApiService;
import software.amazon.awssdk.schema.PreludeSchemas;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.SimpleApiOperation;
import software.amazon.awssdk.schema.serde.ErrorRegistry;
import test.ops.internal.OpsServiceSchemas;

/**
 * The operations of the ops.test#OpsService service and its error registry, shared by the sync and async clients.
 */
@Generated("software.amazon.awssdk:codegen")
@SdkInternalApi
public final class OpsOperations {
    static final String NS = "ops.test";

    static final ShapeId ITEM_MISSING = ShapeId.fromParts(NS, "ItemMissing");

    static final ShapeId MEMBER_ERROR = ShapeId.fromParts(NS, "MemberError");

    static final ShapeId OTHER_MISSING = ShapeId.fromParts(NS, "OtherMissing");

    static final ShapeId SERVER_FAULT = ShapeId.fromParts(NS, "ServerFault");

    static final ShapeId SIGV4 = ShapeId.fromParts("aws.auth", "sigv4");

    static final ShapeId HTTP_BEARER_AUTH = ShapeId.fromParts("smithy.api", "httpBearerAuth");

    static final ShapeId NO_AUTH = ShapeId.fromParts("smithy.api", "noAuth");

    /**
     * The OpsService service.
     */
    public static final ApiService SERVICE = () -> OpsServiceSchemas.SERVICE;

    /**
     * The service's error registry: every modeled error of the service, by shape ID, and the custom codes of its
     * {@code awsQueryError} errors.
     */
    public static final ErrorRegistry ERROR_REGISTRY = ErrorRegistry.builder()
            .putLazyType(ITEM_MISSING, () -> OpsSchemaHolders.H4.ITEM_MISSING)
            .errorCode("Missing", ITEM_MISSING)
            .putLazyType(MEMBER_ERROR, () -> OpsSchemaHolders.H1.MEMBER_ERROR)
            .putLazyType(OTHER_MISSING, () -> OpsSchemaHolders.H6.OTHER_MISSING)
            .putLazyType(SERVER_FAULT, () -> OpsSchemaHolders.H8.SERVER_FAULT)
            .build();

    private static volatile ApiOperation<SerializableStruct, SerializableStruct> GET_ITEM;

    private static volatile ApiOperation<SerializableStruct, SerializableStruct> PING;

    private static volatile ApiOperation<SerializableStruct, SerializableStruct> PUT_ITEM;

    private static volatile ApiOperation<SerializableStruct, SerializableStruct> SIGNED_ONLY;

    private OpsOperations() {
    }

    /**
     * @return the GetItem operation, built on first use
     */
    public static ApiOperation<SerializableStruct, SerializableStruct> getItem() {
        ApiOperation<SerializableStruct, SerializableStruct> op = GET_ITEM;
        if (op == null) {
            synchronized (OpsOperations.class) {
                op = GET_ITEM;
                if (op == null) {
                    op = SimpleApiOperation.<SerializableStruct, SerializableStruct> builder()
                            .schema(Schema.createOperation(ShapeId.fromParts("ops.test", "GetItem")))
                            .inputSchema(OpsSchemaHolders.H0.GET_ITEM_INPUT)
                            .outputSchema(OpsSchemaHolders.H3.GET_ITEM_OUTPUT)
                            .errorIds(OTHER_MISSING, ITEM_MISSING, SERVER_FAULT)
                            .errorRegistry(ERROR_REGISTRY)
                            .effectiveAuthSchemes(SIGV4, HTTP_BEARER_AUTH)
                            .service(SERVICE)
                            .build();
                    GET_ITEM = op;
                }
            }
        }
        return op;
    }

    /**
     * @return the Ping operation, built on first use
     */
    public static ApiOperation<SerializableStruct, SerializableStruct> ping() {
        ApiOperation<SerializableStruct, SerializableStruct> op = PING;
        if (op == null) {
            synchronized (OpsOperations.class) {
                op = PING;
                if (op == null) {
                    op = SimpleApiOperation.<SerializableStruct, SerializableStruct> builder()
                            .schema(Schema.createOperation(ShapeId.fromParts("ops.test", "Ping")))
                            .inputSchema(PreludeSchemas.UNIT)
                            .outputSchema(PreludeSchemas.UNIT)
                            .errorIds(SERVER_FAULT)
                            .errorRegistry(ERROR_REGISTRY)
                            .effectiveAuthSchemes(NO_AUTH)
                            .service(SERVICE)
                            .build();
                    PING = op;
                }
            }
        }
        return op;
    }

    /**
     * @return the PutItem operation, built on first use
     */
    public static ApiOperation<SerializableStruct, SerializableStruct> putItem() {
        ApiOperation<SerializableStruct, SerializableStruct> op = PUT_ITEM;
        if (op == null) {
            synchronized (OpsOperations.class) {
                op = PUT_ITEM;
                if (op == null) {
                    op = SimpleApiOperation.<SerializableStruct, SerializableStruct> builder()
                            .schema(Schema.createOperation(ShapeId.fromParts("ops.test", "PutItem")))
                            .inputSchema(OpsSchemaHolders.H7.PUT_ITEM_INPUT)
                            .outputSchema(PreludeSchemas.UNIT)
                            .errorIds(SERVER_FAULT)
                            .errorRegistry(ERROR_REGISTRY)
                            .effectiveAuthSchemes(SIGV4, HTTP_BEARER_AUTH, NO_AUTH)
                            .service(SERVICE)
                            .build();
                    PUT_ITEM = op;
                }
            }
        }
        return op;
    }

    /**
     * @return the SignedOnly operation, built on first use
     */
    public static ApiOperation<SerializableStruct, SerializableStruct> signedOnly() {
        ApiOperation<SerializableStruct, SerializableStruct> op = SIGNED_ONLY;
        if (op == null) {
            synchronized (OpsOperations.class) {
                op = SIGNED_ONLY;
                if (op == null) {
                    op = SimpleApiOperation.<SerializableStruct, SerializableStruct> builder()
                            .schema(Schema.createOperation(ShapeId.fromParts("ops.test", "SignedOnly")))
                            .inputSchema(OpsSchemaHolders.H9.SIGNED_ONLY_INPUT)
                            .outputSchema(OpsSchemaHolders.H10.SIGNED_ONLY_OUTPUT)
                            .errorIds(ITEM_MISSING, SERVER_FAULT)
                            .errorRegistry(ERROR_REGISTRY)
                            .effectiveAuthSchemes(SIGV4)
                            .service(SERVICE)
                            .build();
                    SIGNED_ONLY = op;
                }
            }
        }
        return op;
    }
}
