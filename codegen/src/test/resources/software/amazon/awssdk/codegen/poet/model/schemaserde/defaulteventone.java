package software.amazon.awssdk.services.demo.model.thingstream;

import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.services.demo.model.EventOne;
import software.amazon.awssdk.services.demo.model.StreamThingsResponseHandler;
import software.amazon.awssdk.services.demo.model.ThingStream;

/**
 * A specialization of {@code software.amazon.awssdk.services.demo.model.EventOne} that represents the {@code ThingStream$EventOne} event. Do not use this class directly. Instead, use the static builder methods on {@link software.amazon.awssdk.services.demo.model.ThingStream}.
 */
@SdkInternalApi
@Generated("software.amazon.awssdk:codegen")
public final class DefaultEventOne extends EventOne {
  private static final long serialVersionUID = 1L;

  DefaultEventOne(BuilderImpl builderImpl) {
    super(builderImpl);
  }

  @Override
  public Builder toBuilder() {
    return new BuilderImpl(this);
  }

  public static Builder builder() {
    return new BuilderImpl();
  }

  @Override
  public void accept(StreamThingsResponseHandler.Visitor visitor) {
    visitor.visitEventOne(this);
  }

  @Override
  public ThingStream.EventType sdkEventType() {
    return ThingStream.EventType.EVENT_ONE;
  }

  public interface Builder extends EventOne.Builder {
    @Override
    DefaultEventOne build();
  }

  private static final class BuilderImpl extends EventOne.BuilderImpl implements Builder {
    private BuilderImpl() {
    }

    private BuilderImpl(DefaultEventOne event) {
      super(event);
    }

    @Override
    public DefaultEventOne build() {
      return new DefaultEventOne(this);
    }
  }
}
