// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.datasource.sabr;

import java.net.InetSocketAddress;
import java.net.Proxy;

import okhttp3.Call;
import okhttp3.Connection;
import okhttp3.EventListener;
import okhttp3.Request;

/** Per-call transport milestones only. Never retain addresses, requests, or response data. */
final class SabrCallTrace extends EventListener {
    private enum Phase {
        CREATED, START, DNS, CONNECT, TLS, ACQUIRED, HEADERS, BODY, BODY_SENT, RESPONSE_HEADERS
    }

    private volatile Phase phase = Phase.CREATED;
    private volatile boolean connecting;
    private volatile boolean acquired;
    private volatile boolean bodySent;
    private volatile boolean webDeliveryHeaders;
    private SabrProofAudit.Path path = SabrProofAudit.Path.UNOBSERVED;
    private SabrRequestAudit sessionAudit = SabrRequestAudit.NONE;
    private SabrFieldAudit fields = SabrFieldAudit.UNOBSERVED;
    private int expectedBytes = -1;
    private volatile boolean fullWrite;

    void inspect(final SabrProofAudit.Path result, final int size) {
        path = result;
        expectedBytes = size;
    }

    void inspectSession(final SabrRequestAudit audit, final SabrFieldAudit result) {
        fields = result;
        sessionAudit = audit;
    }

    SabrRequestAudit sessionAudit() {
        return sessionAudit;
    }

    SabrFieldAudit fields() {
        return fields;
    }

    SabrProofAudit.Path path() {
        return path;
    }

    boolean fullWrite() {
        return fullWrite;
    }

    String proofInfo() {
        final String write = bodySent ? "SIZE_MISMATCH" : "UNOBSERVED";
        return " proofPath=" + path + " bodyWrite=" + (fullWrite ? "COMPLETE" : write)
                + sessionAudit.details() + " fields=" + fields;
    }

    @Override
    public void callStart(final Call call) {
        phase = Phase.START;
    }

    @Override
    public void dnsStart(final Call call, final String domainName) {
        phase = Phase.DNS;
    }

    @Override
    public void connectStart(final Call call, final InetSocketAddress address, final Proxy proxy) {
        connecting = true;
        phase = Phase.CONNECT;
    }

    @Override
    public void secureConnectStart(final Call call) {
        phase = Phase.TLS;
    }

    @Override
    public void connectionAcquired(final Call call, final Connection connection) {
        acquired = true;
        phase = Phase.ACQUIRED;
    }

    @Override
    public void requestHeadersStart(final Call call) {
        phase = Phase.HEADERS;
    }

    @Override
    public void requestHeadersEnd(final Call call, final Request request) {
        webDeliveryHeaders = request.header("Origin") != null && request.header("Referer") != null;
    }

    @Override
    public void requestBodyStart(final Call call) {
        phase = Phase.BODY;
    }

    @Override
    public void requestBodyEnd(final Call call, final long byteCount) {
        fullWrite = expectedBytes > 0 && byteCount == expectedBytes;
        bodySent = true;
        phase = Phase.BODY_SENT;
    }

    @Override
    public void responseHeadersStart(final Call call) {
        phase = Phase.RESPONSE_HEADERS;
    }

    String connectionInfo() {
        return " connectStarted=" + connecting + " acquired=" + acquired
                + (webDeliveryHeaders ? " webDeliveryHeaders=true" : "");
    }

    String failureInfo() {
        return " phase=" + phase + connectionInfo() + " bodySent=" + bodySent;
    }
}
