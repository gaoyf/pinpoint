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
import com.navercorp.pinpoint.common.server.bo.TraceSourceType;
import com.navercorp.pinpoint.common.server.trace.OtelServerTraceId;
import com.navercorp.pinpoint.common.server.trace.SpanOwner;
import com.navercorp.pinpoint.common.trace.ServiceType;
import com.navercorp.pinpoint.common.trace.attribute.AttributeValue;
import org.apache.hadoop.hbase.Cell;
import org.apache.hadoop.hbase.CellUtil;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.util.Bytes;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NativeOtelTraceLinkIndexDaoTest {

    private static final String OTEL_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String NATIVE_TRANSACTION_ID = "native-agent^1700000000000^17";
    private static final long NATIVE_SPAN_ID = 0x123456789abcdef0L;
    private static final long NATIVE_PARENT_SPAN_ID = 0x1020304050607080L;
    private static final long OTEL_SERVER_SPAN_ID = 0x00f067aa0ba902b7L;

    @Test
    void insertWritesNativeCallKeyAndOtelServerIdentity() {
        HbasePutWriter putWriter = mock(HbasePutWriter.class);
        TableNameProvider tableNameProvider = mock(TableNameProvider.class);
        TableName tableName = TableName.valueOf("NativeOtelTraceLinkIndex");
        when(tableNameProvider.getTableName(HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getTable())).thenReturn(tableName);
        when(putWriter.put(eq(tableName), any(Put.class))).thenReturn(CompletableFuture.completedFuture(null));

        SpanBo span = otelServerSpan();
        span.addAttribute(new AttributeBo(NativeOtelTraceLinkIndexDao.ATTRIBUTE_TRANSACTION_ID,
                AttributeValue.of(NATIVE_TRANSACTION_ID)));
        span.addAttribute(new AttributeBo(NativeOtelTraceLinkIndexDao.ATTRIBUTE_SPAN_ID, AttributeValue.of(NATIVE_SPAN_ID)));
        span.addAttribute(new AttributeBo(NativeOtelTraceLinkIndexDao.ATTRIBUTE_PARENT_SPAN_ID, AttributeValue.of(NATIVE_PARENT_SPAN_ID)));

        NativeOtelTraceLinkIndexDao dao = new NativeOtelTraceLinkIndexDao(putWriter, tableNameProvider);
        dao.insert(span);

        ArgumentCaptor<Put> putCaptor = ArgumentCaptor.forClass(Put.class);
        verify(putWriter).put(eq(tableName), putCaptor.capture());
        Put put = putCaptor.getValue();

        byte[] keyWithoutSalt = Bytes.add(Bytes.toBytes(NATIVE_TRANSACTION_ID), new byte[]{0}, Bytes.toBytes(NATIVE_SPAN_ID));
        byte expectedSalt = (byte) Math.floorMod(Arrays.hashCode(keyWithoutSalt), 256);
        assertArrayEquals(Bytes.add(new byte[]{expectedSalt}, keyWithoutSalt), put.getRow());

        Cell cell = put.getFamilyCellMap().values().iterator().next().get(0);
        assertArrayEquals(Bytes.add(HexFormat.of().parseHex(OTEL_TRACE_ID),
                Bytes.toBytes(OTEL_SERVER_SPAN_ID), Bytes.toBytes(NATIVE_PARENT_SPAN_ID)),
                CellUtil.cloneQualifier(cell));
    }

    @Test
    void ignoresSpanWithoutNativeContext() {
        HbasePutWriter putWriter = mock(HbasePutWriter.class);
        NativeOtelTraceLinkIndexDao dao = new NativeOtelTraceLinkIndexDao(
                putWriter, mock(TableNameProvider.class));

        dao.insert(otelServerSpan());

        verify(putWriter, never()).put(any(), any(Put.class));
    }

    @Test
    void ignoresNonRootOrNonServerOtelSpan() {
        HbasePutWriter putWriter = mock(HbasePutWriter.class);
        NativeOtelTraceLinkIndexDao dao = new NativeOtelTraceLinkIndexDao(
                putWriter, mock(TableNameProvider.class));
        SpanBo span = otelServerSpan();
        span.setParentSpanId(0x111L);
        span.addAttribute(new AttributeBo(NativeOtelTraceLinkIndexDao.ATTRIBUTE_TRANSACTION_ID,
                AttributeValue.of(NATIVE_TRANSACTION_ID)));
        span.addAttribute(new AttributeBo(NativeOtelTraceLinkIndexDao.ATTRIBUTE_SPAN_ID, AttributeValue.of(NATIVE_SPAN_ID)));
        span.addAttribute(new AttributeBo(NativeOtelTraceLinkIndexDao.ATTRIBUTE_PARENT_SPAN_ID, AttributeValue.of(NATIVE_PARENT_SPAN_ID)));

        dao.insert(span);

        verify(putWriter, never()).put(any(), any(Put.class));
    }

    private static SpanBo otelServerSpan() {
        SpanOwner owner = new SpanOwner();
        owner.setAgentId("otel-server");
        owner.setApplicationName("otel-server");
        SpanBo span = new SpanBo(TraceSourceType.OPENTELEMETRY, owner);
        span.setTransactionId(OtelServerTraceId.of(OTEL_TRACE_ID));
        span.setSpanId(OTEL_SERVER_SPAN_ID);
        span.setParentSpanId(-1L);
        span.setServiceType(ServiceType.OPENTELEMETRY_SERVER.getCode());
        span.setCollectorAcceptTime(1234L);
        return span;
    }
}
