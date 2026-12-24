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

package com.navercorp.pinpoint.otlp.trace.collector.dao.hbase;

import com.navercorp.pinpoint.common.hbase.HbaseTables;
import com.navercorp.pinpoint.common.hbase.TableNameProvider;
import com.navercorp.pinpoint.common.hbase.async.HbasePutWriter;
import com.navercorp.pinpoint.common.server.bo.AttributeBo;
import com.navercorp.pinpoint.common.server.bo.SpanBo;
import com.navercorp.pinpoint.common.server.trace.OtelServerTraceId;
import com.navercorp.pinpoint.common.server.trace.PinpointServerTraceId;
import com.navercorp.pinpoint.common.server.trace.ServerTraceId;
import com.navercorp.pinpoint.common.trace.ServiceType;
import com.navercorp.pinpoint.common.trace.attribute.AttributeValueLong;
import com.navercorp.pinpoint.common.trace.attribute.AttributeValueString;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.util.Bytes;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Reverse index from a native Pinpoint outbound call (SpanEvent.nextSpanId) to an
 * OpenTelemetry HTTP SERVER transaction/span.
 *
 * <p>Row key: salt(1) + UTF-8 native transactionId + 0x00 + native client spanId(8).
 * Qualifier: OTel traceId(16) + OTel server spanId(8) + native parent spanId(8).</p>
 *
 * <p>The index is written only for root HTTP SERVER spans. Native Pinpoint does not
 * inject W3C traceparent, so a request carrying only Pinpoint headers starts an OTel
 * trace at that server span. The Web side verifies the indexed server span is the
 * stored OTel transaction root before grafting.</p>
 */
@Repository
@ConditionalOnProperty(name = "pinpoint.collector.trace.native-otel-link.enabled", havingValue = "true")
public class NativeOtelTraceLinkIndexDao {

    public static final String ATTRIBUTE_TRANSACTION_ID = "pinpoint.native.transactionId";
    public static final String ATTRIBUTE_SPAN_ID = "pinpoint.native.spanId";
    public static final String ATTRIBUTE_PARENT_SPAN_ID = "pinpoint.native.parentSpanId";

    private static final byte[] DELIMITER = new byte[]{0};
    private static final byte[] EMPTY_VALUE = new byte[0];
    private static final int MAX_TRANSACTION_ID_LENGTH = 512;

    private final HbasePutWriter putWriter;
    private final TableNameProvider tableNameProvider;

    public NativeOtelTraceLinkIndexDao(@Qualifier("hbasePutWriter") HbasePutWriter putWriter,
                                       TableNameProvider tableNameProvider) {
        this.putWriter = Objects.requireNonNull(putWriter, "putWriter");
        this.tableNameProvider = Objects.requireNonNull(tableNameProvider, "tableNameProvider");
    }

    public Optional<CompletableFuture<Void>> insert(SpanBo span) {
        Objects.requireNonNull(span, "span");

        if (!(span.getTransactionId() instanceof OtelServerTraceId otelTraceId)
                || span.getServiceType() != ServiceType.OPENTELEMETRY_SERVER.getCode()
                || !span.isRoot()) {
            return Optional.empty();
        }

        final String nativeTransactionId = stringAttribute(span.getAttributeBoList(), ATTRIBUTE_TRANSACTION_ID);
        final Long nativeSpanId = longAttribute(span.getAttributeBoList(), ATTRIBUTE_SPAN_ID);
        final Long nativeParentSpanId = longAttribute(span.getAttributeBoList(), ATTRIBUTE_PARENT_SPAN_ID);
        if (!isValidNativeContext(nativeTransactionId, nativeSpanId, nativeParentSpanId)) {
            return Optional.empty();
        }

        final ServerTraceId parsedTransactionId;
        try {
            parsedTransactionId = ServerTraceId.of(nativeTransactionId);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        if (!(parsedTransactionId instanceof PinpointServerTraceId)) {
            return Optional.empty();
        }

        final byte[] transactionBytes = Bytes.toBytes(nativeTransactionId);
        final byte[] keyWithoutSalt = Bytes.add(transactionBytes, DELIMITER, Bytes.toBytes(nativeSpanId));
        final byte salt = (byte) Math.floorMod(Arrays.hashCode(keyWithoutSalt), 256);
        final byte[] rowKey = Bytes.add(new byte[]{salt}, keyWithoutSalt);

        final byte[] qualifier = Bytes.add(
                otelTraceId.getId(),
                Bytes.toBytes(span.getSpanId()),
                Bytes.toBytes(nativeParentSpanId));

        final Put put = new Put(rowKey, span.getCollectorAcceptTime(), true);
        put.addColumn(HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getName(), qualifier, EMPTY_VALUE);
        final TableName tableName = tableNameProvider.getTableName(HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getTable());
        return Optional.of(putWriter.put(tableName, put));
    }

    private static boolean isValidNativeContext(String transactionId, Long spanId, Long parentSpanId) {
        return transactionId != null
                && !transactionId.isEmpty()
                && transactionId.length() <= MAX_TRANSACTION_ID_LENGTH
                && spanId != null && spanId != -1L
                && parentSpanId != null && parentSpanId != -1L;
    }

    private static String stringAttribute(List<AttributeBo> attributes, String key) {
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

    private static Long longAttribute(List<AttributeBo> attributes, String key) {
        if (attributes == null) {
            return null;
        }
        for (AttributeBo attribute : attributes) {
            if (key.equals(attribute.getKey()) && attribute.getValue() instanceof AttributeValueLong value) {
                return value.getLongValue();
            }
        }
        return null;
    }
}
