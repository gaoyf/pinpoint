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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class W3CTraceParentTest {

    private static final String VALID_TRACEPARENT =
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void parseValidTraceParent() {
        W3CTraceParent traceParent = W3CTraceParent.parse(VALID_TRACEPARENT);

        assertNotNull(traceParent);
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", traceParent.getTraceId());
        assertEquals("00f067aa0ba902b7", traceParent.getParentSpanId());
    }

    @Test
    void rejectNullOrMalformedTraceParent() {
        assertNull(W3CTraceParent.parse(null));
        assertNull(W3CTraceParent.parse(""));
        assertNull(W3CTraceParent.parse(
                "00-4BF92F3577B34DA6A3CE929D0E0E4736-00f067aa0ba902b7-01"));
        assertNull(W3CTraceParent.parse("00-4bf92f3577b34da6a3ce929d0e0e4736"));
        assertNull(W3CTraceParent.parse(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-0g"));
    }

    @Test
    void rejectInvalidVersionAndZeroIdentifiers() {
        assertNull(W3CTraceParent.parse(
                "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"));
        assertNull(W3CTraceParent.parse(
                "00-00000000000000000000000000000000-00f067aa0ba902b7-01"));
        assertNull(W3CTraceParent.parse(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01"));
    }

    @Test
    void acceptFutureVersionWithExtension() {
        W3CTraceParent traceParent = W3CTraceParent.parse(
                "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01-extra");

        assertNotNull(traceParent);
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", traceParent.getTraceId());
        assertEquals("00f067aa0ba902b7", traceParent.getParentSpanId());
    }
}
