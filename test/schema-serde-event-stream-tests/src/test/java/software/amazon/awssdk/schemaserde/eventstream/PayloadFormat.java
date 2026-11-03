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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Writes the structure payloads of scripted response messages. Values are strings or small non-negative integers.
 */
enum PayloadFormat {
    JSON("application/json") {
        @Override
        byte[] struct(String rootName, Map<String, Object> members) {
            StringBuilder json = new StringBuilder("{");
            members.forEach((name, value) -> {
                if (json.length() > 1) {
                    json.append(',');
                }
                json.append('"').append(name).append("\":");
                json.append(value instanceof String ? "\"" + value + "\"" : String.valueOf(value));
            });
            return json.append('}').toString().getBytes(StandardCharsets.UTF_8);
        }
    },
    XML("application/xml") {
        @Override
        byte[] struct(String rootName, Map<String, Object> members) {
            StringBuilder xml = new StringBuilder("<").append(rootName).append('>');
            members.forEach((name, value) -> xml.append('<').append(name).append('>').append(value)
                                                .append("</").append(name).append('>'));
            return xml.append("</").append(rootName).append('>').toString().getBytes(StandardCharsets.UTF_8);
        }
    },
    CBOR("application/cbor") {
        /**
         * An indefinite-length map, as the legacy and the schema CBOR encoders write a structure.
         */
        @Override
        byte[] struct(String rootName, Map<String, Object> members) {
            ByteArrayOutputStream cbor = new ByteArrayOutputStream();
            cbor.write(0xBF);
            members.forEach((name, value) -> {
                writeText(cbor, name);
                if (value instanceof String) {
                    writeText(cbor, (String) value);
                } else {
                    writeHead(cbor, 0, ((Number) value).intValue());
                }
            });
            cbor.write(0xFF);
            return cbor.toByteArray();
        }

        private void writeText(ByteArrayOutputStream cbor, String text) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            writeHead(cbor, 3, bytes.length);
            cbor.write(bytes, 0, bytes.length);
        }

        private void writeHead(ByteArrayOutputStream cbor, int majorType, int length) {
            if (length < 24) {
                cbor.write(majorType << 5 | length);
            } else if (length < 256) {
                cbor.write(majorType << 5 | 24);
                cbor.write(length);
            } else {
                throw new IllegalArgumentException("Length " + length + " is too long for this test writer");
            }
        }
    };

    private final String contentType;

    PayloadFormat(String contentType) {
        this.contentType = contentType;
    }

    String contentType() {
        return contentType;
    }

    /**
     * The structure with the given members; {@code rootName} is the root element of XML and is not written otherwise.
     */
    abstract byte[] struct(String rootName, Map<String, Object> members);
}
