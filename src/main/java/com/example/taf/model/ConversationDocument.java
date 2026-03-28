package com.example.taf.model;

import com.example.taf.dto.ChatMessageViewDto;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Document(collection = "conversations")
public class ConversationDocument {

    @Id
    private String id;

    private String title;

    private Instant createdAt;

    private Instant updatedAt;

    private List<ChatMessageViewDto> messages = new ArrayList<>();

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public List<ChatMessageViewDto> getMessages() {
        return messages;
    }

    public void setMessages(List<ChatMessageViewDto> messages) {
        this.messages = messages;
    }
}
