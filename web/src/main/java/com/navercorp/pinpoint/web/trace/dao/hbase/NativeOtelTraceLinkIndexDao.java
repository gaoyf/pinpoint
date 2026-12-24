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
import com.navercorp.pinpoint.common.server.trace.OtelServerTraceId;
import com.navercorp.pinpoint.common.server.trace.PinpointServerTraceId;
import com.navercorp.pinpoint.common.server.trace.ServerTraceId;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Get;
import org.apache.hadoop.hbase.client.Result;
import org.apache.hadoop.hbase.util.Bytes;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads OTel HTTP SERVER traces associated with native Pinpoint outbound call span ids.
 *
 * <p>Row key: salt(1) + UTF-8 native transactionId + 0x00 + native client spanId(8).
 * Qualifier: OTel traceId(16) + OTel server spanId(8) + native parent spanId(8).</p>
 */
@Repository
@ConditionalOnProperty(name = "pinpoint.web.trace.native-otel-link.enabled", havingValue = "true")
public class NativeOtelTraceLinkIndexDao {

    private static final int QUALIFIER_LENGTH = 16 + Long.BYTES + Long.BYTES;
    private static final byte[] DELIMITER = new byte[]{0};

    private final HbaseOperations hbaseOperations;
    private final TableNameProvider tableNameProvider;

    public NativeOtelTraceLinkIndexDao(HbaseOperations hbaseOperations, TableNameProvider tableNameProvider) {
        this.hbaseOperations = Objects.requireNonNull(hbaseOperations, "hbaseOperations");
        this.tableNameProvider = Objects.requireNonNull(tableNameProvider, "tableNameProvider");
    }

    public Map<Long, List<NativeOtelTraceLink>> select(ServerTraceId nativeTransactionId,
                                                        Collection<Long> nativeClientSpanIds) {
        if (!(nativeTransactionId instanceof PinpointServerTraceId)
                || nativeClientSpanIds == null || nativeClientSpanIds.isEmpty()) {
            return Map.of();
        }

        final byte[] transactionBytes = Bytes.toBytes(nativeTransactionId.toString());
        final List<Long> uniqueSpanIds = new ArrayList<>(new LinkedHashSet<>(nativeClientSpanIds));
        final List<Get> gets = new ArrayList<>(uniqueSpanIds.size());
        for (long spanId : uniqueSpanIds) {
            if (spanId == -1L) {
                continue;
            }
            final byte[] keyWithoutSalt = Bytes.add(transactionBytes, DELIMITER, Bytes.toBytes(spanId));
            final byte salt = (byte) Math.floorMod(Arrays.hashCode(keyWithoutSalt), 256);
            gets.add(new Get(Bytes.add(new byte[]{salt}, keyWithoutSalt))
                    .addFamily(HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getName()));
        }
        if (gets.isEmpty()) {
            return Map.of();
        }

        final TableName tableName = tableNameProvider.getTableName(HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getTable());
        final List<List<NativeOtelTraceLink>> rows = hbaseOperations.get(
                tableName, gets, (row, rowNum) -> decode(row));
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }

        final Map<Long, List<NativeOtelTraceLink>> linksByNativeSpanId = new HashMap<>();
        for (List<NativeOtelTraceLink> rowLinks : rows) {
            if (rowLinks == null || rowLinks.isEmpty()) {
                continue;
            }
            linksByNativeSpanId.put(rowLinks.get(0).nativeClientSpanId(), rowLinks);
        }
        return linksByNativeSpanId;
    }

    static List<NativeOtelTraceLink> decode(Result result) {
        if (result == null || result.isEmpty()) {
            return List.of();
        }
        final byte[] rowKey = result.getRow();
        if (rowKey == null || rowKey.length < 1 + 1 + Long.BYTES) {
            return List.of();
        }
        final int transactionIdLength = rowKey.length - 1 - 1 - Long.BYTES;
        if (transactionIdLength <= 0 || rowKey[1 + transactionIdLength] != 0) {
            return List.of();
        }

        final String transactionIdString = Bytes.toString(rowKey, 1, transactionIdLength);
        final long nativeClientSpanId = Bytes.toLong(rowKey, rowKey.length - Long.BYTES);
        final Map<byte[], byte[]> cells = result.getFamilyMap(HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getName());
        if (cells == null || cells.isEmpty()) {
            return List.of();
        }

        final List<NativeOtelTraceLink> links = new ArrayList<>(cells.size());
        for (byte[] qualifier : cells.keySet()) {
            if (qualifier.length != QUALIFIER_LENGTH) {
                continue;
            }
            try {
                final ServerTraceId nativeTransactionId = ServerTraceId.of(transactionIdString);
                if (!(nativeTransactionId instanceof PinpointServerTraceId)) {
                    continue;
                }
                final OtelServerTraceId otelTraceId = OtelServerTraceId.of(qualifier, 0, 16);
                final long otelServerSpanId = Bytes.toLong(qualifier, 16);
                final long nativeParentSpanId = Bytes.toLong(qualifier, 16 + Long.BYTES);
                links.add(new NativeOtelTraceLink(nativeClientSpanId, nativeParentSpanId,
                        nativeTransactionId, otelTraceId, otelServerSpanId));
            } catch (RuntimeException ignored) {
                // Ignore malformed index rows/cells; a bad association must not break trace viewing.
            }
        }
        return links;
    }

    public record NativeOtelTraceLink(long nativeClientSpanId,
                                      long nativeParentSpanId,
                                      ServerTraceId nativeTransactionId,
                                      OtelServerTraceId otelTransactionId,
                                      long otelServerSpanId) {
        public NativeOtelTraceLink {
            Objects.requireNonNull(nativeTransactionId, "nativeTransactionId");
            Objects.requireNonNull(otelTransactionId, "otelTransactionId");
        }
    }
}
