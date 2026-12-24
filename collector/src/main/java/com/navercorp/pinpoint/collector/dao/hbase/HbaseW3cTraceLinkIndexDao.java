/*
 * Copyright 2026 NAVER Corp.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.navercorp.pinpoint.collector.dao.hbase;

import com.navercorp.pinpoint.common.hbase.HbaseTables;
import com.navercorp.pinpoint.common.hbase.TableNameProvider;
import com.navercorp.pinpoint.common.server.bo.AttributeBo;
import com.navercorp.pinpoint.common.server.bo.SpanBo;
import com.navercorp.pinpoint.common.server.trace.PinpointServerTraceId;
import com.navercorp.pinpoint.common.server.trace.ServerTraceId;
import com.navercorp.pinpoint.common.trace.attribute.AttributeValueString;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.util.Bytes;
import com.navercorp.pinpoint.common.hbase.async.HbasePutWriter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Stores the relationship between an inbound W3C parent span and a sampled native Pinpoint
 * server span. The row key is W3C trace_id (16 bytes) + W3C parent_span_id (8 bytes).
 *
 * <p>Each cell qualifier identifies one native span:
 * UTF-8 transactionId + 0x00 + native spanId (8-byte big-endian). This makes retries
 * idempotent while allowing multiple native server spans to share the same W3C parent.
 */
@Repository
@ConditionalOnProperty(name = "pinpoint.collector.trace.w3c-link.enabled", havingValue = "true")
public class HbaseW3cTraceLinkIndexDao {

    public static final String W3C_TRACE_ID_ATTRIBUTE = "pinpoint.w3c.trace_id";
    public static final String W3C_PARENT_SPAN_ID_ATTRIBUTE = "pinpoint.w3c.parent_span_id";

    private static final byte[] EMPTY_VALUE = new byte[0];
    private static final byte[] QUALIFIER_DELIMITER = new byte[]{0};

    private final HbasePutWriter putWriter;
    private final TableNameProvider tableNameProvider;

    public HbaseW3cTraceLinkIndexDao(@Qualifier("hbasePutWriter") HbasePutWriter putWriter, TableNameProvider tableNameProvider) {
        this.putWriter = Objects.requireNonNull(putWriter, "putWriter");
        this.tableNameProvider = Objects.requireNonNull(tableNameProvider, "tableNameProvider");
    }

    /**
     * Insert the association after the native Span has been persisted successfully.
     * Invalid or absent W3C attributes and non-native transactions are ignored.
     */
    public Optional<CompletableFuture<Void>> insert(SpanBo span) {
        Objects.requireNonNull(span, "span");

        ServerTraceId transactionId = span.getTransactionId();
        if (!(transactionId instanceof PinpointServerTraceId)) {
            return Optional.empty();
        }

        String traceId = findStringAttribute(span.getAttributeBoList(), W3C_TRACE_ID_ATTRIBUTE);
        String parentSpanId = findStringAttribute(span.getAttributeBoList(), W3C_PARENT_SPAN_ID_ATTRIBUTE);
        if (!isHex(traceId, 32) || !isHex(parentSpanId, 16)) {
            return CompletableFuture.completedFuture(null);
        }

        final byte[] rowKey;
        try {
            rowKey = Bytes.add(HexFormat.of().parseHex(traceId), HexFormat.of().parseHex(parentSpanId));
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(null);
        }

        final byte[] qualifier = Bytes.add(
                Bytes.toBytes(transactionId.toString()),
                QUALIFIER_DELIMITER,
                Bytes.toBytes(span.getSpanId()));

        final Put put = new Put(rowKey, span.getCollectorAcceptTime(), true);
        put.addColumn(HbaseTables.W3C_TRACE_LINK_INDEX.getName(), qualifier, EMPTY_VALUE);

        TableName tableName = tableNameProvider.getTableName(HbaseTables.W3C_TRACE_LINK_INDEX.getTable());
        return Optional.of(putWriter.put(tableName, put));
    }

    private static String findStringAttribute(List<AttributeBo> attributes, String key) {
        if (attributes == null) {
            return null;
        }
        for (AttributeBo attribute : attributes) {
            if (key.equals(attribute.getKey()) && attribute.getValue() instanceof AttributeValueString value) {
                return value.getStringValue();
            }
        }
        return null;
    }

    private static boolean isHex(String value, int length) {
        if (value == null || value.length() != length) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return true;
    }
}
