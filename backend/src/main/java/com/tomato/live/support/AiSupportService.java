package com.tomato.live.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.AppProperties;
import com.tomato.live.common.security.JwtPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;

/**
 * Grounded AI support service (M7).
 * Uses free-tier Google Gemini function calling (or pluggable Groq/OpenAI-compatible API)
 * with strict read-only SupportTools. If no API key is set or the upstream LLM times out / hits 429,
 * gracefully falls back to a deterministic fact-only summary built from the exact same tool outputs.
 */
@Service
public class AiSupportService {

    private static final Logger log = LoggerFactory.getLogger(AiSupportService.class);
    private static final String SYSTEM_PROMPT = """
            You are Tomato Live Support. Answer ONLY from the provided tool outputs.
            Rules:
            - Always call tools to inspect the order before answering.
            - NEVER invent a status, rider name, ETA, or delay reason that is not in tool outputs.
            - Keep answers concise, clear, and empathetic (2-4 sentences).
            - If a tool returns found=false, state plainly that the order could not be found.
            """;

    public record AskRequest(String orderId, String question) {}

    public record AskResponse(
            String answer,
            String orderId,
            String delayReason,
            String delaySummary,
            String severity,
            List<String> toolCallsUsed,
            Map<String, Object> facts,
            String mode
    ) {}

