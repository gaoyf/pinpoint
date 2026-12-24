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

package com.navercorp.pinpoint.web.trace.dao.hbase;

import com.navercorp.pinpoint.common.hbase.HbaseOperations;
import com.navercorp.pinpoint.common.hbase.HbaseTables;
import com.navercorp.pinpoint.common.hbase.TableNameProvider;
import com.navercorp.pinpoint.common.server.trace.PinpointServerTraceId;
import com.navercorp.pinpoint.common.server.trace.ServerTraceId;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Get;
import org.apache.hadoop.hbase.client.Result;
import org.apache.hadoop.hbase.util.Bytes;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads the native Pinpoint spans associated with an OTel parent span.
 * The row key is W3C trace_id (16 bytes) + parent_span_id (8 bytes).
 */
@Repository
@ConditionalOnProperty(name = "pinpoint.web.trace.w3c-link.enabled", havingValue = "true")
public class W3cTraceLinkIndexDao {

    private static final int SPAN_ID_LENGTH = Long.BYTES;

    private final HbaseOperations hbaseOperations;
    private final TableNameProvider tableNameProvider;

    public W3cTraceLinkIndexDao(HbaseOperations hbaseOperations, TableNameProvider tableNameProvider) {
        this.hbaseOperations = Objects.requireNonNull(hbaseOperations, "hbaseOperations");
        this.tableNameProvider = Objects.requireNonNull(tableNameProvider, "tableNameProvider");
    }

    public Map<Long, List<W3cNativeTraceLink>> select(byte[] traceId, Collection<Long> parentSpanIds) {
        if (traceId == null || traceId.length != 16 || parentSpanIds == null || parentSpanIds.isEmpty()) {
            return Map.of();
        }

        final List<Long> uniqueParentSpanIds = new ArrayList<>(new LinkedHashSet<>(parentSpanIds));
        final List<Get> gets = new ArrayList<>(uniqueParentSpanIds.size());
        for (long parentSpanId : uniqueParentSpanIds) {
            final byte[] rowKey = Bytes.add(traceId, Bytes.toBytes(parentSpanId));
            gets.add(new Get(rowKey).addFamily(HbaseTables.W3C_TRACE_LINK_INDEX.getName()));
        }

        final TableName tableName = tableNameProvider.getTableName(HbaseTables.W3C_TRACE_LINK_INDEX.getTable());
        final List<List<W3cNativeTraceLink>> rows = hbaseOperations.get(
                tableName, gets, (row, rowNum) -> decode(row));
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }

        final Map<Long, List<W3cNativeTraceLink>> linksByParentSpanId = new HashMap<>();
        for (List<W3cNativeTraceLink> rowLinks : rows) {
            if (rowLinks == null || rowLinks.isEmpty()) {
                continue;
            }
            final long parentSpanId = rowLinks.get(0).parentSpanId();
            linksByParentSpanId.put(parentSpanId, rowLinks);
        }
        return linksByParentSpanId;
    }

    private static List<W3cNativeTraceLink> decode(Result result) {
        if (result == null || result.isEmpty()) {
            return List.of();
        }
        final byte[] rowKey = result.getRow();
        if (rowKey == null || rowKey.length != 16 + Long.BYTES) {
            return List.of();
        }
        final long parentSpanId = Bytes.toLong(rowKey, 16);
        final Map<byte[], byte[]> cells = result.getFamilyMap(HbaseTables.W3C_TRACE_LINK_INDEX.getName());
        if (cells == null || cells.isEmpty()) {
            return List.of();
        }

        final List<W3cNativeTraceLink> links = new ArrayList<>(cells.size());
        for (byte[] qualifier : cells.keySet()) {
            final int transactionIdLength = qualifier.length - SPAN_ID_LENGTH - 1;
            if (transactionIdLength <= 0 || qualifier[transactionIdLength] != 0) {
                continue;
            }
            try {
                final String transactionIdString = Bytes.toString(qualifier, 0, transactionIdLength);
                final ServerTraceId transactionId = ServerTraceId.of(transactionIdString);
                if (!(transactionId instanceof PinpointServerTraceId)) {
                    continue;
                }
                final long spanId = Bytes.toLong(qualifier, transactionIdLength + 1);
                links.add(new W3cNativeTraceLink(parentSpanId, transactionId, spanId));
            } catch (RuntimeException ignored) {
                // Ignore malformed index cells; a bad association must not break trace viewing.
            }
        }
        return links;
    }

    public record W3cNativeTraceLink(long parentSpanId, ServerTraceId transactionId, long spanId) {
        public W3cNativeTraceLink {
            Objects.requireNonNull(transactionId, "transactionId");
        }
    }
}
