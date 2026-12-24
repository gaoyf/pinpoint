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
import com.navercorp.pinpoint.common.hbase.async.HbasePutWriter;
import com.navercorp.pinpoint.common.server.bo.AttributeBo;
import com.navercorp.pinpoint.common.server.bo.SpanBo;
import com.navercorp.pinpoint.common.server.trace.ServerTraceId;
import com.navercorp.pinpoint.common.trace.attribute.AttributeValue;
import org.apache.hadoop.hbase.Cell;
import org.apache.hadoop.hbase.CellUtil;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.util.Bytes;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HbaseW3cTraceLinkIndexDaoTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String PARENT_SPAN_ID = "00f067aa0ba902b7";

    @Test
    void insertWritesW3cParentKeyAndNativeSpanIdentity() {
        HbasePutWriter putWriter = mock(HbasePutWriter.class);
        TableNameProvider tableNameProvider = mock(TableNameProvider.class);
        TableName tableName = TableName.valueOf("W3CTraceLinkIndex");
        when(tableNameProvider.getTableName(HbaseTables.W3C_TRACE_LINK_INDEX.getTable())).thenReturn(tableName);

        HbaseW3cTraceLinkIndexDao dao = new HbaseW3cTraceLinkIndexDao(putWriter, tableNameProvider);
        SpanBo span = nativeSpan();
        span.addAttribute(new AttributeBo(HbaseW3cTraceLinkIndexDao.W3C_TRACE_ID_ATTRIBUTE, AttributeValue.of(TRACE_ID)));
        span.addAttribute(new AttributeBo(HbaseW3cTraceLinkIndexDao.W3C_PARENT_SPAN_ID_ATTRIBUTE, AttributeValue.of(PARENT_SPAN_ID)));

        when(putWriter.put(eq(tableName), org.mockito.ArgumentMatchers.any(Put.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        dao.insert(span);

        ArgumentCaptor<Put> putCaptor = ArgumentCaptor.forClass(Put.class);
        verify(putWriter).put(eq(tableName), putCaptor.capture());

        Put put = putCaptor.getValue();
        assertArrayEquals(HexFormat.of().parseHex(TRACE_ID + PARENT_SPAN_ID), put.getRow());

        Cell cell = put.getFamilyCellMap().values().iterator().next().get(0);
        byte[] qualifier = CellUtil.cloneQualifier(cell);
        byte[] expectedQualifier = Bytes.add(
                Bytes.toBytes(span.getTransactionId().toString()),
                new byte[]{0},
                ByteBuffer.allocate(Long.BYTES).putLong(span.getSpanId()).array());
        assertArrayEquals(expectedQualifier, qualifier);
        assertEquals(1234L, cell.getTimestamp());
    }

    @Test
    void ignoreSpanWithoutW3cAttributes() {
        HbasePutWriter putWriter = mock(HbasePutWriter.class);
        TableNameProvider tableNameProvider = mock(TableNameProvider.class);
        HbaseW3cTraceLinkIndexDao dao = new HbaseW3cTraceLinkIndexDao(putWriter, tableNameProvider);

        dao.insert(nativeSpan());

        verify(putWriter, never()).put(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(Put.class));
    }

    @Test
    void ignoreInvalidW3cIdentifiers() {
        HbasePutWriter putWriter = mock(HbasePutWriter.class);
        TableNameProvider tableNameProvider = mock(TableNameProvider.class);
        HbaseW3cTraceLinkIndexDao dao = new HbaseW3cTraceLinkIndexDao(putWriter, tableNameProvider);
        SpanBo span = nativeSpan();
        span.addAttribute(new AttributeBo(HbaseW3cTraceLinkIndexDao.W3C_TRACE_ID_ATTRIBUTE, AttributeValue.of("not-a-trace-id")));
        span.addAttribute(new AttributeBo(HbaseW3cTraceLinkIndexDao.W3C_PARENT_SPAN_ID_ATTRIBUTE, AttributeValue.of(PARENT_SPAN_ID)));

        dao.insert(span);

        verify(putWriter, never()).put(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(Put.class));
    }

    private static SpanBo nativeSpan() {
        SpanBo span = new SpanBo();
        span.setTransactionId(ServerTraceId.of("agent^100^1"));
        span.setSpanId(0x123456789abcdef0L);
        span.setCollectorAcceptTime(1234L);
        return span;
    }
}
