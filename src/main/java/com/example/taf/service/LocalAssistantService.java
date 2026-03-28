package com.example.taf.service;

import com.example.taf.dto.ImageInsightDto;
import com.example.taf.dto.SourceSnippetDto;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

@Service
public class LocalAssistantService {

    public String answer(String question, List<SourceSnippetDto> sources, ImageInsightDto imageInsight, String cause) {
        String normalizedQuestion = question.toLowerCase(Locale.ROOT).trim();

        if (!sources.isEmpty()) {
            return answerFromSources(question, sources, imageInsight, cause);
        }

        if (imageInsight != null) {
            return answerFromImage(question, imageInsight, cause);
        }

        return answerFromHeuristics(normalizedQuestion, cause);
    }

    public ImageInsightDto inspectImage(byte[] bytes, String contentType) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }

        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null) {
                return null;
            }

            long red = 0;
            long green = 0;
            long blue = 0;
            long luminance = 0;
            int stepX = Math.max(1, image.getWidth() / 40);
            int stepY = Math.max(1, image.getHeight() / 40);
            int samples = 0;

            for (int y = 0; y < image.getHeight(); y += stepY) {
                for (int x = 0; x < image.getWidth(); x += stepX) {
                    int rgb = image.getRGB(x, y);
                    int r = (rgb >> 16) & 0xff;
                    int g = (rgb >> 8) & 0xff;
                    int b = rgb & 0xff;
                    red += r;
                    green += g;
                    blue += b;
                    luminance += (r + g + b) / 3L;
                    samples++;
                }
            }

            if (samples == 0) {
                return null;
            }

            int avgRed = (int) (red / samples);
            int avgGreen = (int) (green / samples);
            int avgBlue = (int) (blue / samples);
            int avgLuminance = (int) (luminance / samples);

            return new ImageInsightDto(
                    StringUtils.hasText(contentType) ? contentType : "image",
                    image.getWidth(),
                    image.getHeight(),
                    image.getWidth() >= image.getHeight() ? "paysage" : "portrait",
                    avgLuminance >= 170 ? "claire" : avgLuminance >= 95 ? "equilibree" : "sombre",
                    dominantTone(avgRed, avgGreen, avgBlue)
            );
        } catch (IOException exception) {
            return null;
        }
    }

    private String answerFromSources(String question, List<SourceSnippetDto> sources, ImageInsightDto imageInsight, String cause) {
        StringBuilder builder = new StringBuilder();
        builder.append("Dans la base documentaire, j'ai retrouve des passages utiles. ");
        for (int i = 0; i < sources.size(); i++) {
            SourceSnippetDto source = sources.get(i);
            if (i > 0) {
                builder.append(" ");
            }
            builder.append(source.title())
                    .append(" indique que ")
                    .append(compact(source.excerpt(), 170))
                    .append(".");
        }

        if (imageInsight != null) {
            builder.append(" J'ai aussi recu une image au format ")
                    .append(imageInsight.format())
                    .append(", en ")
                    .append(imageInsight.orientation())
                    .append(", de resolution ")
                    .append(imageInsight.width())
                    .append("x")
                    .append(imageInsight.height())
                    .append(", avec une luminosite ")
                    .append(imageInsight.brightness())
                    .append(" et une tonalite dominante ")
                    .append(imageInsight.dominantTone())
                    .append(".");
        }

        builder.append(" Le service Mistral etant indisponible, cette reponse reste une synthese locale. ");
        builder.append("Raison technique : ").append(cause);
        return builder.toString().trim();
    }

    private String answerFromImage(String question, ImageInsightDto imageInsight, String cause) {
        return ("Je vous reponds immediatement en mode local. " +
                "Je ne peux pas identifier avec certitude les objets de l'image sans le modele vision cloud, " +
                "mais je peux deja dire que l'image est au format " + imageInsight.format() +
                ", de resolution " + imageInsight.width() + "x" + imageInsight.height() +
                ", en orientation " + imageInsight.orientation() +
                ", avec une luminosite " + imageInsight.brightness() +
                " et une tonalite dominante " + imageInsight.dominantTone() +
                ". Des que Mistral redeviendra disponible, une analyse visuelle plus precise sera possible. " +
                "Raison technique : " + cause).trim();
    }

    private String answerFromHeuristics(String question, String cause) {
        if (question.contains("bonjour") || question.contains("salut")) {
            return "Bonjour. Je suis operationnel et je peux vous repondre directement en mode local. Posez votre question ou ajoutez un document pour une reponse plus precise.";
        }
        if (question.contains("rag")) {
            return "Un RAG fonctionne en recuperant des passages pertinents depuis une base documentaire, puis en s'appuyant sur ces passages pour construire une reponse plus fiable. Ici, je vous reponds en mode local car le service cloud est indisponible. Raison technique : " + cause;
        }
        if (question.contains("spring boot")) {
            return "Spring Boot est utilise ici pour exposer l'API REST, gerer l'indexation documentaire, orchestrer le RAG et persister les conversations dans MongoDB.";
        }
        if (question.contains("angular")) {
            return "Angular gere ici l'interface conversationnelle, l'upload d'image, le micro, la lecture audio et l'affichage des sources RAG.";
        }
        if (question.contains("mongodb")) {
            return "MongoDB stocke dans ce projet les chunks documentaires, leurs embeddings quand disponibles, et l'historique des conversations.";
        }
        if (question.contains("mistral")) {
            return "Mistral sert ici pour les embeddings, la generation de reponses et l'analyse d'image, avec un mode local de secours quand l'API est indisponible.";
        }

        return "Je reponds directement en mode local. Sans modele cloud, la reponse reste plus simple qu'en mode complet, mais je peux continuer a vous aider. Si vous voulez une reponse plus precise, ajoutez un document RAG ou relancez la question quand Mistral sera disponible. Raison technique : " + cause;
    }

    private String dominantTone(int red, int green, int blue) {
        if (Math.abs(red - green) < 18 && Math.abs(green - blue) < 18) {
            return "gris ou neutre";
        }
        if (red >= green && red >= blue) {
            return "chaude";
        }
        if (green >= red && green >= blue) {
            return "verte ou naturelle";
        }
        return "froide";
    }

    private String compact(String text, int maxLength) {
        String normalized = text.replace('\n', ' ').trim();
        if (normalized.length() <= maxLength) {
            return normalized;
        }
        return normalized.substring(0, maxLength) + "...";
    }
}
