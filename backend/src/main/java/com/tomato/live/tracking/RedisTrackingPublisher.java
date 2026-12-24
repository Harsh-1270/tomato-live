package com.tomato.live.tracking;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;

/**
 * Production Redis Pub/Sub fanout for SSE tracking:
 * allows horizontal scaling across multiple backend instances with zero sticky sessions.
 */
@Configuration
@ConditionalOnProperty(prefix = "app.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RedisTrackingPublisher implements TrackingPublisher, MessageListener {

    private static final Logger log = LoggerFactory.getLogger(RedisTrackingPublisher.class);
    public static final String ORDER_CHANNEL_PREFIX = "tracking:order:";
    public static final String OPS_CHANNEL = "tracking:ops";

    private final StringRedisTemplate redisTemplate;
    private final SseRegistry sseRegistry;
    private final ObjectMapper objectMapper;

    public RedisTrackingPublisher(
            StringRedisTemplate redisTemplate,
            SseRegistry sseRegistry,
            ObjectMapper objectMapper
    ) {
        this.redisTemplate = redisTemplate;
        this.sseRegistry = sseRegistry;
        this.objectMapper = objectMapper;
    }

    @Bean
    public RedisMessageListenerContainer trackingListenerContainer(RedisConnectionFactory connectionFactory) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(this, new PatternTopic(ORDER_CHANNEL_PREFIX + "*"));
        container.addMessageListener(this, new ChannelTopic(OPS_CHANNEL));
        return container;
    }

    @Override
    public void publishOrderEvent(TrackingEvent event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            redisTemplate.convertAndSend(ORDER_CHANNEL_PREFIX + event.orderId(), json);
        } catch (Exception ex) {
            log.warn("Failed to publish Redis tracking event for order {}: {}", event.orderId(), ex.getMessage());
            // Local fallback delivery so subscribers on this node still see updates
            sseRegistry.sendToOrder(event.orderId(), event.type(), event);
        }
    }

    @Override
    public void publishOpsEvent(TrackingEvent event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            redisTemplate.convertAndSend(OPS_CHANNEL, json);
        } catch (Exception ex) {
            log.warn("Failed to publish Redis ops event {}: {}", event.type(), ex.getMessage());
            sseRegistry.sendToOps(event.type(), event);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            TrackingEvent event = objectMapper.readValue(body, TrackingEvent.class);

            if (OPS_CHANNEL.equals(channel)) {
                sseRegistry.sendToOps(event.type(), event);
            } else if (channel.startsWith(ORDER_CHANNEL_PREFIX)) {
                String orderId = channel.substring(ORDER_CHANNEL_PREFIX.length());
                sseRegistry.sendToOrder(orderId, event.type(), event);
                if ("DELIVERED".equals(event.status()) || "CANCELLED".equals(event.status())) {
                    sseRegistry.completeOrder(orderId);
                }
            }
        } catch (JsonProcessingException ex) {
            log.warn("Malformed tracking Pub/Sub message: {}", ex.getMessage());
        }
    }
}
