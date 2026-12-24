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

package com.navercorp.pinpoint.web.trace.service;

import com.navercorp.pinpoint.common.hbase.bo.ColumnGetCount;
import com.navercorp.pinpoint.common.server.bo.ApiMetaDataBo;
import com.navercorp.pinpoint.common.server.bo.AnnotationBo;
import com.navercorp.pinpoint.common.server.bo.SpanBo;
import com.navercorp.pinpoint.common.server.bo.SpanEventBo;
import com.navercorp.pinpoint.common.server.bo.SpanOwner;
import com.navercorp.pinpoint.common.server.bo.TraceSourceType;
import com.navercorp.pinpoint.common.server.trace.OtelServerTraceId;
import com.navercorp.pinpoint.common.server.trace.PinpointServerTraceId;
import com.navercorp.pinpoint.common.server.trace.ServerTraceId;
import com.navercorp.pinpoint.common.trace.AnnotationKey;
import com.navercorp.pinpoint.common.trace.ServiceType;
import com.navercorp.pinpoint.io.SpanVersion;
import com.navercorp.pinpoint.loader.service.ServiceTypeRegistryService;
import com.navercorp.pinpoint.web.dao.ApiMetaDataDao;
import com.navercorp.pinpoint.web.dao.SqlMetaDataDao;
import com.navercorp.pinpoint.web.dao.SqlUidMetaDataDao;
import com.navercorp.pinpoint.web.dao.StringMetaDataDao;
import com.navercorp.pinpoint.web.service.AgentInfoService;
import com.navercorp.pinpoint.web.service.FetchResult;
import com.navercorp.pinpoint.web.trace.dao.TraceDao;
import com.navercorp.pinpoint.web.trace.dao.hbase.W3cTraceLinkIndexDao;
import com.navercorp.pinpoint.web.trace.dao.hbase.NativeOtelTraceLinkIndexDao;
import com.navercorp.pinpoint.web.trace.dao.hbase.NativeOtelTraceLinkIndexDao.NativeOtelTraceLink;
import com.navercorp.pinpoint.web.trace.dao.hbase.W3cTraceLinkIndexDao.W3cNativeTraceLink;
import com.navercorp.pinpoint.web.trace.span.Align;
import com.navercorp.pinpoint.web.trace.span.TraceState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class W3cMixedTraceSpanServiceTest {

    private static final ColumnGetCount UNLIMITED = ColumnGetCount.UNLIMITED_COLUMN_GET_COUNT;
    private static final Predicate<SpanBo> INCLUDE_ALL = span -> true;

    private TraceDao traceDao;
    private W3cTraceLinkIndexDao linkIndexDao;
    private NativeOtelTraceLinkIndexDao nativeOtelLinkIndexDao;
    private ApiMetaDataDao apiMetaDataDao;
    private AgentInfoService agentInfoService;
    private SpanServiceImpl spanService;

    @BeforeEach
    void setUp() {
        traceDao = mock(TraceDao.class);
        linkIndexDao = mock(W3cTraceLinkIndexDao.class);
        nativeOtelLinkIndexDao = mock(NativeOtelTraceLinkIndexDao.class);
        when(linkIndexDao.select(any(byte[].class), anyCollection())).thenReturn(Map.of());
        when(nativeOtelLinkIndexDao.select(any(ServerTraceId.class), anyCollection())).thenReturn(Map.of());
        apiMetaDataDao = mock(ApiMetaDataDao.class);
        SqlMetaDataDao sqlMetaDataDao = mock(SqlMetaDataDao.class);
        SqlUidMetaDataDao sqlUidMetaDataDao = mock(SqlUidMetaDataDao.class);
        StringMetaDataDao stringMetaDataDao = mock(StringMetaDataDao.class);
        ServiceTypeRegistryService serviceTypeRegistryService = mock(ServiceTypeRegistryService.class);
        agentInfoService = mock(AgentInfoService.class);

        when(serviceTypeRegistryService.findServiceType(anyInt())).thenReturn(ServiceType.UNKNOWN);
        when(serviceTypeRegistryService.findServiceType(ServiceType.OPENTELEMETRY_HTTP_CLIENT.getCode())).thenReturn(ServiceType.OPENTELEMETRY_HTTP_CLIENT);
        when(serviceTypeRegistryService.findServiceTypeByName(anyString())).thenReturn(ServiceType.UNKNOWN);
        when(agentInfoService.findAgentInfo(anyString(), anyLong(), anyLong())).thenReturn(null);
        when(apiMetaDataDao.getApiMetaData(ArgumentMatchers.<List<ApiMetaDataDao.ApiMetaDataKey>>any()))
                .thenAnswer(invocation -> {
                    List<ApiMetaDataDao.ApiMetaDataKey> keys = invocation.getArgument(0);
                    return keys.stream().map(key -> List.<ApiMetaDataBo>of()).collect(Collectors.toList());
                });

        spanService = new SpanServiceImpl(
                traceDao,
                Optional.of(linkIndexDao),
                Optional.of(nativeOtelLinkIndexDao),
                sqlMetaDataDao,
                sqlUidMetaDataDao,
                Optional.empty(),
                apiMetaDataDao,
                stringMetaDataDao,
                serviceTypeRegistryService,
                agentInfoService);
    }


    @Test
    void displaysNativeCallerAndOtelServerAsOneNestedCallTree() {
        PinpointServerTraceId nativeTraceId = new PinpointServerTraceId("native-a", 1000L, 1L);
        OtelServerTraceId otelTraceId = OtelServerTraceId.of("44444444444444444444444444444444");
        long nativeParentSpanId = 0x41L;
        long nativeClientSpanId = 0x42L;
        long otelServerSpanId = 0x51L;

        SpanBo nativeRoot = span(TraceSourceType.PINPOINT, nativeTraceId, "native-a",
                nativeParentSpanId, -1L, 1000L);
        SpanEventBo clientEvent = new SpanEventBo();
        clientEvent.setSequence((short) 0);
        clientEvent.setDepth(1);
        clientEvent.setServiceType(ServiceType.OPENTELEMETRY_HTTP_CLIENT.getCode());
        clientEvent.setNextSpanId(nativeClientSpanId);
        clientEvent.setTraceTime((int) SpanVersion.TRACE_V1, 10, 20);
        nativeRoot.addSpanEvent(clientEvent);

        SpanBo otelServer = span(TraceSourceType.OPENTELEMETRY, otelTraceId, "otel-b",
                otelServerSpanId, -1L, 1100L);
        otelServer.setServiceType(ServiceType.OPENTELEMETRY_SERVER.getCode());

        stubTrace(nativeTraceId, nativeRoot);
        stubTrace(otelTraceId, otelServer);
        when(nativeOtelLinkIndexDao.select(eq(nativeTraceId), anyCollection())).thenReturn(Map.of(
                nativeClientSpanId,
                List.of(new NativeOtelTraceLink(nativeClientSpanId, nativeParentSpanId,
                        nativeTraceId, otelTraceId, otelServerSpanId))));

        SpanResult result = spanService.selectSpan(nativeTraceId, INCLUDE_ALL);

        assertEquals(TraceState.State.COMPLETE, result.traceState());
        List<Align> aligns = result.callTree().values();
        assertEquals(3, aligns.size());
        assertEquals(nativeParentSpanId, aligns.get(0).getSpanId());
        assertEquals(false, aligns.get(1).isSpan());
        assertEquals(nativeClientSpanId, aligns.get(1).getSpanEventBo().getNextSpanId());
        assertEquals(otelServerSpanId, aligns.get(2).getSpanId());
        assertEquals(2, aligns.get(2).getDepth());
    }

    @Test
    void selectSpanDisplaysW3cParentChildAndNativeAgentInOneTree() {
        OtelServerTraceId w3cTraceId = OtelServerTraceId.of("55555555555555555555555555555555");
        PinpointServerTraceId nativeTraceId = new PinpointServerTraceId("native-d", 1000L, 1L);

        SpanBo w3cRoot = span(TraceSourceType.OPENTELEMETRY, w3cTraceId, "otel-root", 0x51L, -1L, 1000L);
        SpanBo w3cChild = span(TraceSourceType.OPENTELEMETRY, w3cTraceId, "otel-child", 0x52L, 0x51L, 1050L);
        SpanBo nativeChild = span(TraceSourceType.PINPOINT, nativeTraceId, "native-d", 0x53L, -1L, 1100L);

        stubTrace(w3cTraceId, w3cRoot, w3cChild);
        stubTrace(nativeTraceId, nativeChild);
        when(linkIndexDao.select(ArgumentMatchers.<byte[]>any(), anyCollection())).thenAnswer(invocation -> {
            byte[] traceId = invocation.getArgument(0);
            Collection<Long> parentSpanIds = invocation.getArgument(1);
            if (Arrays.equals(traceId, w3cTraceId.getId()) && parentSpanIds.contains(w3cChild.getSpanId())) {
                return Map.of(w3cChild.getSpanId(),
                        List.of(new W3cNativeTraceLink(w3cChild.getSpanId(), nativeTraceId, nativeChild.getSpanId())));
            }
            return Map.of();
        });

        SpanResult result = spanService.selectSpan(w3cTraceId, INCLUDE_ALL);

        assertCallTree(result, w3cRoot, w3cChild, nativeChild);
    }

    @Test
    void linksNativeServerUnderOtelClientSpanEvent() {
        OtelServerTraceId w3cTraceId = OtelServerTraceId.of("66666666666666666666666666666666");
        PinpointServerTraceId nativeTraceId = new PinpointServerTraceId("native-e", 1000L, 1L);
        long w3cRootSpanId = 0x61L;
        long w3cClientSpanId = 0x62L;
        long nativeServerSpanId = 0x63L;

        SpanBo w3cRoot = span(TraceSourceType.OPENTELEMETRY, w3cTraceId, "otel-a",
                w3cRootSpanId, -1L, 1000L);
        SpanEventBo clientEvent = new SpanEventBo();
        clientEvent.setSequence((short) 0);
        clientEvent.setDepth(1);
        clientEvent.setServiceType(ServiceType.OPENTELEMETRY_HTTP_CLIENT.getCode());
        clientEvent.setTraceTime((int) SpanVersion.TRACE_V1, 10, 20);
        clientEvent.addAnnotation(AnnotationBo.of(AnnotationKey.OPENTELEMETRY_SPAN_ID.getCode(), w3cClientSpanId));
        clientEvent.addAnnotation(AnnotationBo.of(AnnotationKey.OPENTELEMETRY_PARENT_SPAN_ID.getCode(), w3cRootSpanId));
        w3cRoot.addSpanEvent(clientEvent);

        SpanBo nativeServer = span(TraceSourceType.PINPOINT, nativeTraceId, "native-e",
                nativeServerSpanId, -1L, 1100L);

        stubTrace(w3cTraceId, w3cRoot);
        stubTrace(nativeTraceId, nativeServer);
        when(linkIndexDao.select(any(byte[].class), anyCollection())).thenReturn(Map.of(
                w3cClientSpanId,
                List.of(new W3cNativeTraceLink(w3cClientSpanId, nativeTraceId, nativeServerSpanId))));

        SpanResult result = spanService.selectSpan(w3cTraceId, INCLUDE_ALL);

        assertEquals(TraceState.State.COMPLETE, result.traceState());
        List<Align> aligns = result.callTree().values();
        assertEquals(3, aligns.size());
        assertEquals(w3cRootSpanId, aligns.get(0).getSpanId());
        assertEquals(false, aligns.get(1).isSpan());
        assertEquals(w3cClientSpanId, aligns.get(1).getOpenTelemetrySpanId());
        assertEquals(nativeServerSpanId, aligns.get(2).getSpanId());
        assertEquals(2, aligns.get(2).getDepth());
    }

    @Test
    void displaysW3cAgentW3cAsOneNestedCallTree() {
        OtelServerTraceId upstreamW3cTraceId = OtelServerTraceId.of("11111111111111111111111111111111");
        PinpointServerTraceId nativeAgentTraceId = new PinpointServerTraceId("native-b", 1000L, 1L);
        OtelServerTraceId downstreamW3cTraceId = OtelServerTraceId.of("33333333333333333333333333333333");

        long upstreamW3cSpanId = 0x11L;
        long nativeAgentSpanId = 0x22L;
        long nativeParentSpanId = nativeAgentSpanId;
        long nativeClientSpanId = 0x24L;
        long downstreamW3cSpanId = 0x33L;

        SpanBo upstreamW3cSpan = span(TraceSourceType.OPENTELEMETRY, upstreamW3cTraceId,
                "otel-a", upstreamW3cSpanId, -1L, 1000L);

        SpanBo nativeAgentSpan = span(TraceSourceType.PINPOINT, nativeAgentTraceId,
                "native-b", nativeAgentSpanId, -1L, 1100L);
        SpanEventBo nativeClientEvent = new SpanEventBo();
        nativeClientEvent.setSequence((short) 0);
        nativeClientEvent.setDepth(1);
        nativeClientEvent.setServiceType(ServiceType.OPENTELEMETRY_HTTP_CLIENT.getCode());
        nativeClientEvent.setNextSpanId(nativeClientSpanId);
        nativeClientEvent.setTraceTime((int) SpanVersion.TRACE_V1, 10, 20);
        nativeAgentSpan.addSpanEvent(nativeClientEvent);

        SpanBo downstreamW3cSpan = span(TraceSourceType.OPENTELEMETRY, downstreamW3cTraceId,
                "otel-c", downstreamW3cSpanId, -1L, 1200L);
        downstreamW3cSpan.setServiceType(ServiceType.OPENTELEMETRY_SERVER.getCode());

        stubTrace(upstreamW3cTraceId, upstreamW3cSpan);
        stubTrace(nativeAgentTraceId, nativeAgentSpan);
        stubTrace(downstreamW3cTraceId, downstreamW3cSpan);

        // OTel A -> Native B is resolved by the W3C trace-link index.
        when(linkIndexDao.select(any(byte[].class), anyCollection())).thenAnswer(invocation -> {
            byte[] traceId = invocation.getArgument(0);
            Collection<Long> parentSpanIds = invocation.getArgument(1);
            if (Arrays.equals(traceId, upstreamW3cTraceId.getId())
                    && parentSpanIds.contains(upstreamW3cSpanId)) {
                return Map.of(upstreamW3cSpanId,
                        List.of(new W3cNativeTraceLink(upstreamW3cSpanId,
                                nativeAgentTraceId, nativeAgentSpanId)));
            }
            return Map.of();
        });

        // Native B -> OTel C must be resolved by the Native-to-OTel reverse index.
        when(nativeOtelLinkIndexDao.select(eq(nativeAgentTraceId), anyCollection())).thenReturn(Map.of(
                nativeClientSpanId,
                List.of(new NativeOtelTraceLink(nativeClientSpanId, nativeParentSpanId,
                        nativeAgentTraceId, downstreamW3cTraceId, downstreamW3cSpanId))));

        SpanResult result = spanService.selectSpan(upstreamW3cTraceId, INCLUDE_ALL);

        assertEquals(TraceState.State.COMPLETE, result.traceState());
        List<Align> aligns = result.callTree().values();
        assertEquals(4, aligns.size(), "both index lookups must produce one nested W3C -> Native -> W3C tree");
        assertEquals(upstreamW3cSpanId, aligns.get(0).getSpanId());
        assertEquals(nativeAgentSpanId, aligns.get(1).getSpanId());
        assertEquals(1, aligns.get(1).getDepth());
        assertEquals(false, aligns.get(2).isSpan());
        assertEquals(nativeClientSpanId, aligns.get(2).getSpanEventBo().getNextSpanId());
        assertEquals(downstreamW3cSpanId, aligns.get(3).getSpanId());
        assertEquals(3, aligns.get(3).getDepth());
    }

    @Test
    void displaysAgentW3cAgentAsOneNestedCallTree() {
        PinpointServerTraceId nativeUpstreamTraceId = new PinpointServerTraceId("native-a", 1000L, 1L);
        OtelServerTraceId middleW3cTraceId = OtelServerTraceId.of("22222222222222222222222222222222");
        PinpointServerTraceId nativeDownstreamTraceId = new PinpointServerTraceId("native-c", 1000L, 1L);

        long nativeParentSpanId = 0x41L;
        long nativeClientSpanId = 0x44L;
        long middleOtelServerSpanId = 0x42L;
        long middleOtelClientSpanId = 0x45L;
        long nativeDownstreamSpanId = 0x43L;

        SpanBo nativeUpstreamSpan = span(TraceSourceType.PINPOINT, nativeUpstreamTraceId,
                "native-a", nativeParentSpanId, -1L, 1000L);
        SpanEventBo nativeClientEvent = new SpanEventBo();
        nativeClientEvent.setSequence((short) 0);
        nativeClientEvent.setDepth(1);
        nativeClientEvent.setServiceType(ServiceType.OPENTELEMETRY_HTTP_CLIENT.getCode());
        nativeClientEvent.setNextSpanId(nativeClientSpanId);
        nativeClientEvent.setTraceTime((int) SpanVersion.TRACE_V1, 10, 20);
        nativeUpstreamSpan.addSpanEvent(nativeClientEvent);

        SpanBo middleW3cSpan = span(TraceSourceType.OPENTELEMETRY, middleW3cTraceId, "otel-b",
                middleOtelServerSpanId, -1L, 1100L);
        middleW3cSpan.setServiceType(ServiceType.OPENTELEMETRY_SERVER.getCode());
        SpanEventBo middleOtelClientEvent = new SpanEventBo();
        middleOtelClientEvent.setSequence((short) 0);
        middleOtelClientEvent.setDepth(1);
        middleOtelClientEvent.setServiceType(ServiceType.OPENTELEMETRY_HTTP_CLIENT.getCode());
        middleOtelClientEvent.setTraceTime((int) SpanVersion.TRACE_V1, 10, 20);
        middleOtelClientEvent.addAnnotation(AnnotationBo.of(
                AnnotationKey.OPENTELEMETRY_SPAN_ID.getCode(), middleOtelClientSpanId));
        middleOtelClientEvent.addAnnotation(AnnotationBo.of(
                AnnotationKey.OPENTELEMETRY_PARENT_SPAN_ID.getCode(), middleOtelServerSpanId));
        middleW3cSpan.addSpanEvent(middleOtelClientEvent);

        SpanBo nativeDownstreamSpan = span(TraceSourceType.PINPOINT, nativeDownstreamTraceId,
                "native-c", nativeDownstreamSpanId, -1L, 1200L);

        stubTrace(nativeUpstreamTraceId, nativeUpstreamSpan);
        stubTrace(middleW3cTraceId, middleW3cSpan);
        stubTrace(nativeDownstreamTraceId, nativeDownstreamSpan);

        // Native -> OTel is resolved only by the new reverse index, not by an explicit Link.
        when(nativeOtelLinkIndexDao.select(eq(nativeUpstreamTraceId), anyCollection())).thenReturn(Map.of(
                nativeClientSpanId,
                List.of(new NativeOtelTraceLink(nativeClientSpanId, nativeParentSpanId,
                        nativeUpstreamTraceId, middleW3cTraceId, middleOtelServerSpanId))));

        // OTel -> Native is resolved by the W3C trace-link index from the OTel CLIENT SpanEvent.
        when(linkIndexDao.select(any(byte[].class), anyCollection())).thenAnswer(invocation -> {
            byte[] traceId = invocation.getArgument(0);
            Collection<Long> parentSpanIds = invocation.getArgument(1);
            if (Arrays.equals(traceId, middleW3cTraceId.getId()) && parentSpanIds.contains(middleOtelClientSpanId)) {
                return Map.of(middleOtelClientSpanId,
                        List.of(new W3cNativeTraceLink(middleOtelClientSpanId,
                                nativeDownstreamTraceId, nativeDownstreamSpanId)));
            }
            return Map.of();
        });

        SpanResult result = spanService.selectSpan(nativeUpstreamTraceId, INCLUDE_ALL);

        assertEquals(TraceState.State.COMPLETE, result.traceState());
        List<Align> aligns = result.callTree().values();
        assertEquals(5, aligns.size(), "all three systems and both client calls must be visible");
        assertEquals(nativeParentSpanId, aligns.get(0).getSpanId());
        assertEquals(false, aligns.get(1).isSpan());
        assertEquals(nativeClientSpanId, aligns.get(1).getSpanEventBo().getNextSpanId());
        assertEquals(middleOtelServerSpanId, aligns.get(2).getSpanId());
        assertEquals(2, aligns.get(2).getDepth());
        assertEquals(false, aligns.get(3).isSpan());
        assertEquals(middleOtelClientSpanId, aligns.get(3).getOpenTelemetrySpanId());
        assertEquals(nativeDownstreamSpanId, aligns.get(4).getSpanId());
        assertEquals(4, aligns.get(4).getDepth());
    }

    private void stubTrace(ServerTraceId transactionId, SpanBo... spans) {
        List<SpanBo> spanList = List.of(spans);
        when(traceDao.selectSpan(ArgumentMatchers.eq(transactionId), ArgumentMatchers.<ColumnGetCount>any()))
                .thenReturn(new FetchResult<>(spanList.size(), spanList));
    }

    private SpanBo span(TraceSourceType sourceType, ServerTraceId transactionId,
                        String agentId, long spanId, long parentSpanId, long startTime) {
        SpanOwner owner = new SpanOwner();
        owner.setApplicationName("mixed-trace-test");
        owner.setAgentId(agentId);
        owner.setAgentStartTime(1000L);

        SpanBo span = new SpanBo(sourceType, owner);
        span.setTransactionId(transactionId);
        span.setSpanId(spanId);
        span.setParentSpanId(parentSpanId);
        span.setTraceTime((int) SpanVersion.TRACE_V1, startTime, 100);
        return span;
    }

    private void assertCallTree(SpanResult result, SpanBo... expectedSpans) {
        assertEquals(TraceState.State.COMPLETE, result.traceState(), "all linked trace segments should resolve");
        List<Align> aligns = result.callTree().values();
        assertEquals(expectedSpans.length, aligns.size(), "all mixed spans must be present in the Web call tree");
        for (int i = 0; i < expectedSpans.length; i++) {
            assertEquals(expectedSpans[i].getSpanId(), aligns.get(i).getSpanId(), "span order at index " + i);
            assertEquals(i, aligns.get(i).getDepth(), "call-tree depth at index " + i);
        }
    }
}
