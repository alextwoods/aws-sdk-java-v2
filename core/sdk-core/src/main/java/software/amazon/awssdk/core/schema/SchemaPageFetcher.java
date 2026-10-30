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

package software.amazon.awssdk.core.schema;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.core.pagination.async.AsyncPageFetcher;
import software.amazon.awssdk.core.pagination.sync.SyncPageFetcher;
import software.amazon.awssdk.core.util.PaginatorUtils;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;

/**
 * The page fetcher of a generated paginator whose request and response are schema serde classes, in place of the
 * generated nested {@code <Response>Fetcher} class. It reads the tokens and the more-results member of a page through
 * {@link SerializableStruct#getMemberValue(Schema)} and sets the tokens on {@code firstRequest.toBuilder()} through
 * {@link ShapeBuilder#setMemberValue(Schema, Object)}, by member name.
 *
 * <p>It does what the generated fetcher does: the first page is the first request's response; with a more-results
 * member, there is a next page when that member is {@code true}; otherwise when the (first) output token is available
 * ({@link PaginatorUtils#isOutputTokenAvailable}); the next request is the first request with each input token set to
 * the matching output token of the previous page. Codegen uses it only for top-level, non-enum token members.
 *
 * @param <RequestT> the request type
 * @param <ResponseT> the response type
 * @param <PageT> what one call returns: the response, or a future of it
 */
@SdkProtectedApi
public abstract class SchemaPageFetcher<RequestT, ResponseT, PageT> {
    private final Function<RequestT, PageT> call;
    private final RequestT firstRequest;
    private final String moreResults;
    private final String[] tokens;

    SchemaPageFetcher(Function<RequestT, PageT> call, RequestT firstRequest, String moreResults, String[] tokens) {
        this.call = call;
        this.firstRequest = firstRequest;
        this.moreResults = moreResults;
        this.tokens = tokens.clone();
    }

    /**
     * A sync page fetcher.
     *
     * @param call the client method of the operation
     * @param firstRequest the first request
     * @param moreResults the more-results member name of the response, or null
     * @param tokens the input token member name of the request and the output token member name of the response, for
     *     each token
     */
    public static <RequestT, ResponseT> SyncPageFetcher<ResponseT> sync(Function<RequestT, ResponseT> call,
                                                                         RequestT firstRequest, String moreResults,
                                                                         String... tokens) {
        return new Sync<>(call, firstRequest, moreResults, checkTokens(tokens));
    }

    /**
     * An async page fetcher.
     *
     * @param call the async client method of the operation
     * @param firstRequest the first request
     * @param moreResults the more-results member name of the response, or null
     * @param tokens the input token member name of the request and the output token member name of the response, for
     *     each token
     */
    public static <RequestT, ResponseT> AsyncPageFetcher<ResponseT> async(
        Function<RequestT, CompletableFuture<ResponseT>> call, RequestT firstRequest, String moreResults,
        String... tokens) {
        return new Async<>(call, firstRequest, moreResults, checkTokens(tokens));
    }

    private static String[] checkTokens(String[] tokens) {
        if (tokens.length == 0 || tokens.length % 2 != 0) {
            throw new IllegalArgumentException("Expected pairs of input and output token member names, found "
                                               + tokens.length + " names");
        }
        return tokens;
    }

    /**
     * The generated {@code hasNextPage}.
     *
     * @param previousPage the previous page
     * @return whether there is a next page
     */
    public boolean hasNextPage(ResponseT previousPage) {
        if (moreResults != null) {
            Boolean more = value(previousPage, moreResults);
            return more != null && more;
        }
        return PaginatorUtils.isOutputTokenAvailable(value(previousPage, tokens[1]));
    }

    PageT fetch(ResponseT previousPage) {
        if (previousPage == null) {
            return call.apply(firstRequest);
        }
        ShapeBuilder<?> next = (ShapeBuilder<?>) ((ToCopyableBuilder<?, ?>) firstRequest).toBuilder();
        Schema requestSchema = ((SerializableStruct) firstRequest).sdkSchema();
        for (int i = 0; i < tokens.length; i += 2) {
            next.setMemberValue(requestSchema.member(tokens[i]), value(previousPage, tokens[i + 1]));
        }
        @SuppressWarnings("unchecked")
        RequestT request = (RequestT) next.build();
        return call.apply(request);
    }

    private static <T> T value(Object page, String memberName) {
        SerializableStruct struct = (SerializableStruct) page;
        return struct.getMemberValue(struct.sdkSchema().member(memberName));
    }

    private static final class Sync<RequestT, ResponseT> extends SchemaPageFetcher<RequestT, ResponseT, ResponseT>
        implements SyncPageFetcher<ResponseT> {

        Sync(Function<RequestT, ResponseT> call, RequestT firstRequest, String moreResults, String[] tokens) {
            super(call, firstRequest, moreResults, tokens);
        }

        @Override
        public ResponseT nextPage(ResponseT previousPage) {
            return fetch(previousPage);
        }
    }

    private static final class Async<RequestT, ResponseT>
        extends SchemaPageFetcher<RequestT, ResponseT, CompletableFuture<ResponseT>> implements AsyncPageFetcher<ResponseT> {

        Async(Function<RequestT, CompletableFuture<ResponseT>> call, RequestT firstRequest, String moreResults,
                      String[] tokens) {
            super(call, firstRequest, moreResults, tokens);
        }

        @Override
        public CompletableFuture<ResponseT> nextPage(ResponseT previousPage) {
            return fetch(previousPage);
        }
    }
}
