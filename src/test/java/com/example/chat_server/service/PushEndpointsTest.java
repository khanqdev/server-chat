package com.example.chat_server.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class PushEndpointsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "https://fcm.googleapis.com/fcm/send/abc",
            "https://FCM.googleapis.com:443/fcm/send/abc",
            "https://updates.push.services.mozilla.com/wpush/v2/abc",
            "https://web.push.apple.com/abc",
            "https://wns2-par02p.notify.windows.com/w/?token=abc"})
    void knownPushServicesAreAllowed(String endpoint) {
        assertThat(PushEndpoints.isAllowed(endpoint)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "http://fcm.googleapis.com/fcm/send/abc",
            "https://fcm.googleapis.com:8443/a",
            "https://evil.com/fcm.googleapis.com",
            "https://fcm.googleapis.com.evil.com/a",
            "https://evilfcm.googleapis.com/a",
            "https://evilpush.apple.com/a",
            "https://push.apple.com.evil.com/a",
            "https://fcm.googleapis.com@127.0.0.1/a",
            "https://user@fcm.googleapis.com/a",
            "https://127.0.0.1/a",
            "https://[::1]/a",
            "https://localhost/a",
            "https://169.254.169.254/latest/meta-data",
            "https://fcm.googleapis.com\\@127.0.0.1/a",
            "https://127.0.0.1#.push.apple.com",
            "https://fcm%2egoogleapis%2ecom/a",
            "fcm.googleapis.com/a",
            "not a url"})
    void everythingElseIsRejected(String endpoint) {
        assertThat(PushEndpoints.isAllowed(endpoint)).isFalse();
    }
}
