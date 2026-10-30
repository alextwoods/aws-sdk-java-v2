package software.amazon.awssdk.services.demo.paginators;

import java.util.Collections;
import java.util.Iterator;
import java.util.function.Function;
import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.core.pagination.sync.PaginatedItemsIterable;
import software.amazon.awssdk.core.pagination.sync.PaginatedResponsesIterator;
import software.amazon.awssdk.core.pagination.sync.SdkIterable;
import software.amazon.awssdk.core.pagination.sync.SyncPageFetcher;
import software.amazon.awssdk.core.util.PaginatorUtils;
import software.amazon.awssdk.services.demo.DemoClient;
import software.amazon.awssdk.services.demo.internal.UserAgentUtils;
import software.amazon.awssdk.services.demo.model.ListThingsByColorRequest;
import software.amazon.awssdk.services.demo.model.ListThingsByColorResponse;
import software.amazon.awssdk.services.demo.model.Thing;

/**
 * <p>
 * Represents the output for the
 * {@link software.amazon.awssdk.services.demo.DemoClient#listThingsByColorPaginator(software.amazon.awssdk.services.demo.model.ListThingsByColorRequest)}
 * operation which is a paginated operation. This class is an iterable of
 * {@link software.amazon.awssdk.services.demo.model.ListThingsByColorResponse} that can be used to iterate through all
 * the response pages of the operation.
 * </p>
 * <p>
 * When the operation is called, an instance of this class is returned. At this point, no service calls are made yet and
 * so there is no guarantee that the request is valid. As you iterate through the iterable, SDK will start lazily
 * loading response pages by making service calls until there are no pages left or your iteration stops. If there are
 * errors in your request, you will see the failures only after you start iterating through the iterable.
 * </p>
 *
 * <p>
 * The following are few ways to iterate through the response pages:
 * </p>
 * 1) Using a Stream
 * 
 * <pre>
 * {@code
 * software.amazon.awssdk.services.demo.paginators.ListThingsByColorIterable responses = client.listThingsByColorPaginator(request);
 * responses.stream().forEach(....);
 * }
 * </pre>
 *
 * 2) Using For loop
 * 
 * <pre>
 * {
 *     &#064;code
 *     software.amazon.awssdk.services.demo.paginators.ListThingsByColorIterable responses = client
 *             .listThingsByColorPaginator(request);
 *     for (software.amazon.awssdk.services.demo.model.ListThingsByColorResponse response : responses) {
 *         // do something;
 *     }
 * }
 * </pre>
 *
 * 3) Use iterator directly
 * 
 * <pre>
 * {@code
 * software.amazon.awssdk.services.demo.paginators.ListThingsByColorIterable responses = client.listThingsByColorPaginator(request);
 * responses.iterator().forEachRemaining(....);
 * }
 * </pre>
 * <p>
 * <b>Please notice that the configuration of null won't limit the number of results you get with the paginator. It only
 * limits the number of results in each page.</b>
 * </p>
 * <p>
 * <b>Note: If you prefer to have control on service calls, use the
 * {@link #listThingsByColor(software.amazon.awssdk.services.demo.model.ListThingsByColorRequest)} operation.</b>
 * </p>
 */
@Generated("software.amazon.awssdk:codegen")
public class ListThingsByColorIterable implements SdkIterable<ListThingsByColorResponse> {
    private final DemoClient client;

    private final ListThingsByColorRequest firstRequest;

    private final SyncPageFetcher nextPageFetcher;

    public ListThingsByColorIterable(DemoClient client, ListThingsByColorRequest firstRequest) {
        this.client = client;
        this.firstRequest = UserAgentUtils.applyPaginatorUserAgent(firstRequest);
        this.nextPageFetcher = new ListThingsByColorResponseFetcher();
    }

    @Override
    public Iterator<ListThingsByColorResponse> iterator() {
        return PaginatedResponsesIterator.builder().nextPageFetcher(nextPageFetcher).build();
    }

    /**
     * Returns an iterable to iterate through the paginated {@link ListThingsByColorResponse#things()} member. The
     * returned iterable is used to iterate through the results across all response pages and not a single page.
     *
     * This method is useful if you are interested in iterating over the paginated member in the response pages instead
     * of the top level pages. Similar to iteration over pages, this method internally makes service calls to get the
     * next list of results until the iteration stops or there are no more results.
     */
    public final SdkIterable<Thing> things() {
        Function<ListThingsByColorResponse, Iterator<Thing>> getIterator = response -> {
            if (response != null && response.things() != null) {
                return response.things().iterator();
            }
            return Collections.emptyIterator();
        };
        return PaginatedItemsIterable.<ListThingsByColorResponse, Thing> builder().pagesIterable(this)
                .itemIteratorFunction(getIterator).build();
    }

    private class ListThingsByColorResponseFetcher implements SyncPageFetcher<ListThingsByColorResponse> {
        @Override
        public boolean hasNextPage(ListThingsByColorResponse previousPage) {
            return PaginatorUtils.isOutputTokenAvailable(previousPage.nextColorAsString());
        }

        @Override
        public ListThingsByColorResponse nextPage(ListThingsByColorResponse previousPage) {
            if (previousPage == null) {
                return client.listThingsByColor(firstRequest);
            }
            return client.listThingsByColor(firstRequest.toBuilder().startColor(previousPage.nextColorAsString()).build());
        }
    }
}
