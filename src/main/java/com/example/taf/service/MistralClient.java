package com.example.taf.service;

import com.example.taf.dto.ChatMessageDto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class MistralClient {

    private final RestClient restClient;
    private final String apiKey;
    private final String chatModel;
    private final String visionModel;
    private final String embeddingModel;

    public MistralClient(
            RestClient.Builder restClientBuilder,
            @Value("2SCZH7uoxKxF0zt25EVMesWzIpBhNKpM") String apiKey,
            @Value("${app.mistral.base-url:https://api.mistral.ai/v1}") String baseUrl,
            @Value("${app.mistral.chat-model:mistral-small-latest}") String chatModel,
            @Value("${app.mistral.vision-model:pixtral-12b-2409}") String visionModel,
            @Value("${app.mistral.embedding-model:mistral-embed}") String embeddingModel
    ) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.apiKey = apiKey;
        this.chatModel = chatModel;
        this.visionModel = visionModel;
        this.embeddingModel = embeddingModel;
    }

    public List<Double> embed(String text) {
        Map<String, Object> payload = Map.of(
                "model", embeddingModel,
                "input", List.of(text)
        );

        Map<String, Object> response = post("/embeddings", payload);
        List<Map<String, Object>> data = castMapList(response.get("data"));
        if (data.isEmpty()) {
            throw new IllegalStateException("Mistral n'a renvoye aucun embedding.");
        }

        return castNumberList(data.get(0).get("embedding"));
    }

    public String chat(
            String systemPrompt,
            List<ChatMessageDto> history,
            String userPrompt,
            byte[] imageBytes,
            String contentType,
            double temperature,
            int maxTokens
    ) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt));

        for (ChatMessageDto message : history) {
            if (!StringUtils.hasText(message.role()) || !StringUtils.hasText(message.content())) {
                continue;
            }
            messages.add(Map.of(
                    "role", normalizeRole(message.role()),
                    "content", message.content()
            ));
        }

        messages.add(Map.of(
                "role", "user",
                "content", buildUserContent(userPrompt, imageBytes, contentType)
        ));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", imageBytes != null && imageBytes.length > 0 ? visionModel : chatModel);
        payload.put("messages", messages);
        payload.put("temperature", temperature);
        payload.put("max_tokens", maxTokens);

        Map<String, Object> response = post("/chat/completions", payload);
        List<Map<String, Object>> choices = castMapList(response.get("choices"));
        if (choices.isEmpty()) {
            throw new IllegalStateException("Mistral n'a renvoye aucune reponse.");
        }

        Map<String, Object> message = castMap(choices.get(0).get("message"));
        return extractContent(message.get("content"));
    }

    private Object buildUserContent(String userPrompt, byte[] imageBytes, String contentType) {
        if (imageBytes == null || imageBytes.length == 0) {
            return userPrompt;
        }

        String mediaType = StringUtils.hasText(contentType) ? contentType : MediaType.IMAGE_JPEG_VALUE;
        String base64 = Base64.getEncoder().encodeToString(imageBytes);

        return List.of(
                Map.of("type", "text", "text", userPrompt),
                Map.of(
                        "type", "image_url",
                        "image_url", Map.of("url", "data:%s;base64,%s".formatted(mediaType, base64))
                )
        );
    }

    private Map<String, Object> post(String path, Map<String, Object> payload) {
        ensureConfigured();
        try {
            Map<String, Object> response = restClient.post()
                    .uri(path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(Map.class);

            return response == null ? Map.of() : response;
        } catch (RestClientResponseException exception) {
            throw new IllegalStateException(buildFriendlyErrorMessage(exception));
        } catch (RestClientException exception) {
            throw new IllegalStateException("Impossible de contacter Mistral. Verifiez votre connexion et votre configuration.");
        }
    }

    private void ensureConfigured() {
        if (!StringUtils.hasText(apiKey)) {
            throw new IllegalStateException("La cle API Mistral n'est pas configuree.");
        }
    }

    private String normalizeRole(String role) {
        return switch (role.toLowerCase()) {
            case "assistant", "system" -> role.toLowerCase();
            default -> "user";
        };
    }

    private String extractContent(Object content) {
        if (content instanceof String text) {
            return text;
        }

        if (content instanceof List<?> list) {
            StringBuilder builder = new StringBuilder();
            for (Object item : list) {
                Map<String, Object> map = castMap(item);
                Object text = map.get("text");
                if (text != null) {
                    if (!builder.isEmpty()) {
                        builder.append("\n");
                    }
                    builder.append(text);
                }
            }
            return builder.toString();
        }

        return "";
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> castMapList(Object value) {
        return value == null ? List.of() : (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Object value) {
        return value == null ? Map.of() : (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private List<Double> castNumberList(Object value) {
        List<Object> raw = value == null ? List.of() : (List<Object>) value;
        return raw.stream()
                .map(number -> ((Number) number).doubleValue())
                .toList();
    }

    private String extractRemoteMessage(RestClientResponseException exception) {
        String body = exception.getResponseBodyAsString();
        if (!StringUtils.hasText(body)) {
            return "HTTP " + exception.getStatusCode().value();
        }

        return body.length() > 240 ? body.substring(0, 240) + "..." : body;
    }

    private String buildFriendlyErrorMessage(RestClientResponseException exception) {
        int status = exception.getStatusCode().value();
        if (status == 429) {
            return "La limite d'utilisation Mistral est atteinte pour le moment. Attendez un peu, verifiez votre quota API, ou utilisez une autre cle.";
        }
        if (status == 401) {
            return "La cle API Mistral est invalide ou a expire.";
        }
        if (status == 403) {
            return "L'acces a Mistral est refuse. Verifiez les droits de votre compte.";
        }

        return "Erreur Mistral: " + extractRemoteMessage(exception);
    }
}
