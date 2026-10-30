package software.amazon.awssdk.services.demo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.core.client.protocol.ClientProtocolFactory;
import software.amazon.awssdk.protocols.client.awsjson.AwsJson1Protocol;
import software.amazon.awssdk.protocols.client.awsquery.AwsQueryClientProtocol;
import software.amazon.awssdk.protocols.client.rpcv2.RpcV2CborProtocol;
import software.amazon.awssdk.schema.ShapeId;

/**
 * The protocols the service of {@link DemoClient} declares, for
 * {@link DemoBaseClientBuilder#serviceProtocol(DemoProtocol)}. The client creates the selected protocol with the
 * service's own settings, as it creates the default.
 * <p>
 * The constants are in the SDK's default-protocol priority order, so the first, {@link #RPC_V2_CBOR}, is the default:
 * <ul>
 * <li>{@link #RPC_V2_CBOR}: {@code smithy.protocols#rpcv2Cbor}</li>
 * <li>{@link #AWS_JSON_1_0}: {@code aws.protocols#awsJson1_0}</li>
 * <li>{@link #AWS_QUERY}: {@code aws.protocols#awsQuery}</li>
 * </ul>
 * 
 * <pre>
 * {@code DemoClient.builder().serviceProtocol(DemoProtocol.AWS_JSON_1_0).build();}
 * </pre>
 */
@Generated("software.amazon.awssdk:codegen")
@SdkPublicApi
public enum DemoProtocol {
    /**
     * The {@code smithy.protocols#rpcv2Cbor} protocol (the default).
     */
    RPC_V2_CBOR(RpcV2CborProtocol.Factory.INSTANCE),

    /**
     * The {@code aws.protocols#awsJson1_0} protocol.
     */
    AWS_JSON_1_0(AwsJson1Protocol.Factory.INSTANCE),

    /**
     * The {@code aws.protocols#awsQuery} protocol.
     */
    AWS_QUERY(AwsQueryClientProtocol.Factory.INSTANCE);

    private final ClientProtocolFactory<?> factory;

    DemoProtocol(ClientProtocolFactory<?> factory) {
        this.factory = factory;
    }

    /**
     * @return the shape ID of the protocol's definition trait, such as {@code smithy.protocols#rpcv2Cbor}, which is the
     *         {@code id()} of the protocol the client creates
     */
    public ShapeId protocolId() {
        return factory.id();
    }

    /**
     * @return the factory of the protocol
     */
    ClientProtocolFactory<?> factory() {
        return factory;
    }

    /**
     * @return the {@link #protocolId()} of each constant, in declaration order
     */
    static List<ShapeId> protocolIds() {
        List<ShapeId> ids = new ArrayList<>();
        for (DemoProtocol protocol : values()) {
            ids.add(protocol.protocolId());
        }
        return Collections.unmodifiableList(ids);
    }
}
