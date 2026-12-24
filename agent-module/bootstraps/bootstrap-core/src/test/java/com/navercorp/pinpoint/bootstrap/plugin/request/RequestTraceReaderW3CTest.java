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

package com.navercorp.pinpoint.bootstrap.plugin.request;

import com.navercorp.pinpoint.bootstrap.context.SpanRecorder;
import com.navercorp.pinpoint.bootstrap.context.Trace;
import com.navercorp.pinpoint.bootstrap.context.TraceContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequestTraceReaderW3CTest {

    private static final String TRACEPARENT =
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void shouldRecordW3CParentOnNativeTrace() {
        TraceContext traceContext = mock(TraceContext.class);
        Trace trace = mock(Trace.class);
        SpanRecorder spanRecorder = mock(SpanRecorder.class);
        ServerRequestWrapper request = mock(ServerRequestWrapper.class);

        when(trace.canSampled()).thenReturn(true);
        when(trace.getSpanRecorder()).thenReturn(spanRecorder);
        when(traceContext.newTraceObject((String) null)).thenReturn(trace);
        when(request.getHeader("traceparent")).thenReturn(TRACEPARENT);

        RequestTraceReader<ServerRequestWrapper> reader =
                new RequestTraceReader<>(traceContext, new ServerRequestWrapperAdaptor());

        assertSame(trace, reader.read(request));
        verify(spanRecorder).recordAttribute(
                "pinpoint.w3c.trace_id", "4bf92f3577b34da6a3ce929d0e0e4736");
        verify(spanRecorder).recordAttribute(
                "pinpoint.w3c.parent_span_id", "00f067aa0ba902b7");
    }

    @Test
    void shouldUseLocalSamplingPolicyWhenSamplingHeaderIsAbsent() {
        TraceContext traceContext = mock(TraceContext.class);
        Trace trace = mock(Trace.class);
        ServerRequestWrapper request = mock(ServerRequestWrapper.class);

        when(trace.canSampled()).thenReturn(true);
        when(traceContext.newTraceObject((String) null)).thenReturn(trace);

        RequestTraceReader<ServerRequestWrapper> reader =
                new RequestTraceReader<>(traceContext, new ServerRequestWrapperAdaptor());

        assertSame(trace, reader.read(request));
        verify(traceContext).newTraceObject((String) null);
        verify(traceContext, never()).disableSampling();
    }
}
