package com.example.taf.service;

import com.example.taf.dto.ChatMessageViewDto;
import com.example.taf.dto.ConversationDto;
import com.example.taf.model.ConversationDocument;
import com.example.taf.repository.ConversationRepository;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Service
public class ConversationService {

    private final ConversationRepository conversationRepository;

    public ConversationService(ConversationRepository conversationRepository) {
        this.conversationRepository = conversationRepository;
    }

    public List<ConversationDto> findAll() {
        return conversationRepository.findAll().stream()
                .sorted(Comparator.comparing(ConversationDocument::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .map(this::toDto)
                .toList();
    }

    public ConversationDto saveConversation(String conversationId, List<ChatMessageViewDto> messages) {
        ConversationDocument document = StringUtils.hasText(conversationId)
                ? conversationRepository.findById(conversationId).orElseGet(ConversationDocument::new)
                : new ConversationDocument();

        Instant now = Instant.now();
        if (document.getCreatedAt() == null) {
            document.setCreatedAt(now);
        }

        document.setUpdatedAt(now);
        document.setMessages(new ArrayList<>(messages));
        document.setTitle(resolveTitle(messages));

        return toDto(conversationRepository.save(document));
    }

    private String resolveTitle(List<ChatMessageViewDto> messages) {
        return messages.stream()
                .filter(message -> "user".equalsIgnoreCase(message.role()) && StringUtils.hasText(message.content()))
                .map(ChatMessageViewDto::content)
                .findFirst()
                .map(content -> content.length() > 48 ? content.substring(0, 48) : content)
                .orElse("Nouvelle conversation");
    }

    private ConversationDto toDto(ConversationDocument document) {
        return new ConversationDto(
                document.getId(),
                document.getTitle(),
                document.getCreatedAt(),
                document.getUpdatedAt(),
                document.getMessages()
        );
    }
}
