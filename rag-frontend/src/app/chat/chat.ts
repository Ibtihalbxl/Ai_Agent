import { CommonModule, isPlatformBrowser } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { Component, PLATFORM_ID, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { finalize } from 'rxjs';

interface ChatMessage {
  role: 'user' | 'assistant';
  content: string;
  sources?: SourceSnippet[];
  imagePreview?: string | null;
}

interface Conversation {
  id: string;
  title: string;
  createdAt: string;
  updatedAt?: string;
  messages: ChatMessage[];
}

interface SourceSnippet {
  title: string;
  excerpt: string;
  score: number;
}

interface ChatResponse {
  answer: string;
  sources: SourceSnippet[];
  conversationId: string;
}

interface LanguageOption {
  label: string;
  speechCode: string;
  ttsCode: string;
  answerInstruction: string | null;
}

interface BrowserSpeechRecognition {
  continuous: boolean;
  interimResults: boolean;
  lang: string;
  start(): void;
  stop(): void;
  onresult: ((event: SpeechRecognitionEventLike) => void) | null;
  onend: (() => void) | null;
  onerror?: (() => void) | null;
  onspeechstart?: (() => void) | null;
}

interface SpeechRecognitionEventLike {
  results: ArrayLike<ArrayLike<{ transcript: string }>>;
}

declare global {
  interface Window {
    SpeechRecognition?: new () => BrowserSpeechRecognition;
    webkitSpeechRecognition?: new () => BrowserSpeechRecognition;
  }
}

@Component({
  selector: 'app-chat',
  imports: [CommonModule, FormsModule],
  templateUrl: './chat.html',
  styleUrl: './chat.css',
})
export class ChatComponent {
  private readonly http = inject(HttpClient);
  private readonly platformId = inject(PLATFORM_ID);
  private readonly apiBaseUrl = 'http://localhost:8080/api';
  private recognition?: BrowserSpeechRecognition;
  private shouldResumeVoiceConversation = false;
  private recognitionActive = false;
  private voiceMessagePending = false;

  readonly starterPrompts = [
    'Explique-moi un concept complexe simplement.',
    "Analyse cette image et decris ce que tu vois.",
    'Reponds a partir de mes documents.',
    'Resume ce fichier rapidement.',
  ];

  readonly languageOptions: LanguageOption[] = [
    { label: 'Francais', speechCode: 'fr-FR', ttsCode: 'fr-FR', answerInstruction: 'Reponds en francais.' },
    { label: 'Arabe', speechCode: 'ar', ttsCode: 'ar', answerInstruction: 'Reponds en arabe.' },
    { label: 'Anglais', speechCode: 'en-US', ttsCode: 'en-US', answerInstruction: 'Answer in English.' },
    { label: 'Auto', speechCode: 'fr-FR', ttsCode: 'fr-FR', answerInstruction: null },
  ];

  readonly prompt = signal('');
  readonly selectedLanguage = signal('Francais');
  readonly temperature = signal(0.2);
  readonly maxTokens = signal(900);
  readonly knowledgeTitle = signal('');
  readonly knowledgeText = signal('');
  readonly isLoading = signal(false);
  readonly isIndexing = signal(false);
  readonly isRecording = signal(false);
  readonly isAssistantSpeaking = signal(false);
  readonly isVoiceConversation = signal(false);
  readonly isLoadingConversations = signal(false);
  readonly isSidebarCollapsed = signal(false);
  readonly isUtilityPanelOpen = signal(true);
  readonly indexStatus = signal('');
  readonly selectedImageName = signal('');
  readonly selectedDocumentName = signal('');
  readonly imagePreview = signal<string | null>(null);

  readonly conversations = signal<Conversation[]>([this.createConversation()]);
  readonly activeConversationId = signal(this.conversations()[0].id);

  readonly activeConversation = computed(
    () =>
      this.conversations().find((conversation) => conversation.id === this.activeConversationId()) ??
      this.conversations()[0],
  );

  readonly messages = computed(() => this.activeConversation().messages);
  readonly hasUserMessages = computed(() => this.messages().some((message) => message.role === 'user'));
  readonly totalSources = computed(() =>
    this.messages().reduce((count, message) => count + (message.sources?.length ?? 0), 0),
  );

  selectedImageFile: File | null = null;
  selectedDocumentFile: File | null = null;
  knowledgeFile: File | null = null;

  constructor() {
    if (isPlatformBrowser(this.platformId)) {
      this.loadConversations();
    }
  }

  sendMessage(fromVoice = false): void {
    const content = this.prompt().trim();
    if (!content && !this.selectedImageFile && !this.selectedDocumentFile) {
      return;
    }

    if (fromVoice) {
      this.voiceMessagePending = true;
      this.recognitionActive = false;
      this.recognition?.stop();
      this.isRecording.set(false);
    }

    const userMessage: ChatMessage = {
      role: 'user',
      content: content || 'Analyse cette image.',
      imagePreview: this.imagePreview(),
    };

    const activeConversation = this.activeConversation();
    const historyPayload = [...activeConversation.messages, userMessage];

    this.appendMessage(userMessage);
    this.prompt.set('');
    this.isLoading.set(true);

    const formData = new FormData();
    formData.append('message', this.buildPromptForSelectedLanguage(userMessage.content));
    formData.append('conversationId', activeConversation.id.startsWith('local-') ? '' : activeConversation.id);
    formData.append('history', JSON.stringify(historyPayload));
    formData.append('temperature', this.temperature().toString());
    formData.append('maxTokens', this.maxTokens().toString());
    if (this.selectedImageFile) {
      formData.append('image', this.selectedImageFile);
    }
    if (this.selectedDocumentFile) {
      formData.append('document', this.selectedDocumentFile);
    }

    this.http
      .post<ChatResponse>(`${this.apiBaseUrl}/chat`, formData)
      .pipe(
        finalize(() => {
          this.isLoading.set(false);
          this.voiceMessagePending = false;
          this.clearSelectedImage();
          this.clearSelectedDocument();
        }),
      )
      .subscribe({
        next: (response) => {
          this.appendMessage({
            role: 'assistant',
            content: response.answer,
            sources: response.sources,
          });
          this.updateConversationId(response.conversationId);
          this.refreshConversationTitle();
          if (fromVoice || this.isVoiceConversation()) {
            this.speak(response.answer, this.isVoiceConversation());
          }
        },
        error: (error) => {
          const message =
            error?.error?.message ||
            'La requete a echoue. Verifiez que Spring Boot, MongoDB et la cle API sont bien configures.';
          this.appendMessage({ role: 'assistant', content: message });
          if (this.isVoiceConversation()) {
            this.startVoiceListening();
          }
        },
      });
  }

  handleComposerKeydown(event: KeyboardEvent): void {
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault();
      this.sendMessage();
    }
  }

  indexText(): void {
    const text = this.knowledgeText().trim();
    if (!text) {
      this.indexStatus.set('Ajoutez du texte a indexer.');
      return;
    }

    this.isIndexing.set(true);
    this.indexStatus.set('');

    this.http
      .post(
        `${this.apiBaseUrl}/index`,
        {
          title: this.knowledgeTitle().trim() || 'Base de connaissances',
          text,
        },
        { responseType: 'text' },
      )
      .pipe(finalize(() => this.isIndexing.set(false)))
      .subscribe({
        next: (response) => {
          this.indexStatus.set(response);
          this.knowledgeText.set('');
        },
        error: (error) => {
          this.indexStatus.set(error?.error?.message || "Impossible d'indexer le texte.");
        },
      });
  }

  indexFile(): void {
    if (!this.knowledgeFile) {
      this.indexStatus.set('Selectionnez un fichier PDF, TXT ou Markdown.');
      return;
    }

    const formData = new FormData();
    formData.append('file', this.knowledgeFile);
    if (this.knowledgeTitle().trim()) {
      formData.append('title', this.knowledgeTitle().trim());
    }

    this.isIndexing.set(true);
    this.indexStatus.set('');

    this.http
      .post(`${this.apiBaseUrl}/index-file`, formData, { responseType: 'text' })
      .pipe(finalize(() => this.isIndexing.set(false)))
      .subscribe({
        next: (response) => {
          this.indexStatus.set(response);
          this.knowledgeFile = null;
        },
        error: (error) => {
          this.indexStatus.set(error?.error?.message || "Impossible d'indexer le fichier.");
        },
      });
  }

  useStarterPrompt(prompt: string): void {
    this.prompt.set(prompt);
  }

  toggleSidebar(): void {
    this.isSidebarCollapsed.update((value) => !value);
  }

  toggleUtilityPanel(): void {
    this.isUtilityPanelOpen.update((value) => !value);
  }

  startNewConversation(): void {
    const conversation = this.createConversation();
    this.conversations.update((current) => [conversation, ...current]);
    this.activeConversationId.set(conversation.id);
    this.prompt.set('');
    this.clearSelectedImage();
    this.clearSelectedDocument();
  }

  selectConversation(conversationId: string): void {
    this.activeConversationId.set(conversationId);
    this.clearSelectedImage();
    this.clearSelectedDocument();
  }

  onImageSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) {
      return;
    }

    this.selectedImageFile = file;
    this.selectedImageName.set(file.name);

    const reader = new FileReader();
    reader.onload = () => this.imagePreview.set((reader.result as string) || null);
    reader.readAsDataURL(file);
  }

  onKnowledgeFileSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    this.knowledgeFile = input.files?.[0] || null;
  }

  onChatDocumentSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) {
      return;
    }

    this.selectedDocumentFile = file;
    this.selectedDocumentName.set(file.name);
  }

  clearSelectedImage(): void {
    this.selectedImageFile = null;
    this.selectedImageName.set('');
    this.imagePreview.set(null);
  }

  clearSelectedDocument(): void {
    this.selectedDocumentFile = null;
    this.selectedDocumentName.set('');
  }

  toggleRecording(): void {
    if (!isPlatformBrowser(this.platformId)) {
      return;
    }

    this.isVoiceConversation.set(false);
    this.stopSpeaking();

    if (this.isRecording()) {
      this.recognitionActive = false;
      this.recognition?.stop();
      this.isRecording.set(false);
      return;
    }

    this.startRecognition(false);
  }

  toggleVoiceConversation(): void {
    if (!isPlatformBrowser(this.platformId)) {
      return;
    }

    if (this.isVoiceConversation()) {
      if (this.isAssistantSpeaking()) {
        this.stopSpeaking();
        this.startVoiceListening();
        return;
      }

      if (this.isLoading()) {
        return;
      }

      this.isVoiceConversation.set(false);
      this.recognitionActive = false;
      this.voiceMessagePending = false;
      this.recognition?.stop();
      this.stopSpeaking();
      return;
    }

    this.isVoiceConversation.set(true);
    this.startVoiceListening();
  }

  speak(text: string, resumeVoiceConversation = false): void {
    if (!isPlatformBrowser(this.platformId) || !('speechSynthesis' in window)) {
      return;
    }

    this.shouldResumeVoiceConversation = resumeVoiceConversation;
    window.speechSynthesis.cancel();
    const utterance = new SpeechSynthesisUtterance(text);
    utterance.lang = this.currentLanguage().ttsCode;
    const matchingVoice = this.findVoiceForLanguage(this.currentLanguage().ttsCode);
    if (matchingVoice) {
      utterance.voice = matchingVoice;
      utterance.lang = matchingVoice.lang;
    }
    utterance.rate = 1;
    utterance.onstart = () => this.isAssistantSpeaking.set(true);
    utterance.onend = () => {
      this.isAssistantSpeaking.set(false);
      const shouldRestart = this.shouldResumeVoiceConversation && this.isVoiceConversation();
      this.shouldResumeVoiceConversation = false;
      if (shouldRestart) {
        this.startVoiceListening();
      }
    };
    window.speechSynthesis.speak(utterance);
  }

  stopSpeaking(): void {
    if (isPlatformBrowser(this.platformId) && 'speechSynthesis' in window) {
      this.shouldResumeVoiceConversation = false;
      this.isAssistantSpeaking.set(false);
      window.speechSynthesis.cancel();
    }
  }

  conversationPreview(conversation: Conversation): string {
    const firstUserMessage = conversation.messages.find((message) => message.role === 'user');
    return firstUserMessage?.content || 'Nouvelle conversation';
  }

  private appendMessage(message: ChatMessage): void {
    const activeId = this.activeConversationId();
    this.conversations.update((current) =>
      current.map((conversation) =>
        conversation.id === activeId
          ? { ...conversation, messages: [...conversation.messages, message] }
          : conversation,
      ),
    );
  }

  private refreshConversationTitle(): void {
    const active = this.activeConversation();
    const firstUserMessage = active.messages.find((message) => message.role === 'user');
    if (!firstUserMessage) {
      return;
    }

    const title = firstUserMessage.content.slice(0, 48).trim();
    this.conversations.update((current) =>
      current.map((conversation) =>
        conversation.id === active.id
          ? { ...conversation, title: title || 'Nouvelle conversation' }
          : conversation,
      ),
    );
  }

  private updateConversationId(conversationId: string): void {
    if (!conversationId) {
      return;
    }

    const activeId = this.activeConversationId();
    this.conversations.update((current) =>
      current.map((conversation) =>
        conversation.id === activeId ? { ...conversation, id: conversationId } : conversation,
      ),
    );
    this.activeConversationId.set(conversationId);
  }

  private createConversation(): Conversation {
    return {
      id: this.generateLocalId(),
      title: 'Nouvelle conversation',
      createdAt: new Date().toLocaleDateString('fr-FR', {
        day: '2-digit',
        month: 'short',
      }),
      messages: [
        {
          role: 'assistant',
          content:
            'Bonjour. Je peux repondre naturellement, analyser une image, utiliser vos documents RAG et discuter avec vous a l oral.',
        },
      ],
    };
  }

  private generateLocalId(): string {
    return `local-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
  }

  private loadConversations(): void {
    this.isLoadingConversations.set(true);
    this.http
      .get<Conversation[]>(`${this.apiBaseUrl}/conversations`)
      .pipe(finalize(() => this.isLoadingConversations.set(false)))
      .subscribe({
        next: (conversations) => {
          if (conversations.length > 0) {
            this.conversations.set(conversations);
            this.activeConversationId.set(conversations[0].id);
          }
        },
        error: () => {
          // Fallback local only.
        },
      });
  }

  private startVoiceListening(): void {
    if (!this.isVoiceConversation() || this.isLoading() || this.recognitionActive || this.voiceMessagePending) {
      return;
    }

    this.startRecognition(true);
  }

  private startRecognition(voiceConversationMode: boolean): void {
    const RecognitionClass = window.SpeechRecognition || window.webkitSpeechRecognition;
    if (!RecognitionClass) {
      this.appendMessage({
        role: 'assistant',
        content: voiceConversationMode
          ? "La discussion audio n'est pas disponible dans ce navigateur."
          : "La reconnaissance vocale n'est pas disponible dans ce navigateur.",
      });
      this.isVoiceConversation.set(false);
      return;
    }

    this.recognition = new RecognitionClass();
    this.recognition.lang = this.currentLanguage().speechCode;
    this.recognition.continuous = false;
    this.recognition.interimResults = voiceConversationMode;
    this.recognition.onspeechstart = () => {
      if (voiceConversationMode && this.isAssistantSpeaking()) {
        this.stopSpeaking();
      }
    };
    this.recognition.onresult = (event) => {
      if (voiceConversationMode) {
        const latestResult = event.results[event.results.length - 1];
        const transcript = Array.from(latestResult)
          .map((item) => item.transcript)
          .join(' ')
          .trim();

        if (!transcript) {
          return;
        }

        this.prompt.set(transcript);

        const isFinal = Boolean((latestResult as ArrayLike<{ transcript: string }> & { isFinal?: boolean }).isFinal);
        if (isFinal && !this.isLoading() && !this.voiceMessagePending) {
          this.sendMessage(true);
        }
        return;
      }

      const transcript = Array.from(event.results)
        .flatMap((result) => Array.from(result))
        .map((item) => item.transcript)
        .join(' ')
        .trim();

      this.prompt.set(transcript);
    };
    this.recognition.onend = () => {
      this.recognitionActive = false;
      this.isRecording.set(false);
      if (
        voiceConversationMode &&
        this.isVoiceConversation() &&
        !this.isLoading() &&
        !this.shouldResumeVoiceConversation &&
        !this.voiceMessagePending
      ) {
        this.startVoiceListening();
      }
    };
    this.recognition.onerror = () => {
      this.recognitionActive = false;
      this.isRecording.set(false);
      if (!voiceConversationMode) {
        this.appendMessage({
          role: 'assistant',
          content: "Le micro n'a pas pu capter votre voix correctement.",
        });
      }
    };

    this.recognitionActive = true;
    this.isRecording.set(true);
    this.recognition.start();
  }

  private currentLanguage(): LanguageOption {
    return this.languageOptions.find((option) => option.label === this.selectedLanguage()) ?? this.languageOptions[0];
  }

  private buildPromptForSelectedLanguage(content: string): string {
    const answerInstruction = this.currentLanguage().answerInstruction;
    if (!answerInstruction) {
      return content;
    }

    return `${answerInstruction} ${content}`.trim();
  }

  private findVoiceForLanguage(languageCode: string): SpeechSynthesisVoice | null {
    if (!('speechSynthesis' in window)) {
      return null;
    }

    const normalizedCode = languageCode.toLowerCase();
    const baseCode = normalizedCode.split('-')[0];
    const voices = window.speechSynthesis.getVoices();

    return (
      voices.find((voice) => voice.lang.toLowerCase() === normalizedCode) ??
      voices.find((voice) => voice.lang.toLowerCase().startsWith(`${baseCode}-`)) ??
      voices.find((voice) => voice.lang.toLowerCase() === baseCode) ??
      null
    );
  }
}
