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
public class OpenAiClient {

    private final RestClient restClient;
    private final String apiKey;
    private final String model;

    public OpenAiClient(
            RestClient.Builder restClientBuilder,
            @Value("${app.openai.api-key:}") String apiKey,
            @Value("${app.openai.base-url:https://api.openai.com/v1}") String baseUrl,
            @Value("${app.openai.model:gpt-4.1-mini}") String model
    ) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.apiKey = apiKey;
        this.model = model;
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
        ensureConfigured();

        List<Map<String, Object>> input = new ArrayList<>();
        for (ChatMessageDto message : history) {
            if (!StringUtils.hasText(message.role()) || !StringUtils.hasText(message.content())) {
                continue;
            }
            input.add(Map.of(
                    "role", normalizeRole(message.role()),
                    "content", message.content()
            ));
        }

        input.add(Map.of(
                "role", "user",
                "content", buildUserContent(userPrompt, imageBytes, contentType)
        ));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("instructions", systemPrompt);
        payload.put("input", input);
        payload.put("temperature", temperature);
        payload.put("max_output_tokens", maxTokens);

        Map<String, Object> response = post("/responses", payload);
        return extractContent(response);
    }

    private Object buildUserContent(String userPrompt, byte[] imageBytes, String contentType) {
        if (imageBytes == null || imageBytes.length == 0) {
            return userPrompt;
        }

        String mediaType = StringUtils.hasText(contentType) ? contentType : MediaType.IMAGE_JPEG_VALUE;
        String base64 = Base64.getEncoder().encodeToString(imageBytes);

        return List.of(
                Map.of("type", "input_text", "text", userPrompt),
                Map.of(
                        "type", "input_image",
                        "image_url", "data:%s;base64,%s".formatted(mediaType, base64),
                        "detail", "high"
                )
        );
    }

    private Map<String, Object> post(String path, Map<String, Object> payload) {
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
            throw new IllegalStateException("Impossible de contacter OpenAI. Verifiez votre connexion et votre configuration.");
        }
    }

    private void ensureConfigured() {
        if (!StringUtils.hasText(apiKey)) {
            throw new IllegalStateException("La cle API OpenAI n'est pas configuree.");
        }
    }

    private String normalizeRole(String role) {
        return switch (role.toLowerCase()) {
            case "assistant", "system", "developer" -> role.toLowerCase();
            default -> "user";
        };
    }

    private String extractContent(Map<String, Object> response) {
        Object outputText = response.get("output_text");
        if (outputText instanceof String text && StringUtils.hasText(text)) {
            return text;
        }

        List<Map<String, Object>> output = castMapList(response.get("output"));
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> item : output) {
            List<Map<String, Object>> content = castMapList(item.get("content"));
            for (Map<String, Object> contentItem : content) {
                Object text = contentItem.get("text");
                if (text instanceof String string && StringUtils.hasText(string)) {
                    if (!builder.isEmpty()) {
                        builder.append("\n");
                    }
                    builder.append(string);
                }
            }
        }

        if (builder.isEmpty()) {
            throw new IllegalStateException("OpenAI n'a renvoye aucune reponse exploitable.");
        }
        return builder.toString();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> castMapList(Object value) {
        return value == null ? List.of() : (List<Map<String, Object>>) value;
    }

    private String buildFriendlyErrorMessage(RestClientResponseException exception) {
        int status = exception.getStatusCode().value();
        if (status == 429) {
            return "La limite d'utilisation OpenAI est atteinte pour le moment. Verifiez votre quota API ou utilisez une autre cle.";
        }
        if (status == 401) {
            return "La cle API OpenAI est invalide ou a expire.";
        }
        if (status == 403) {
            return "L'acces a OpenAI est refuse. Verifiez les droits de votre compte.";
        }

        String body = exception.getResponseBodyAsString();
        if (!StringUtils.hasText(body)) {
            return "Erreur OpenAI HTTP " + status;
        }

        return "Erreur OpenAI: " + (body.length() > 240 ? body.substring(0, 240) + "..." : body);
    }
}
