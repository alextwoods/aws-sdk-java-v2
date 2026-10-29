package software.amazon.awssdk.services.demo.model;

import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.ApiService;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.SimpleApiOperation;
import software.amazon.awssdk.schema.serde.ErrorRegistry;
import software.amazon.awssdk.schema.traits.HttpTrait;
import software.amazon.awssdk.services.demo.internal.DemoServiceSchemas;

/**
 * The operations of the demo#DemoService service and its error registry, shared by the sync and async clients.
 */
@Generated("software.amazon.awssdk:codegen")
@SdkInternalApi
public final class DemoOperations {
  static final String NS = "demo";

  static final ShapeId THING_NOT_FOUND = ShapeId.fromParts(NS, "ThingNotFound");

  static final ShapeId SIGV4 = ShapeId.fromParts("aws.auth", "sigv4");

  /**
   * The DemoService service.
   */
  public static final ApiService SERVICE = () -> DemoServiceSchemas.SERVICE;

  /**
   * The service's error registry: every modeled error of the service, by shape ID, and the custom codes of its
   * {@code awsQueryError} errors.
   */
  public static final ErrorRegistry ERROR_REGISTRY = ErrorRegistry.builder()
    .putLazyType(THING_NOT_FOUND, () -> ThingNotFoundException.SCHEMA)
    .build();

  private static volatile ApiOperation<DeleteThingRequest, DeleteThingResponse> DELETE_THING;

  private static volatile ApiOperation<GetThingRequest, GetThingResponse> GET_THING;

  private DemoOperations() {
  }

  /**
   * @return the DeleteThing operation, built on first use
   */
  public static ApiOperation<DeleteThingRequest, DeleteThingResponse> deleteThing() {
    ApiOperation<DeleteThingRequest, DeleteThingResponse> op = DELETE_THING;
    if (op == null) {
      synchronized (DemoOperations.class) {
        op = DELETE_THING;
        if (op == null) {
          op = SimpleApiOperation.<DeleteThingRequest, DeleteThingResponse>builder()
                .schema(Schema.createOperation(ShapeId.fromParts("demo", "DeleteThing"), new HttpTrait("POST", "/things/delete")))
                .inputSchema(DeleteThingRequest.SCHEMA)
                .outputSchema(DeleteThingResponse.SCHEMA)
                .errorIds(THING_NOT_FOUND)
                .errorRegistry(ERROR_REGISTRY)
                .effectiveAuthSchemes(SIGV4)
                .service(SERVICE)
                .build();
          DELETE_THING = op;
        }
      }
    }
    return op;
  }

  /**
   * @return the GetThing operation, built on first use
   */
  public static ApiOperation<GetThingRequest, GetThingResponse> getThing() {
    ApiOperation<GetThingRequest, GetThingResponse> op = GET_THING;
    if (op == null) {
      synchronized (DemoOperations.class) {
        op = GET_THING;
        if (op == null) {
          op = SimpleApiOperation.<GetThingRequest, GetThingResponse>builder()
                .schema(Schema.createOperation(ShapeId.fromParts("demo", "GetThing"), new HttpTrait("POST", "/things/{Id}")))
                .inputSchema(GetThingRequest.SCHEMA)
                .outputSchema(GetThingResponse.SCHEMA)
                .errorIds(THING_NOT_FOUND)
                .errorRegistry(ERROR_REGISTRY)
                .effectiveAuthSchemes(SIGV4)
                .service(SERVICE)
                .build();
          GET_THING = op;
        }
      }
    }
    return op;
  }
}
