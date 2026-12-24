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
import com.navercorp.pinpoint.common.server.trace.ServerTraceId;
import org.apache.hadoop.hbase.KeyValue;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Get;
import org.apache.hadoop.hbase.client.Result;
import org.apache.hadoop.hbase.util.Bytes;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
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

class W3cTraceLinkIndexDaoTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final long PARENT_SPAN_ID = 0x00f067aa0ba902b7L;
    private static final long NATIVE_SPAN_ID = 0x123456789abcdef0L;
    private static final String NATIVE_TRANSACTION_ID = "agent^100^1";

    @Test
    void decodeReturnsNativeTransactionAndSpanForW3cParent() {
        byte[] rowKey = Bytes.add(HexFormat.of().parseHex(TRACE_ID), Bytes.toBytes(PARENT_SPAN_ID));
        byte[] qualifier = Bytes.add(
                Bytes.toBytes(NATIVE_TRANSACTION_ID),
                new byte[]{0},
                Bytes.toBytes(NATIVE_SPAN_ID));
        KeyValue cell = new KeyValue(
                rowKey,
                HbaseTables.W3C_TRACE_LINK_INDEX.getName(),
                qualifier,
                1234L,
                KeyValue.Type.Put,
                new byte[0]);
        Result result = Result.create(List.of(cell));

        List<W3cTraceLinkIndexDao.W3cNativeTraceLink> links = W3cTraceLinkIndexDao.decode(result);

        assertEquals(1, links.size());
        assertEquals(PARENT_SPAN_ID, links.get(0).parentSpanId());
        assertEquals(ServerTraceId.of(NATIVE_TRANSACTION_ID), links.get(0).transactionId());
        assertEquals(NATIVE_SPAN_ID, links.get(0).spanId());
    }

    @Test
    void decodeIgnoresMalformedQualifier() {
        byte[] rowKey = Bytes.add(HexFormat.of().parseHex(TRACE_ID), Bytes.toBytes(PARENT_SPAN_ID));
        KeyValue cell = new KeyValue(
                rowKey,
                HbaseTables.W3C_TRACE_LINK_INDEX.getName(),
                Bytes.toBytes("invalid"),
                1234L,
                KeyValue.Type.Put,
                new byte[0]);
        Result result = Result.create(List.of(cell));

        assertTrue(W3cTraceLinkIndexDao.decode(result).isEmpty());
    }

    @Test
    void selectUsesOneMultiGetForAllDistinctParentSpanIds() throws Exception {
        HbaseOperations hbaseOperations = mock(HbaseOperations.class);
        TableNameProvider tableNameProvider = mock(TableNameProvider.class);
        TableName tableName = TableName.valueOf("test:w3c_trace_link_index");
        when(tableNameProvider.getTableName(HbaseTables.W3C_TRACE_LINK_INDEX.getTable())).thenReturn(tableName);

        byte[] traceId = HexFormat.of().parseHex(TRACE_ID);
        byte[] rowKey = Bytes.add(traceId, Bytes.toBytes(PARENT_SPAN_ID));
        byte[] qualifier = Bytes.add(
                Bytes.toBytes(NATIVE_TRANSACTION_ID),
                new byte[]{0},
                Bytes.toBytes(NATIVE_SPAN_ID));
        Result linkedResult = Result.create(List.of(new KeyValue(
                rowKey,
                HbaseTables.W3C_TRACE_LINK_INDEX.getName(),
                qualifier,
                1234L,
                KeyValue.Type.Put,
                new byte[0])));

        doAnswer(invocation -> {
            List<Get> gets = invocation.getArgument(1);
            assertEquals(2, gets.size(), "duplicate parent span IDs should be removed before multi-get");
            @SuppressWarnings("unchecked")
            RowMapper<List<W3cTraceLinkIndexDao.W3cNativeTraceLink>> mapper = invocation.getArgument(2);
            List<List<W3cTraceLinkIndexDao.W3cNativeTraceLink>> rows = new ArrayList<>();
            for (int i = 0; i < gets.size(); i++) {
                Result result = Arrays.equals(gets.get(i).getRow(), rowKey)
                        ? linkedResult
                        : Result.create(List.of());
                rows.add(mapper.mapRow(result, i));
            }
            return rows;
        }).when(hbaseOperations).get(eq(tableName), anyList(), any(RowMapper.class));

        W3cTraceLinkIndexDao dao = new W3cTraceLinkIndexDao(hbaseOperations, tableNameProvider);
        Map<Long, List<W3cTraceLinkIndexDao.W3cNativeTraceLink>> links =
                dao.select(traceId, List.of(PARENT_SPAN_ID, PARENT_SPAN_ID + 1, PARENT_SPAN_ID));

        assertEquals(1, links.size());
        assertEquals(1, links.get(PARENT_SPAN_ID).size());
        assertEquals(ServerTraceId.of(NATIVE_TRANSACTION_ID), links.get(PARENT_SPAN_ID).get(0).transactionId());
        assertEquals(NATIVE_SPAN_ID, links.get(PARENT_SPAN_ID).get(0).spanId());
        verify(hbaseOperations).get(eq(tableName), anyList(), any(RowMapper.class));
    }

}
