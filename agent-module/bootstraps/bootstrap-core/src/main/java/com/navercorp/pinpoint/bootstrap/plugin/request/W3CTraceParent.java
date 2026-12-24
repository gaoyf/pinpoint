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

/**
 * Parsed W3C Trace Context traceparent header.
 *
 * This parser extracts only the remote trace ID and parent span ID. It does not
 * alter Pinpoint's native transaction or span identifiers.
 */
final class W3CTraceParent {
    private static final int TRACEPARENT_LENGTH = 55;
    private static final String INVALID_VERSION = "ff";
    private static final String VERSION_00 = "00";

    private final String traceId;
    private final String parentSpanId;

    private W3CTraceParent(String traceId, String parentSpanId) {
        this.traceId = traceId;
        this.parentSpanId = parentSpanId;
    }

    static W3CTraceParent parse(String value) {
        if (value == null || value.length() < TRACEPARENT_LENGTH) {
            return null;
        }
        if (value.charAt(2) != '-' || value.charAt(35) != '-'
                || value.charAt(52) != '-') {
            return null;
        }

        String version = value.substring(0, 2);
        if (!isHex(version) || INVALID_VERSION.equalsIgnoreCase(version)) {
            return null;
        }
        // Version 00 has exactly four fields. Future versions may append fields.
        if (VERSION_00.equalsIgnoreCase(version)) {
            if (value.length() != TRACEPARENT_LENGTH) {
                return null;
            }
        } else if (value.length() > TRACEPARENT_LENGTH && value.charAt(55) != '-') {
            return null;
        }

        String traceId = value.substring(3, 35);
        String parentSpanId = value.substring(36, 52);
        String traceFlags = value.substring(53, 55);
        if (!isHex(traceId) || !isHex(parentSpanId) || !isHex(traceFlags)) {
            return null;
        }
        if (isAllZero(traceId) || isAllZero(parentSpanId)) {
            return null;
        }
        return new W3CTraceParent(traceId, parentSpanId);
    }

    String getTraceId() {
        return traceId;
    }

    String getParentSpanId() {
        return parentSpanId;
    }

    private static boolean isHex(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAllZero(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }
}
