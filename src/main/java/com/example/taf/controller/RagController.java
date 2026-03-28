package com.example.taf.controller;

import com.example.taf.dto.ChatRequestDto;
import com.example.taf.dto.ChatMessageDto;
import com.example.taf.dto.ChatMessageViewDto;
import com.example.taf.dto.ChatResponseDto;
import com.example.taf.dto.ConversationDto;
import com.example.taf.dto.ImageInsightDto;
import com.example.taf.dto.IndexDocumentRequest;
import com.example.taf.dto.SourceSnippetDto;
import com.example.taf.service.ConversationService;
import com.example.taf.service.LocalAssistantService;
import com.example.taf.service.MistralClient;
import com.example.taf.service.OpenAiClient;
import com.example.taf.service.RagService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "http://localhost:4200")
public class RagController {

    private final RagService ragService;
    private final MistralClient mistralClient;
    private final OpenAiClient openAiClient;
    private final ConversationService conversationService;
    private final LocalAssistantService localAssistantService;
    private final ObjectMapper objectMapper;

    public RagController(
            RagService ragService,
            MistralClient mistralClient,
            OpenAiClient openAiClient,
            ConversationService conversationService,
            LocalAssistantService localAssistantService,
            ObjectMapper objectMapper
    ) {
        this.ragService = ragService;
        this.mistralClient = mistralClient;
        this.openAiClient = openAiClient;
        this.conversationService = conversationService;
        this.localAssistantService = localAssistantService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/conversations")
    public List<ConversationDto> conversations() {
        return conversationService.findAll();
    }

    @PostMapping("/index")
    public String index(@RequestBody IndexDocumentRequest request) {
        ragService.indexDocument(request.title(), request.text());
        return "Document indexe avec succes.";
    }

    @PostMapping(value = "/index-file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public String indexFile(
            @RequestPart("file") MultipartFile file,
            @RequestPart(value = "title", required = false) String title
    ) throws IOException {
        String content = extractDocumentText(file);
        String documentTitle = title == null || title.isBlank() ? file.getOriginalFilename() : title;
        ragService.indexDocument(documentTitle, content);
        return "Fichier indexe avec succes.";
    }

    @PostMapping(value = "/chat", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ChatResponseDto chat(
            @RequestPart("message") String message,
            @RequestPart(value = "conversationId", required = false) String conversationId,
            @RequestPart(value = "history", required = false) String historyJson,
            @RequestPart(value = "temperature", required = false) String temperatureValue,
            @RequestPart(value = "maxTokens", required = false) String maxTokensValue,
            @RequestPart(value = "image", required = false) MultipartFile image,
            @RequestPart(value = "document", required = false) MultipartFile document
    ) throws IOException {
        ChatRequestDto request = new ChatRequestDto(conversationId, message, parseHistory(historyJson));
        String effectiveMessage = buildEffectiveMessage(message, image, document);
        double temperature = parseTemperature(temperatureValue);
        int maxTokens = parseMaxTokens(maxTokensValue);
        List<ChatMessageDto> history = request.history().stream()
                .map(item -> new ChatMessageDto(item.role(), item.content()))
                .toList();
        String attachedDocumentTitle = document != null ? resolveDocumentTitle(document) : null;
        String attachedDocumentText = document != null && !document.isEmpty() ? extractDocumentText(document) : null;
        List<SourceSnippetDto> sources = buildSources(effectiveMessage, attachedDocumentTitle, attachedDocumentText);
        String context = ragService.buildContext(sources);
        if (attachedDocumentText != null && !attachedDocumentText.isBlank()) {
            context = context + "\n\nDocument joint:\n" + truncateForPrompt(attachedDocumentText, 12000);
        }
        String systemPrompt = """
                Tu es un agent IA multimodal construit avec Spring Boot, Angular, MongoDB, Mistral et un RAG local.
                Reponds toujours en francais avec un ton naturel, fluide et direct, proche d'une vraie conversation.
                Par defaut, reponds en un a trois paragraphes courts, sans plan scolaire, sans introduction lourde et sans conclusion artificielle.
                Va droit au but. Ne repete pas la question de l'utilisateur. Ne commence pas par reformuler sa demande.
                N'utilise pas de markdown decoratif. Pas de titres avec #, pas de ##, pas de separateurs, pas de texte en gras, pas de listes a puces sauf si l'utilisateur le demande explicitement.
                Evite les formulations du type "voici", "objectifs principaux", "qui est concerne", "principes cles" ou toute structure trop academique si l'utilisateur ne la demande pas.
                Quand le contexte RAG est pertinent, priorise-le et cite implicitement les informations fournies.
                Si le contexte est insuffisant, dis-le honnetement avant de completer avec tes connaissances generales.
                Quand une image est presente, analyse-la reellement et decris d'abord ce que tu vois avant tout commentaire complementaire.

                Contexte RAG:
                %s
                """.formatted(context);

        byte[] imageBytes = image != null && !image.isEmpty() ? image.getBytes() : null;
        ImageInsightDto imageInsight = localAssistantService.inspectImage(imageBytes, image != null ? image.getContentType() : null);
        String answer;
        try {
            answer = mistralClient.chat(
                    systemPrompt,
                    history,
                    effectiveMessage,
                    imageBytes,
                    image != null ? image.getContentType() : null,
                    temperature,
                    maxTokens
            );
        } catch (IllegalStateException mistralException) {
            try {
                answer = openAiClient.chat(
                        systemPrompt,
                        history,
                        effectiveMessage,
                        imageBytes,
                        image != null ? image.getContentType() : null,
                        temperature,
                        maxTokens
                );
            } catch (IllegalStateException openAiException) {
                answer = localAssistantService.answer(effectiveMessage, sources, imageInsight, openAiException.getMessage());
            }
        }
        answer = sanitizeAssistantReply(answer);

        List<ChatMessageViewDto> persistedMessages = new ArrayList<>(request.history());
        persistedMessages.add(new ChatMessageViewDto(
                "user",
                buildPersistedUserContent(effectiveMessage, attachedDocumentTitle),
                List.of(),
                image != null && imageBytes != null ? "image-attached" : null
        ));
        persistedMessages.add(new ChatMessageViewDto("assistant", answer, sources, null));

        ConversationDto conversation = conversationService.saveConversation(request.conversationId(), persistedMessages);
        return new ChatResponseDto(answer, sources, conversation.id());
    }

    private String sanitizeAssistantReply(String answer) {
        if (answer == null || answer.isBlank()) {
            return "Je n'ai pas pu formuler une reponse exploitable pour le moment.";
        }

        String sanitized = answer
                .replaceAll("(?m)^#{1,6}\\s*", "")
                .replaceAll("(?m)^\\s*[-*_]{3,}\\s*$", "")
                .replace("**", "")
                .replace("__", "")
                .replace("•", "")
                .replaceAll("(?m)^\\s*[-*]\\s+", "")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();

        return sanitized.isBlank() ? answer.trim() : sanitized;
    }

    private List<ChatMessageViewDto> parseHistory(String historyJson) throws IOException {
        if (historyJson == null || historyJson.isBlank()) {
            return List.of();
        }

        return objectMapper.readValue(historyJson, new TypeReference<>() {
        });
    }

    private String buildEffectiveMessage(String message, MultipartFile image, MultipartFile document) {
        if (message != null && !message.isBlank()) {
            return message;
        }

        if (image != null && !image.isEmpty() && document != null && !document.isEmpty()) {
            return "Analyse l'image et lis le document joint. Reponds directement a partir des deux.";
        }
        if (image != null && !image.isEmpty()) {
            return "Decris directement ce que tu vois dans l'image.";
        }
        if (document != null && !document.isEmpty()) {
            return "Lis le document joint et reponds directement a ma demande.";
        }
        return "";
    }

    private List<SourceSnippetDto> buildSources(String message, String attachedDocumentTitle, String attachedDocumentText) {
        List<SourceSnippetDto> sources = new ArrayList<>(ragService.findRelevantChunks(message, 3));
        if (attachedDocumentText != null && !attachedDocumentText.isBlank()) {
            sources.add(0, new SourceSnippetDto(
                    attachedDocumentTitle == null ? "Document joint" : attachedDocumentTitle,
                    truncateForPrompt(attachedDocumentText, 1200),
                    1.0
            ));
        }
        return sources;
    }

    private String extractDocumentText(MultipartFile file) throws IOException {
        String filename = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        if (filename.endsWith(".txt") || filename.endsWith(".md")) {
            return new String(file.getBytes(), StandardCharsets.UTF_8);
        }
        if (filename.endsWith(".pdf")) {
            try (PDDocument document = Loader.loadPDF(file.getBytes())) {
                return new PDFTextStripper().getText(document);
            }
        }

        throw new IllegalArgumentException("Format non supporte. Utilisez un fichier PDF, TXT ou MD.");
    }

    private String resolveDocumentTitle(MultipartFile document) {
        String filename = document.getOriginalFilename();
        return filename == null || filename.isBlank() ? "Document joint" : filename;
    }

    private String truncateForPrompt(String text, int maxLength) {
        if (text == null) {
            return "";
        }

        String normalized = text.replace('\r', ' ').trim();
        if (normalized.length() <= maxLength) {
            return normalized;
        }
        return normalized.substring(0, maxLength) + "...";
    }

    private String buildPersistedUserContent(String message, String attachedDocumentTitle) {
        if (attachedDocumentTitle == null || attachedDocumentTitle.isBlank()) {
            return message;
        }

        if (message == null || message.isBlank()) {
            return "Document joint : " + attachedDocumentTitle;
        }

        return message + "\n\nDocument joint : " + attachedDocumentTitle;
    }

    private double parseTemperature(String value) {
        if (value == null || value.isBlank()) {
            return 0.2;
        }

        try {
            double parsed = Double.parseDouble(value);
            return Math.max(0.0, Math.min(2.0, parsed));
        } catch (NumberFormatException exception) {
            return 0.2;
        }
    }

    private int parseMaxTokens(String value) {
        if (value == null || value.isBlank()) {
            return 900;
        }

        try {
            int parsed = Integer.parseInt(value);
            return Math.max(128, Math.min(4096, parsed));
        } catch (NumberFormatException exception) {
            return 900;
        }
    }
}
