package software.amazon.awssdk.services.shared.model;

import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.ApiService;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.SimpleApiOperation;
import software.amazon.awssdk.schema.serde.ErrorRegistry;
import software.amazon.awssdk.services.shared.internal.SharedServiceSchemas;

/**
 * The operations of the shared#SharedService service and its error registry, shared by the sync and async clients.
 */
@Generated("software.amazon.awssdk:codegen")
@SdkInternalApi
public final class SharedOperations {
  static final ShapeId NO_AUTH = ShapeId.fromParts("smithy.api", "noAuth");

  /**
   * The SharedService service.
   */
  public static final ApiService SERVICE = () -> SharedServiceSchemas.SERVICE;

  /**
   * The service's error registry: every modeled error of the service, by shape ID, and the custom codes of its
   * {@code awsQueryError} errors.
   */
  public static final ErrorRegistry ERROR_REGISTRY = ErrorRegistry.builder()
    .build();

  private static volatile ApiOperation<DisableRequest, DisableResponse> DISABLE;

  private static volatile ApiOperation<EchoRequest, EchoResponse> ECHO;

  private static volatile ApiOperation<EnableRequest, EnableResponse> ENABLE;

  private SharedOperations() {
  }

  /**
   * @return the Disable operation, built on first use
   */
  public static ApiOperation<DisableRequest, DisableResponse> disable() {
    ApiOperation<DisableRequest, DisableResponse> op = DISABLE;
    if (op == null) {
      synchronized (SharedOperations.class) {
        op = DISABLE;
        if (op == null) {
          op = SimpleApiOperation.<DisableRequest, DisableResponse>builder()
                .schema(Schema.createOperation(ShapeId.fromParts("shared", "Disable")))
                .inputSchema(DisableRequest.SCHEMA)
                .outputSchema(DisableResponse.SCHEMA)
                .errorRegistry(ERROR_REGISTRY)
                .effectiveAuthSchemes(NO_AUTH)
                .service(SERVICE)
                .build();
          DISABLE = op;
        }
      }
    }
    return op;
  }

  /**
   * @return the Echo operation, built on first use
   */
  public static ApiOperation<EchoRequest, EchoResponse> echo() {
    ApiOperation<EchoRequest, EchoResponse> op = ECHO;
    if (op == null) {
      synchronized (SharedOperations.class) {
        op = ECHO;
        if (op == null) {
          op = SimpleApiOperation.<EchoRequest, EchoResponse>builder()
                .schema(Schema.createOperation(ShapeId.fromParts("shared", "Echo")))
                .inputSchema(EchoRequest.SCHEMA)
                .outputSchema(EchoResponse.SCHEMA)
                .errorRegistry(ERROR_REGISTRY)
                .effectiveAuthSchemes(NO_AUTH)
                .service(SERVICE)
                .build();
          ECHO = op;
        }
      }
    }
    return op;
  }

  /**
   * @return the Enable operation, built on first use
   */
  public static ApiOperation<EnableRequest, EnableResponse> enable() {
    ApiOperation<EnableRequest, EnableResponse> op = ENABLE;
    if (op == null) {
      synchronized (SharedOperations.class) {
        op = ENABLE;
        if (op == null) {
          op = SimpleApiOperation.<EnableRequest, EnableResponse>builder()
                .schema(Schema.createOperation(ShapeId.fromParts("shared", "Enable")))
                .inputSchema(EnableRequest.SCHEMA)
                .outputSchema(EnableResponse.SCHEMA)
                .errorRegistry(ERROR_REGISTRY)
                .effectiveAuthSchemes(NO_AUTH)
                .service(SERVICE)
                .build();
          ENABLE = op;
        }
      }
    }
    return op;
  }
}