    private final SupportTools supportTools;
    private final AppProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public AiSupportService(SupportTools supportTools, AppProperties properties, ObjectMapper objectMapper) {
        this.supportTools = supportTools;
        this.properties = properties;
        this.objectMapper = objectMapper;
        int timeoutSec = properties.ai() != null && properties.ai().timeoutSeconds() > 0
                ? properties.ai().timeoutSeconds() : 8;
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(5, timeoutSec)))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(timeoutSec));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public AskResponse ask(AskRequest req, JwtPrincipal caller) {
        String orderId = req.orderId() == null ? "" : req.orderId().trim();
        String question = req.question() == null ? "" : req.question().trim();

        // Always authorize & verify existence through real read-only tool first (IDOR safe + never hallucinate)
        Map<String, Object> statusFact = supportTools.getOrderStatus(orderId, caller);
        if (!Boolean.TRUE.equals(statusFact.get("found"))) {
            return new AskResponse(
                    "I could not find order '" + orderId + "' on your account, so I cannot confirm its status.",
                    orderId,
                    null,
                    "Order not found",
                    "INFO",
                    List.of("get_order_status"),
                    Map.of("get_order_status", statusFact),
                    "grounded_not_found"
            );
        }

        // Try live LLM tool-calling loop when API key is configured
        AppProperties.Ai ai = properties.ai();
        List<String> toolCallsUsed = new ArrayList<>();
        Map<String, Object> collectedFacts = new LinkedHashMap<>();

        if (ai != null) {
            try {
                if ("openai_compat".equalsIgnoreCase(ai.provider())
                        && ai.openaiCompatApiKey() != null && !ai.openaiCompatApiKey().isBlank()) {
                    String llmAnswer = callOpenAiCompatWithTools(ai, orderId, question, caller, toolCallsUsed, collectedFacts);
                    if (llmAnswer != null && !llmAnswer.isBlank()) {
                        return enrichResponse(llmAnswer, orderId, caller, toolCallsUsed, collectedFacts, "llm_tool_call");
                    }
                } else if (ai.geminiApiKey() != null && !ai.geminiApiKey().isBlank()) {
                    String llmAnswer = callGeminiWithTools(ai, orderId, question, caller, toolCallsUsed, collectedFacts);
                    if (llmAnswer != null && !llmAnswer.isBlank()) {
                        return enrichResponse(llmAnswer, orderId, caller, toolCallsUsed, collectedFacts, "llm_tool_call");
                    }
                }
            } catch (Exception ex) {
                log.warn("LLM support call failed (falling back to deterministic tool summary): {}", ex.getMessage());
            }
        }

        // Deterministic fallback executes the exact same read-only tools — zero hallucinations, zero 500s
        toolCallsUsed.clear();
        collectedFacts.clear();
        for (String toolName : SupportTools.allToolNames()) {
            toolCallsUsed.add(toolName);
            collectedFacts.put(toolName, supportTools.executeTool(toolName, orderId, caller));
        }
        String fallbackAnswer = buildDeterministicAnswer(question, collectedFacts);
        return enrichResponse(fallbackAnswer, orderId, caller, toolCallsUsed, collectedFacts, "deterministic_fallback");
    }

    private AskResponse enrichResponse(
            String answer,
            String orderId,
            JwtPrincipal caller,
            List<String> toolCallsUsed,
            Map<String, Object> facts,
            String mode
    ) {
        @SuppressWarnings("unchecked")
        Map<String, Object> eta = (Map<String, Object>) facts.computeIfAbsent(
                "get_delivery_eta", k -> supportTools.getDeliveryEta(orderId, caller)
        );
        return new AskResponse(
                answer,
                orderId,
                str(eta.get("delay_reason")),
                str(eta.get("delay_summary")),
                str(eta.get("severity")),
                toolCallsUsed,
                facts,
                mode
        );
    }

    private String callGeminiWithTools(
            AppProperties.Ai ai,
            String orderId,
            String question,
            JwtPrincipal caller,
            List<String> toolCallsUsed,
            Map<String, Object> collectedFacts
    ) throws Exception {
        String model = (ai.geminiModel() == null || ai.geminiModel().isBlank()) ? "gemini-3.5-flash-lite" : ai.geminiModel();
        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + ai.geminiApiKey();

        List<Map<String, Object>> contents = new ArrayList<>();
        contents.add(Map.of(
                "role", "user",
                "parts", List.of(Map.of("text", "Order ID: " + orderId + "\nCustomer question: " + question))
        ));

        List<Map<String, Object>> declarations = SupportTools.allToolNames().stream()
                .map(name -> Map.<String, Object>of(
                        "name", name,
                        "description", toolDescription(name),
                        "parameters", Map.of(
                                "type", "OBJECT",
                                "properties", Map.of("order_id", Map.of("type", "STRING", "description", "The order ID")),
                                "required", List.of("order_id")
                        )
                ))
                .toList();

        for (int turn = 0; turn < 4; turn++) {
            Map<String, Object> body = Map.of(
                    "systemInstruction", Map.of("parts", List.of(Map.of("text", SYSTEM_PROMPT))),
                    "contents", contents,
                    "tools", List.of(Map.of("functionDeclarations", declarations)),
                    "generationConfig", Map.of("temperature", 0.1)
            );

            String raw = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(raw);
            JsonNode parts = root.at("/candidates/0/content/parts");
            if (!parts.isArray() || parts.isEmpty()) {
                return null;
            }

            List<Map<String, Object>> functionResponses = new ArrayList<>();
            StringBuilder textOut = new StringBuilder();
            List<Map<String, Object>> modelParts = new ArrayList<>();

            for (JsonNode part : parts) {
                if (part.has("functionCall")) {
                    JsonNode fc = part.get("functionCall");
                    String toolName = fc.get("name").asText();
                    String argOrderId = fc.path("args").path("order_id").asText(orderId);
                    // Always scope tool call to the verified requested order ID
                    Map<String, Object> result = supportTools.executeTool(toolName, orderId.isBlank() ? argOrderId : orderId, caller);
                    toolCallsUsed.add(toolName);
                    collectedFacts.put(toolName, result);

                    modelParts.add(objectMapper.convertValue(part, Map.class));
                    functionResponses.add(Map.of(
                            "functionResponse", Map.of("name", toolName, "response", result)
                    ));
                } else if (part.has("text")) {
                    textOut.append(part.get("text").asText());
                }
            }

            if (functionResponses.isEmpty()) {
                return textOut.toString().trim();
            }

            contents.add(Map.of("role", "model", "parts", modelParts));
            contents.add(Map.of("role", "user", "parts", functionResponses));
        }
        return null;
    }

    private String callOpenAiCompatWithTools(
            AppProperties.Ai ai,
            String orderId,
            String question,
            JwtPrincipal caller,
            List<String> toolCallsUsed,
            Map<String, Object> collectedFacts
    ) throws Exception {
        String base = ai.openaiCompatBaseUrl().replaceAll("/+$", "");
        String url = base + "/chat/completions";
        String model = (ai.openaiCompatModel() == null || ai.openaiCompatModel().isBlank())
                ? "llama-3.3-70b-versatile" : ai.openaiCompatModel();

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        messages.add(Map.of("role", "user", "content", "Order ID: " + orderId + "\nCustomer question: " + question));

        List<Map<String, Object>> tools = SupportTools.allToolNames().stream()
                .map(name -> Map.<String, Object>of(
                        "type", "function",
                        "function", Map.of(
                                "name", name,
                                "description", toolDescription(name),
                                "parameters", Map.of(
                                        "type", "object",
                                        "properties", Map.of("order_id", Map.of("type", "string")),
                                        "required", List.of("order_id")
                                )
                        )
                ))
                .toList();

        for (int turn = 0; turn < 4; turn++) {
            Map<String, Object> body = Map.of(
                    "model", model,
                    "messages", messages,
                    "tools", tools,
                    "temperature", 0.1
            );

            String raw = restClient.post()
                    .uri(url)
                    .header("Authorization", "Bearer " + ai.openaiCompatApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode msg = objectMapper.readTree(raw).at("/choices/0/message");
            JsonNode toolCalls = msg.path("tool_calls");
            if (!toolCalls.isArray() || toolCalls.isEmpty()) {
                return msg.path("content").asText("").trim();
            }

            messages.add(objectMapper.convertValue(msg, Map.class));
            for (JsonNode tc : toolCalls) {
                String callId = tc.path("id").asText();
                String toolName = tc.path("function").path("name").asText();
                Map<String, Object> result = supportTools.executeTool(toolName, orderId, caller);
                toolCallsUsed.add(toolName);
                collectedFacts.put(toolName, result);

                messages.add(Map.of(
                        "role", "tool",
                        "tool_call_id", callId,
                        "content", objectMapper.writeValueAsString(result)
                ));
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private String buildDeterministicAnswer(String question, Map<String, Object> facts) {
        Map<String, Object> st = (Map<String, Object>) facts.getOrDefault("get_order_status", Map.of());
        Map<String, Object> eta = (Map<String, Object>) facts.getOrDefault("get_delivery_eta", Map.of());
        Map<String, Object> gps = (Map<String, Object>) facts.getOrDefault("get_rider_tracking_health", Map.of());

        String orderId = str(st.get("order_id"));
        String status = str(st.get("status"));
        String delayReason = str(eta.get("delay_reason"));
        String delaySummary = str(eta.get("delay_summary"));
        Object etaMin = eta.get("eta_minutes");

        StringBuilder sb = new StringBuilder();
        sb.append("Order ").append(orderId).append(" is currently ").append(status).append(".");
        if ("DELIVERED".equals(status)) {
            sb.append(" It was delivered at ").append(st.get("delivered_at")).append(".");
            return sb.toString();
        }
        if ("CANCELLED".equals(status)) {
            sb.append(" ").append(delaySummary);
            return sb.toString();
        }
        if (etaMin != null) {
            sb.append(" Estimated arrival is about ").append(etaMin).append(" minute(s)");
            Object dist = eta.get("distance_remaining_km");
            if (dist != null) {
                sb.append(" (").append(dist).append(" km remaining)");
            }
            sb.append(".");
        }
        if (Boolean.TRUE.equals(gps.get("rider_assigned"))) {
            sb.append(" Rider ").append(gps.get("rider_id")).append(" is assigned");
            if (Boolean.TRUE.equals(gps.get("gps_available"))) {
                sb.append(" (last GPS ping ").append(gps.get("last_ping_seconds_ago")).append("s ago)");
            }
            sb.append(".");
        }
        if (delayReason != null && !"ON_TIME".equals(delayReason)) {
            sb.append(" Delay reason (").append(delayReason).append("): ").append(delaySummary);
        } else if (delaySummary != null) {
            sb.append(" ").append(delaySummary);
        }
        return sb.toString();
    }

    private static String toolDescription(String name) {
        return switch (name) {
            case "get_order_status" -> "Get current real status, payment status, total, and timestamps for an order.";
            case "get_order_timeline" -> "Get chronological status and dispatch events for an order.";
            case "get_delivery_eta" -> "Get live ETA, remaining distance, and classified delay reason for an order.";
            case "get_rider_tracking_health" -> "Get assigned rider GPS freshness, speed, and online status.";
            default -> "Read-only order tool.";
        };
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
