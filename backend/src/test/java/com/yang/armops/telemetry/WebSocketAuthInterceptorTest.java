package com.yang.armops.telemetry;

import com.yang.armops.auth.AuthUser;
import com.yang.armops.auth.JwtProperties;
import com.yang.armops.auth.JwtService;
import com.yang.armops.users.Role;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebSocketAuthInterceptorTest {
    private final WebSocketAuthInterceptor interceptor = new WebSocketAuthInterceptor(
            new JwtService(new JwtProperties("test-only-secret-0123456789-0123456789", Duration.ofMinutes(5))));

    private static org.springframework.messaging.Message<byte[]> frame(StompCommand command, boolean authenticated,
                                                                         String destination, String authHeader) {
        var accessor = StompHeaderAccessor.create(command);
        accessor.setLeaveMutable(true);
        if (destination != null) accessor.setDestination(destination);
        if (authHeader != null) accessor.setNativeHeader("Authorization", authHeader);
        if (authenticated) {
            accessor.setUser(new UsernamePasswordAuthenticationToken(
                    new AuthUser(1L, "v@test", Role.VIEWER), null, List.of()));
        }
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    @Test
    void connectWithoutTokenIsRefused() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, false, null, null), null))
                .isInstanceOf(MessageDeliveryException.class);
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, false, null, "Bearer forged"), null))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void authenticatedClientMaySubscribe() {
        assertThatCode(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, true, "/topic/robots/1", null), null))
                .doesNotThrowAnyException();
    }

    @Test
    void clientsCannotPublishFakeRobotStates() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SEND, true, "/topic/robots/1", null), null))
                .isInstanceOf(MessageDeliveryException.class);
    }
}
