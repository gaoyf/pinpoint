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
import com.navercorp.pinpoint.common.hbase.RowMapper;
import com.navercorp.pinpoint.common.hbase.TableNameProvider;
import com.navercorp.pinpoint.common.server.trace.OtelServerTraceId;
import com.navercorp.pinpoint.common.server.trace.ServerTraceId;
import org.apache.hadoop.hbase.KeyValue;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Get;
import org.apache.hadoop.hbase.client.Result;
import org.apache.hadoop.hbase.util.Bytes;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NativeOtelTraceLinkIndexDaoTest {

    private static final String NATIVE_TRANSACTION_ID = "native-agent^1700000000000^17";
    private static final long NATIVE_SPAN_ID = 0x123456789abcdef0L;
    private static final long NATIVE_PARENT_SPAN_ID = 0x1020304050607080L;
    private static final String OTEL_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final long OTEL_SERVER_SPAN_ID = 0x00f067aa0ba902b7L;

    @Test
    void decodeReturnsOtelTraceForNativeClientSpan() {
        byte[] keyWithoutSalt = Bytes.add(Bytes.toBytes(NATIVE_TRANSACTION_ID), new byte[]{0}, Bytes.toBytes(NATIVE_SPAN_ID));
        byte salt = (byte) Math.floorMod(Arrays.hashCode(keyWithoutSalt), 256);
        byte[] rowKey = Bytes.add(new byte[]{salt}, keyWithoutSalt);
        byte[] qualifier = Bytes.add(
                java.util.HexFormat.of().parseHex(OTEL_TRACE_ID),
                Bytes.toBytes(OTEL_SERVER_SPAN_ID),
                Bytes.toBytes(NATIVE_PARENT_SPAN_ID));
        Result result = Result.create(List.of(new KeyValue(
                rowKey, HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getName(),
                qualifier, 1234L, KeyValue.Type.Put, new byte[0])));

        List<NativeOtelTraceLinkIndexDao.NativeOtelTraceLink> links = NativeOtelTraceLinkIndexDao.decode(result);

        assertEquals(1, links.size());
        assertEquals(NATIVE_SPAN_ID, links.get(0).nativeClientSpanId());
        assertEquals(NATIVE_PARENT_SPAN_ID, links.get(0).nativeParentSpanId());
        assertEquals(ServerTraceId.of(NATIVE_TRANSACTION_ID), links.get(0).nativeTransactionId());
        assertEquals(OtelServerTraceId.of(OTEL_TRACE_ID), links.get(0).otelTransactionId());
        assertEquals(OTEL_SERVER_SPAN_ID, links.get(0).otelServerSpanId());
    }

    @Test
    void decodeIgnoresMalformedQualifier() {
        byte[] keyWithoutSalt = Bytes.add(Bytes.toBytes(NATIVE_TRANSACTION_ID), new byte[]{0}, Bytes.toBytes(NATIVE_SPAN_ID));
        byte salt = (byte) Math.floorMod(Arrays.hashCode(keyWithoutSalt), 256);
        byte[] rowKey = Bytes.add(new byte[]{salt}, keyWithoutSalt);
        Result result = Result.create(List.of(new KeyValue(
                rowKey, HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getName(),
                Bytes.toBytes("invalid"), 1234L, KeyValue.Type.Put, new byte[0])));
        assertTrue(NativeOtelTraceLinkIndexDao.decode(result).isEmpty());
    }

    @Test
    void selectUsesOneMultiGetForDistinctNativeSpanIds() throws Exception {
        HbaseOperations hbaseOperations = mock(HbaseOperations.class);
        TableNameProvider tableNameProvider = mock(TableNameProvider.class);
        TableName tableName = TableName.valueOf("test:native_otel_trace_link_index");
        when(tableNameProvider.getTableName(HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getTable())).thenReturn(tableName);

        byte[] keyWithoutSalt = Bytes.add(Bytes.toBytes(NATIVE_TRANSACTION_ID), new byte[]{0}, Bytes.toBytes(NATIVE_SPAN_ID));
        byte salt = (byte) Math.floorMod(Arrays.hashCode(keyWithoutSalt), 256);
        byte[] rowKey = Bytes.add(new byte[]{salt}, keyWithoutSalt);
        byte[] qualifier = Bytes.add(java.util.HexFormat.of().parseHex(OTEL_TRACE_ID),
                Bytes.toBytes(OTEL_SERVER_SPAN_ID), Bytes.toBytes(NATIVE_PARENT_SPAN_ID));
        Result linkedResult = Result.create(List.of(new KeyValue(
                rowKey, HbaseTables.NATIVE_OTEL_TRACE_LINK_INDEX.getName(),
                qualifier, 1234L, KeyValue.Type.Put, new byte[0])));

        doAnswer(invocation -> {
            List<Get> gets = invocation.getArgument(1);
            assertEquals(2, gets.size());
            @SuppressWarnings("unchecked")
            RowMapper<List<NativeOtelTraceLinkIndexDao.NativeOtelTraceLink>> mapper = invocation.getArgument(2);
            List<List<NativeOtelTraceLinkIndexDao.NativeOtelTraceLink>> rows = new ArrayList<>();
            for (int i = 0; i < gets.size(); i++) {
                Result result = Arrays.equals(gets.get(i).getRow(), rowKey) ? linkedResult : Result.create(List.of());
                rows.add(mapper.mapRow(result, i));
            }
            return rows;
        }).when(hbaseOperations).get(eq(tableName), anyList(), any(RowMapper.class));

        NativeOtelTraceLinkIndexDao dao = new NativeOtelTraceLinkIndexDao(hbaseOperations, tableNameProvider);
        Map<Long, List<NativeOtelTraceLinkIndexDao.NativeOtelTraceLink>> links = dao.select(
                ServerTraceId.of(NATIVE_TRANSACTION_ID),
                List.of(NATIVE_SPAN_ID, NATIVE_SPAN_ID + 1, NATIVE_SPAN_ID));

        assertEquals(1, links.size());
        assertEquals(1, links.get(NATIVE_SPAN_ID).size());
        assertEquals(OTEL_SERVER_SPAN_ID, links.get(NATIVE_SPAN_ID).get(0).otelServerSpanId());
        verify(hbaseOperations).get(eq(tableName), anyList(), any(RowMapper.class));
    }
}
