package com.example.taf.service;

import com.example.taf.dto.SourceSnippetDto;
import com.example.taf.model.Chunk;
import com.example.taf.repository.ChunkRepository;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class RagService {
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^\\p{L}\\p{Nd}]+");

    private final ChunkRepository chunkRepository;
    private final MistralClient mistralClient;

    public RagService(ChunkRepository chunkRepository, MistralClient mistralClient) {
        this.chunkRepository = chunkRepository;
        this.mistralClient = mistralClient;
    }

    public List<String> splitText(String text) {
        List<String> chunks = new ArrayList<>();
        int size = 700;

        for (int i = 0; i < text.length(); i += size) {
            chunks.add(text.substring(i, Math.min(text.length(), i + size)));
        }

        return chunks;
    }

    public void indexDocument(String title, String text) {
        if (!StringUtils.hasText(text)) {
            throw new IllegalArgumentException("Le document est vide.");
        }

        List<String> chunks = splitText(text);
        int index = 0;

        for (String content : chunks) {
            Chunk chunk = new Chunk();
            chunk.setDocumentTitle(StringUtils.hasText(title) ? title : "Document sans titre");
            chunk.setContent(content);
            chunk.setChunkIndex(index++);
            chunk.setEmbedding(safeEmbed(content));
            chunkRepository.save(chunk);
        }
    }

    public List<SourceSnippetDto> findRelevantChunks(String question, int limit) {
        List<Chunk> storedChunks = chunkRepository.findAll();
        if (storedChunks.isEmpty()) {
            return List.of();
        }

        List<Double> questionEmbedding = safeEmbed(question);
        if (questionEmbedding.isEmpty()) {
            return findRelevantChunksLexically(question, storedChunks, limit);
        }

        List<SourceSnippetDto> semanticMatches = storedChunks.stream()
                .filter(chunk -> chunk.getEmbedding() != null && !chunk.getEmbedding().isEmpty())
                .map(chunk -> new SourceSnippetDto(
                        "%s #%d".formatted(chunk.getDocumentTitle(), chunk.getChunkIndex() + 1),
                        chunk.getContent(),
                        cosineSimilarity(questionEmbedding, chunk.getEmbedding())
                ))
                .sorted(Comparator.comparingDouble(SourceSnippetDto::score).reversed())
                .limit(limit)
                .toList();

        if (!semanticMatches.isEmpty()) {
            return semanticMatches;
        }

        return findRelevantChunksLexically(question, storedChunks, limit);
    }

    public String buildContext(List<SourceSnippetDto> chunks) {
        if (chunks.isEmpty()) {
            return "Aucun contexte documentaire n'a ete retrouve.";
        }

        StringBuilder builder = new StringBuilder();
        for (SourceSnippetDto chunk : chunks) {
            builder.append("Source: ")
                    .append(chunk.title())
                    .append("\n")
                    .append(chunk.excerpt())
                    .append("\n\n");
        }
        return builder.toString().trim();
    }

    public String generateFallbackAnswer(String question, List<SourceSnippetDto> sources, boolean hasImage, String cause) {
        StringBuilder builder = new StringBuilder();
        builder.append("Mode degrade actif: le service Mistral est temporairement indisponible.\n\n");
        builder.append("Question: ").append(question).append("\n");
        if (hasImage) {
            builder.append("Une image a ete envoyee, mais son analyse detaillee necessite a nouveau Mistral.\n");
        }

        if (sources.isEmpty()) {
            builder.append("\nAucune source RAG pertinente n'a ete trouvee localement.\n");
            builder.append("Des que Mistral sera disponible, relancez la requete pour obtenir une reponse plus riche.");
        } else {
            builder.append("\nResume local base sur les sources retrouvees:\n");
            for (SourceSnippetDto source : sources) {
                builder.append("- ")
                        .append(source.title())
                        .append(": ")
                        .append(compact(source.excerpt(), 220))
                        .append("\n");
            }
            builder.append("\nCause technique: ").append(cause);
        }

        return builder.toString().trim();
    }

    private double cosineSimilarity(List<Double> left, List<Double> right) {
        double dot = 0;
        double normLeft = 0;
        double normRight = 0;

        for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
            dot += left.get(i) * right.get(i);
            normLeft += left.get(i) * left.get(i);
            normRight += right.get(i) * right.get(i);
        }

        if (normLeft == 0 || normRight == 0) {
            return 0;
        }

        return dot / (Math.sqrt(normLeft) * Math.sqrt(normRight));
    }

    private List<Double> safeEmbed(String text) {
        try {
            return mistralClient.embed(text);
        } catch (IllegalStateException exception) {
            return List.of();
        }
    }

    private List<SourceSnippetDto> findRelevantChunksLexically(String question, List<Chunk> chunks, int limit) {
        Set<String> queryTokens = tokenize(question);
        if (queryTokens.isEmpty()) {
            return List.of();
        }

        return chunks.stream()
                .map(chunk -> new SourceSnippetDto(
                        "%s #%d".formatted(chunk.getDocumentTitle(), chunk.getChunkIndex() + 1),
                        chunk.getContent(),
                        lexicalScore(queryTokens, chunk.getContent())
                ))
                .filter(chunk -> chunk.score() > 0)
                .sorted(Comparator.comparingDouble(SourceSnippetDto::score).reversed())
                .limit(limit)
                .toList();
    }

    private double lexicalScore(Set<String> queryTokens, String content) {
        Set<String> contentTokens = tokenize(content);
        if (contentTokens.isEmpty()) {
            return 0;
        }

        long matches = queryTokens.stream().filter(contentTokens::contains).count();
        return (double) matches / queryTokens.size();
    }

    private Set<String> tokenize(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : TOKEN_SPLIT.split(text.toLowerCase(Locale.ROOT))) {
            if (token.length() >= 3) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private String compact(String text, int maxLength) {
        String normalized = text.replace('\n', ' ').trim();
        if (normalized.length() <= maxLength) {
            return normalized;
        }
        return normalized.substring(0, maxLength) + "...";
    }
}
