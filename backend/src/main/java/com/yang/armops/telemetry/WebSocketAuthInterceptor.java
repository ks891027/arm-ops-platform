package com.yang.armops.telemetry;

import com.yang.armops.auth.AuthUser;
import com.yang.armops.auth.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Browsers cannot set headers on the WebSocket handshake, so the JWT travels in
 * the STOMP CONNECT frame instead: {@code connectHeaders: {Authorization: "Bearer ..."}}.
 * A connection without a valid token is refused; every later frame on that
 * session carries the authenticated user. Clients may subscribe but never SEND:
 * the topics are server-to-browser only.
 */
@Component
@RequiredArgsConstructor
public class WebSocketAuthInterceptor implements ChannelInterceptor {
    private final JwtService jwtService;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        var accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) {
            return message;
        }
        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            var header = accessor.getFirstNativeHeader("Authorization");
            var user = header != null && header.startsWith("Bearer ")
                    ? jwtService.parse(header.substring(7)).orElse(null)
                    : null;
            if (user == null) {
                throw new MessageDeliveryException("Missing or invalid token");
            }
            accessor.setUser(authentication(user));
        } else if (accessor.getCommand() != null && accessor.getUser() == null) {
            throw new MessageDeliveryException("Not authenticated");
        } else if (StompCommand.SEND.equals(accessor.getCommand())) {
            // Only the server publishes. Without this, any logged-in client could SEND to
            // /topic/robots/1 and show every operator a fake robot state.
            throw new MessageDeliveryException("Clients cannot send messages");
        }
        return message;
    }

    private static UsernamePasswordAuthenticationToken authentication(AuthUser user) {
        return new UsernamePasswordAuthenticationToken(
                user, null, List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name())));
    }
}
