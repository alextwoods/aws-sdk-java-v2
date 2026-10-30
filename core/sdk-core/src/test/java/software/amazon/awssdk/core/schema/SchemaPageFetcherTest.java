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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.pagination.async.AsyncPageFetcher;
import software.amazon.awssdk.core.pagination.sync.SyncPageFetcher;
import software.amazon.awssdk.schema.PreludeSchemas;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.serde.ShapeDeserializer;
import software.amazon.awssdk.schema.serde.ShapeSerializer;
import software.amazon.awssdk.utils.builder.CopyableBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;

class SchemaPageFetcherTest {
    private static final Schema REQUEST = Schema.structureBuilder(ShapeId.fromParts("test", "ListRequest"))
                                                .putMember("Filter", PreludeSchemas.STRING)
                                                .putMember("StartToken", PreludeSchemas.STRING)
                                                .build();
    private static final Schema RESPONSE = Schema.structureBuilder(ShapeId.fromParts("test", "ListResponse"))
                                                 .putMember("NextToken", PreludeSchemas.STRING)
                                                 .putMember("IsTruncated", PreludeSchemas.BOOLEAN)
                                                 .build();

    @Test
    void sync_firstPageIsTheFirstRequest_nextPagesCarryTheToken() {
        List<Request> calls = new ArrayList<>();
        Request first = new Request("f", null);
        SyncPageFetcher<Response> fetcher = SchemaPageFetcher.sync(r -> {
            calls.add(r);
            return new Response("t" + calls.size(), null);
        }, first, null, "StartToken", "NextToken");

        Response page1 = fetcher.nextPage(null);
        assertThat(calls.get(0)).isSameAs(first);
        Response page2 = fetcher.nextPage(page1);
        assertThat(page2.nextToken).isEqualTo("t2");
        assertThat(calls.get(1).filter).isEqualTo("f");
        assertThat(calls.get(1).startToken).isEqualTo("t1");
        assertThat(first.startToken).isNull();
    }

    @Test
    void hasNextPage_usesTheOutputTokenOrTheMoreResultsMember() {
        SyncPageFetcher<Response> byToken = SchemaPageFetcher.sync(r -> null, new Request("f", null), null,
                                                                   "StartToken", "NextToken");
        assertThat(byToken.hasNextPage(new Response("t", null))).isTrue();
        assertThat(byToken.hasNextPage(new Response("", null))).isFalse();
        assertThat(byToken.hasNextPage(new Response(null, true))).isFalse();

        SyncPageFetcher<Response> byMore = SchemaPageFetcher.sync(r -> null, new Request("f", null), "IsTruncated",
                                                                  "StartToken", "NextToken");
        assertThat(byMore.hasNextPage(new Response(null, true))).isTrue();
        assertThat(byMore.hasNextPage(new Response("t", false))).isFalse();
        assertThat(byMore.hasNextPage(new Response("t", null))).isFalse();
    }

    @Test
    void async_returnsTheCallsFuture() {
        CompletableFuture<Response> future = new CompletableFuture<>();
        List<Request> calls = new ArrayList<>();
        AsyncPageFetcher<Response> fetcher = SchemaPageFetcher.async(r -> {
            calls.add(r);
            return future;
        }, new Request("f", null), null, "StartToken", "NextToken");
        assertThat(fetcher.nextPage(new Response("t", null))).isSameAs(future);
        assertThat(calls.get(0).startToken).isEqualTo("t");
    }

    @Test
    void tokensMustBePairs() {
        assertThatThrownBy(() -> SchemaPageFetcher.sync(r -> null, new Request("f", null), null, "StartToken"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static final class Request implements SerializableStruct, ToCopyableBuilder<Request.Builder, Request> {
        private final String filter;
        private final String startToken;

        private Request(String filter, String startToken) {
            this.filter = filter;
            this.startToken = startToken;
        }

        @Override
        public Schema sdkSchema() {
            return REQUEST;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMemberValue(Schema member) {
            return (T) (member.memberIndex() == 0 ? filter : startToken);
        }

        @Override
        public Builder toBuilder() {
            return new Builder(filter, startToken);
        }

        private static final class Builder implements ShapeBuilder<Request>, CopyableBuilder<Builder, Request> {
            private String filter;
            private String startToken;

            private Builder(String filter, String startToken) {
                this.filter = filter;
                this.startToken = startToken;
            }

            @Override
            public Schema sdkSchema() {
                return REQUEST;
            }

            @Override
            public ShapeBuilder<Request> deserialize(ShapeDeserializer decoder) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void setMemberValue(Schema member, Object value) {
                if (member.memberIndex() == 0) {
                    filter = (String) value;
                } else {
                    startToken = (String) value;
                }
            }

            @Override
            public Request build() {
                return new Request(filter, startToken);
            }
        }
    }

    private static final class Response implements SerializableStruct {
        private final String nextToken;
        private final Boolean isTruncated;

        private Response(String nextToken, Boolean isTruncated) {
            this.nextToken = nextToken;
            this.isTruncated = isTruncated;
        }

        @Override
        public Schema sdkSchema() {
            return RESPONSE;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMemberValue(Schema member) {
            return (T) (member.memberIndex() == 0 ? nextToken : isTruncated);
        }
    }
}
