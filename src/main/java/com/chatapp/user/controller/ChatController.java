package com.chatapp.user.controller;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import com.chatapp.common.llm.LlmLimits;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.auth.AuthResult;
import com.chatapp.user.chat.ChatClientChatGateway;
import com.chatapp.user.chat.ChatGateway;
import com.chatapp.user.chat.ConversationPresenter;
import com.chatapp.user.chat.ConversationPresenter.Event;
import com.chatapp.user.chat.CryptoUi;
import com.chatapp.user.chat.GroupCryptoClient;
import com.chatapp.user.component.MessageCell;
import com.chatapp.user.component.UserDialogs;
import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.service.BlockService;
import com.chatapp.user.service.ChatService;
import com.chatapp.user.service.GroupService;
import com.chatapp.user.service.LlmAssistService;
import com.chatapp.user.session.UserSession;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ListView;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.application.Platform;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.kordamp.ikonli.javafx.FontIcon;

/** Shared conversation screen for direct messages and groups. */
public class ChatController implements AutoCloseable {

    private static final int SEARCH_PAGE_SIZE = 20;
    private static final int MAX_SEARCH_TERM_LENGTH = 4000;
    private static final Pattern AI_MENTION = Pattern.compile("^\\s*@AI(?:\\s+|$)");
    private static final ZoneId SEARCH_ZONE = ZoneId.systemDefault();
    private static final DateTimeFormatter SEARCH_TIME = DateTimeFormatter
            .ofPattern("dd/MM/yyyy HH:mm").withZone(SEARCH_ZONE);
    private static final Comparator<ChatMessageView> SEARCH_BY_TIME = Comparator
            .comparing(ChatMessageView::createdAt).thenComparing(ChatMessageView::messageId);

    private record SearchFilter(String username, LocalDate from, LocalDate to) { }

    private enum SearchOrder {
        NEWEST("Mới nhất trước"),
        OLDEST("Cũ nhất trước");

        private final String label;

        SearchOrder(String label) { this.label = label; }

        @Override public String toString() { return label; }
    }

    @FXML
    private ListView<ChatMessageView> messageList;
    @FXML
    private TextField messageInput;
    @FXML
    private Button sendButton;
    @FXML private FontIcon sendIcon;
    @FXML private Label aiMention;
    @FXML private Label aiStatus;
    @FXML private VBox aiSuggestions;
    @FXML private VBox aiOptions;
    private final LlmAssistService llm = new LlmAssistService(UserSession.instance());
    private final Tooltip sendTooltip = new Tooltip();
    private boolean aiMode;
    private boolean aiLoading;
    private long aiVersion;
    @FXML
    private Label conversationStatus;
    @FXML
    private Label peerName;
    @FXML
    private Button viewProfileButton;
    @FXML private Button reportSpamButton;
    @FXML private Button blockUserButton;
    @FXML private Button loadOlderButton;
    @FXML private Node directActions;
    @FXML private TabPane conversationTools;
    @FXML private Tab membersTab;
    @FXML private Tab searchTab;
    @FXML private GroupSettingsController groupSettingsController;
    @FXML private Button unlockGroupButton;

    @FXML private ListView<ChatService.Conversation> conversationList;
    private final List<AutoCloseable> subscriptions = new ArrayList<>();
    private boolean closed;
    private Stage profilePopup;
    private Stage spamReportPopup;
    private SpamReportController spamReportForm;
    @FXML private TextField searchInput;
    @FXML private ListView<ChatMessageView> searchResults;
    @FXML private Label searchStatus;
    @FXML private Button searchButton;
    @FXML private Button unlockSearchButton;
    @FXML private Button searchMore;
    @FXML private Button openSearchResultButton;
    private long searchVersion;
    private long conversationVersion;
    private Long searchCursor;
    private Long searchConversation;
    private GroupCryptoClient searchCrypto;
    private String searchTerm;
    private boolean searchLoading;
    private boolean searchFailed;
    private final ObservableList<ChatMessageView> searchMatches = FXCollections.observableArrayList();
    private final FilteredList<ChatMessageView> filteredSearchMatches = new FilteredList<>(searchMatches);
    private final SortedList<ChatMessageView> sortedSearchMatches =
            new SortedList<>(filteredSearchMatches, SEARCH_BY_TIME.reversed());
    private SearchFilter searchFilter = new SearchFilter("", null, null);
    private SearchOrder searchOrder = SearchOrder.NEWEST;
    private boolean mutationBusy;
    private boolean blockingUser;
    private long listVersion;
    private long groupsVersion;
    private long keyVersion;
    private boolean updatingConversations;
    private final ChatGateway gateway;
    private ChatGateway encryptedGateway;
    private final BlockService blocks = new BlockService(UserSession.instance());
    private ChatService chats;
    private GroupService groups;
    private List<ChatService.Conversation> directRows = List.of();
    private List<GroupService.Group> groupRows = List.of();
    private GroupService.Group activeGroup;
    private List<GroupService.Member> members = List.of();
    private final Map<Long, String> groupSenderNames = new HashMap<>();
    private final Set<Long> checkedGroupSenders = new HashSet<>();
    private long activeConversationId;
    private boolean unlockingGroup;
    private boolean groupKeyReady;
    private String groupStatus;
    private CompletableFuture<GroupCryptoClient> groupUnlock;
    private Long pendingGroupJump;
    private Consumer<UserRoute> shellNavigation;

    void navigateWithinShell(Consumer<UserRoute> navigation) { shellNavigation = navigation; }
    private ConversationPresenter presenter;
    private final ObservableList<ChatMessageView> items = FXCollections.observableArrayList();
    private final long openedUserId;
    private Consumer<Optional<AuthResult>> sessionListener;

    public ChatController() {
        this(new ChatClientChatGateway());
    }

    ChatController(ChatGateway gateway) {
        this.gateway = gateway;
        this.openedUserId = UserSession.instance().current().map(AuthResult::userId).orElse(0L);
        this.presenter = createPresenter(gateway);
    }

    private ConversationPresenter createPresenter(ChatGateway conversationGateway) {
        var next = new ConversationPresenter(conversationGateway, Platform::runLater, () -> openedUserId);
        next.addListener(this::onPresenterEvent);
        return next;
    }

    @FXML
    private void initialize() {
        sendButton.setTooltip(sendTooltip);
        setAiMode(false);
        clearAiSuggestions();
        aiStatus.visibleProperty().bind(aiStatus.textProperty().isNotEmpty());
        aiStatus.managedProperty().bind(aiStatus.visibleProperty());
        messageInput.setTextFormatter(new TextFormatter<>(change -> {
            if (aiMode || !change.isContentChange()) return change;
            String text = change.getControlNewText();
            var mention = AI_MENTION.matcher(text);
            if (mention.find()) {
                String draft = text.substring(mention.end());
                change.setRange(0, change.getControlText().length());
                change.setText(draft);
                change.selectRange(draft.length(), draft.length());
                setAiMode(true);
            }
            return change;
        }));
        messageInput.textProperty().addListener((property, old, text) -> clearAiSuggestions());
        messageInput.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (aiMode && (event.getCode() == KeyCode.ESCAPE || (event.getCode() == KeyCode.BACK_SPACE
                    && messageInput.getCaretPosition() == 0 && messageInput.getSelection().getLength() == 0))) {
                exitAiMode();
                event.consume();
            }
        });
        searchStatus.visibleProperty().bind(searchStatus.textProperty().isNotEmpty());
        searchStatus.managedProperty().bind(searchStatus.visibleProperty());
        messageList.setItems(items);
        messageList.getSelectionModel().setSelectionMode(javafx.scene.control.SelectionMode.MULTIPLE);
        searchResults.setItems(sortedSearchMatches);
        searchResults.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(ChatMessageView row, boolean empty) {
                super.updateItem(row,empty);
                if (empty || row == null) {
                    setText(null);
                } else {
                    String username = searchSenderUsername(row);
                    String sender = username.isBlank() ? "Người gửi #" + row.senderId() : "@" + username;
                    String context = searchConversation == null ? searchContext(row.conversationId()) + " · " : "";
                    setText(context + sender + " · " + SEARCH_TIME.format(row.createdAt()) + "\n" + row.text());
                }
                setWrapText(true);
            }
        });
        searchResults.setOnMouseClicked(event -> { if (event.getClickCount()==2) openSearchResult(); });
        openSearchResultButton.disableProperty().bind(searchResults.getSelectionModel().selectedItemProperty().isNull());
        messageList.setCellFactory(list -> new MessageCell(openedUserId, this::senderLabel));
        messageList.setOnMouseClicked(click -> {
            ChatMessageView selected = messageList.getSelectionModel().getSelectedItem();
            if (!sendButton.isDisabled() && selected != null && selected.state() == ChatMessageView.DeliveryState.FAILED) {
                presenter.retry(selected.clientMessageId());
            }
        });
        sessionListener = this::onSessionChanged;
        UserSession.instance().addListener(sessionListener);
        resetSearch();
        renderMode();
        conversationList.getSelectionModel().selectedItemProperty().addListener((property, old, next) -> {
            if (updatingConversations || next == null) return;
            if (next.group() == null) openConversation(next.conversationId());
            else openGroup(next.group());
        });
        var transport = UserSession.instance().transport();
        if (transport != null) {
            chats = new ChatService(transport);
            groups = new GroupService(transport);
            groupSettingsController.configure(groups, this::onRosterChanged, this::refreshGroups);
            subscriptions.add(groups.observeChanges(change -> Platform.runLater(() -> onGroupChanged(change)),
                    () -> Platform.runLater(this::refreshConversations)));
            subscriptions.add(transport.onEvent(event -> {
                String topic = event.path("event").asText();
                if ("CHAT_MESSAGE".equals(topic) || "FRIENDSHIP_CHANGED".equals(topic)) {
                    Platform.runLater(this::refreshDirectConversations);
                }
            }));
            refreshConversations();
        }
    }

    @FXML private void loadOlder() { presenter.loadOlder(); }

    @FXML private void refreshConversations() {
        refreshDirectConversations();
        refreshGroups();
        if (activeGroup != null) groupSettingsController.loadMembers();
    }

    private void refreshDirectConversations() {
        if (closed || chats == null) return;
        loadConversations(null, new ArrayList<>(), ++listVersion);
    }

    private void loadConversations(Long after, List<ChatService.Conversation> rows, long version) {
        chats.list(after).whenComplete((page, error) -> Platform.runLater(() -> {
            if (closed || version != listVersion) return;
            if (error != null) {
                if (activeGroup == null) conversationStatus.setText(AuthFailure.message(error));
                return;
            }
            rows.addAll(page);
            if (page.size() == 100) { loadConversations(page.getLast().conversationId(), rows, version); return; }
            directRows = rows;
            if (searchConversation == null) refreshSearchSenders();
            if (activeGroup == null && activeConversationId != 0) updateDirectHeader();
            renderConversations();
        }));
    }

    private void refreshGroups() {
        if (closed || groups == null) return;
        long version = ++groupsVersion;
        groups.listGroups().whenCompleteAsync((result, failure) -> {
            if (closed || version != groupsVersion) return;
            if (failure != null) {
                if (activeConversationId == 0) conversationStatus.setText(AuthFailure.message(failure));
                return;
            }
            groupRows = result;
            searchResults.refresh();
            renderSearchUnlock();
            if (activeGroup != null) {
                var latest = result.stream().filter(group -> group.conversationId() == activeConversationId).findFirst();
                if (latest.isPresent()) {
                    activeGroup = latest.get();
                    peerName.setText(activeGroup.groupName());
                    groupSettingsController.updateGroup(activeGroup);
                } else {
                    groupSettingsController.loseMembership();
                }
            }
            renderConversations();
        }, Platform::runLater);
    }

    private void renderConversations() {
        var rows = new ArrayList<>(directRows);
        for (var group : groupRows) rows.add(new ChatService.Conversation(group));
        rows.sort(Comparator.comparingLong(ChatService.Conversation::conversationId));
        updatingConversations = true;
        try {
            conversationList.getItems().setAll(rows);
            conversationList.getSelectionModel().clearSelection();
            rows.stream().filter(row -> row.conversationId() == activeConversationId)
                    .findFirst().ifPresent(conversationList.getSelectionModel()::select);
        } finally {
            updatingConversations = false;
        }
    }

    private void onGroupChanged(GroupService.Change change) {
        if (closed) return;
        boolean departed = change.endsMembership(openedUserId);
        if (activeGroup != null && change.conversationId() == activeConversationId) {
            if (departed) groupSettingsController.loseMembership();
            else if (!"RENAMED".equals(change.type())) groupSettingsController.loadMembers();
        } else if (departed) {
            removeGroupRow(change.conversationId());
        }
        if (departed && searchConversation == null && searchTerm != null) {
            startSearch(searchTerm, null);
        }
        refreshGroups();
    }

    private void removeGroupRow(long conversationId) {
        groupRows = groupRows.stream().filter(row -> row.conversationId() != conversationId).toList();
        renderConversations();
    }

    @FXML
    private void sendMessage() {
        if (sendButton.isDisabled()) return;
        if (aiMode) {
            requestAiSuggestions();
            return;
        }
        presenter.send(messageInput.getText());
        messageInput.clear();
    }

    private void requestAiSuggestions() {
        if (aiLoading) return;
        String input = messageInput.getText().strip();
        if (input.length() > LlmLimits.INPUT_LENGTH || input.indexOf(0) >= 0) {
            aiStatus.setText("Nội dung AI tối đa " + LlmLimits.INPUT_LENGTH + " ký tự.");
            return;
        }
        long version = ++aiVersion;
        long conversation = activeConversationId;
        boolean encrypted = activeGroup != null && activeGroup.encrypted();
        if (encrypted) {
            var confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "Chia sẻ bản nháp và tối đa 10 tin nhắn gần nhất đã giải mã với nhà cung cấp AI?",
                    ButtonType.OK, ButtonType.CANCEL);
            confirm.setTitle("Chia sẻ nội dung nhóm");
            confirm.setHeaderText(null);
            confirm.initOwner(messageInput.getScene().getWindow());
            UserDialogs.style(confirm);
            if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK || version != aiVersion || closed
                    || sendButton.isDisabled()) return;
        }
        aiLoading = true;
        show(aiSuggestions, false);
        aiStatus.setText("Đang tạo ba gợi ý…");
        ChatGateway history = encryptedGateway == null ? gateway : encryptedGateway;
        llm.recentContext(history, conversation).thenComposeAsync(recent -> {
            if (closed || version != aiVersion) return CompletableFuture.completedFuture(List.<String>of());
            return llm.suggestComposer(input, recent, openedUserId, encrypted, true);
        }, Platform::runLater).whenCompleteAsync((options, failure) -> {
            if (closed || version != aiVersion) return;
            aiLoading = false;
            if (failure != null) {
                aiStatus.setText(AuthFailure.message(failure));
                return;
            }
            aiStatus.setText("");
            aiOptions.getChildren().setAll(options.stream().map(option -> {
                var choice = new Button(option);
                choice.setMaxWidth(Double.MAX_VALUE);
                choice.setWrapText(true);
                choice.getStyleClass().add("chat-ai-option");
                choice.setAccessibleText("Gửi: " + option);
                choice.setOnAction(event -> {
                    if (closed || version != aiVersion || sendButton.isDisabled()) return;
                    presenter.send(option);
                    exitAiMode();
                    messageInput.clear();
                    messageInput.requestFocus();
                });
                return choice;
            }).toList());
            show(aiSuggestions, true);
        }, Platform::runLater);
    }

    @FXML private void rejectAiSuggestions() {
        clearAiSuggestions();
        messageInput.requestFocus();
    }

    @FXML private void exitAiMode() {
        setAiMode(false);
        clearAiSuggestions();
        messageInput.requestFocus();
    }

    private void setAiMode(boolean active) {
        aiMode = active;
        show(aiMention, active);
        messageInput.setPromptText(active ? "Nhập bản nháp hoặc yêu cầu cho AI…" : "Nhập tin nhắn hoặc gõ @AI…");
        String action = active ? "Tạo gợi ý với AI" : "Gửi tin nhắn";
        sendButton.setAccessibleText(action);
        sendTooltip.setText(action);
        sendIcon.setIconLiteral(active ? "fas-magic" : "fas-paper-plane");
    }

    private void clearAiSuggestions() {
        aiVersion++;
        aiLoading = false;
        aiStatus.setText("");
        aiOptions.getChildren().clear();
        show(aiSuggestions, false);
    }

    /** Called by friends/search screens once CHAT-01 supplies the conversation id. */
    public void openConversation(long conversationId) {
        switchConversation(conversationId, null);
        presenter.openConversation(conversationId);
        updateDirectHeader();
    }

    public void openGroup(GroupService.Group group) {
        openGroup(group, null);
    }

    private void openGroup(GroupService.Group group, Long messageId) {
        if (activeGroup != null && activeConversationId == group.conversationId() && !members.isEmpty()) return;
        switchConversation(group.conversationId(), group, messageId != null);
        pendingGroupJump = messageId;
        if (messageId != null) conversationTools.getSelectionModel().select(searchTab);
        peerName.setText(group.groupName());
        groupSettingsController.loadMembers();
        if (groupRows.stream().noneMatch(row -> row.conversationId() == group.conversationId())) refreshGroups();
    }

    private void switchConversation(long conversationId, GroupService.Group group) {
        switchConversation(conversationId, group, false);
    }

    private void switchConversation(long conversationId, GroupService.Group group, boolean keepSearch) {
        conversationVersion++;
        boolean clearSearch = !keepSearch && (group != null || searchConversation != null);
        detachConversation();
        activeConversationId = conversationId;
        activeGroup = group;
        members = List.of();
        groupSenderNames.clear();
        checkedGroupSenders.clear();
        groupStatus = null;
        groupSettingsController.setGroup(group);
        messageInput.clear();
        items.clear();
        if (spamReportPopup != null) spamReportPopup.close();
        if (clearSearch) resetSearch();
        renderConversations();
        renderMode();
    }

    private void detachConversation() {
        pendingGroupJump = null;
        setAiMode(false);
        clearAiSuggestions();
        presenter.detach();
        if (encryptedGateway != null) {
            encryptedGateway.close();
            encryptedGateway = null;
            presenter = createPresenter(gateway);
        }
        keyVersion++;
        unlockingGroup = false;
        groupKeyReady = false;
    }

    private void onRosterChanged(List<GroupService.Member> roster) {
        boolean joined = members.isEmpty();
        members = roster;
        if (members.isEmpty()) {
            conversationVersion++;
            detachConversation();
            items.clear();
            groupSenderNames.clear();
            checkedGroupSenders.clear();
            if (searchConversation != null) resetSearch();
            messageInput.clear();
            if (spamReportPopup != null) spamReportPopup.close();
            removeGroupRow(activeConversationId);
            groupStatus = "Bạn không còn là thành viên của nhóm này.";
        } else {
            for (var member : members) groupSenderNames.put(member.userId(), member.username());
            messageList.refresh();
            if (searchConversation != null) refreshSearchSenders();
            if (spamReportForm != null) spamReportForm.setUsers(reportableMembers());
            if (joined) {
                groupStatus = null;
                if (activeGroup.encrypted()) unlockGroup();
                else openGroupHistory();
            } else if (encryptedGateway != null) {
                prepareGroupKey();
            }
        }
        renderStatus();
    }

    @FXML private void unlockGroup() {
        if (members.isEmpty() || unlockingGroup || encryptedGateway != null) return;
        long version = conversationVersion;
        unlockingGroup = true;
        groupStatus = "Đang mở khóa nhóm…";
        renderStatus();
        if (groupUnlock == null || groupUnlock.isDone()) groupUnlock = CryptoUi.unlock();
        groupUnlock.whenCompleteAsync((crypto, failure) -> {
            if (closed || version != conversationVersion) return;
            unlockingGroup = false;
            if (failure != null) {
                groupStatus = CryptoUi.message(failure);
                renderStatus();
                return;
            }
            encryptedGateway = new ChatClientChatGateway(activeConversationId, crypto);
            presenter = createPresenter(encryptedGateway);
            openGroupHistory();
            prepareGroupKey();
        }, Platform::runLater);
    }

    private void openGroupHistory() {
        presenter.openConversation(activeConversationId);
        if (pendingGroupJump != null) {
            long messageId = pendingGroupJump;
            pendingGroupJump = null;
            jumpToMessage(messageId);
        }
    }

    private void prepareGroupKey() {
        long version = ++keyVersion;
        groupKeyReady = false;
        groupStatus = "Đang tải khóa nhóm…";
        renderStatus();
        UserSession.instance().crypto().prepare(activeConversationId).whenCompleteAsync((key, failure) -> {
            if (closed || version != keyVersion) return;
            groupKeyReady = failure == null;
            groupStatus = failure == null ? null : CryptoUi.message(failure);
            renderStatus();
        }, Platform::runLater);
    }

    private String senderLabel(ChatMessageView message) {
        if (activeGroup == null) return "";
        if (message.senderId() == openedUserId) {
            return UserSession.instance().current().map(auth -> "@" + auth.username()).orElse("");
        }
        if (!message.senderUsername().isBlank()) return "@" + message.senderUsername();
        String username = groupSenderNames.get(message.senderId());
        return username == null ? "Thành viên #" + message.senderId() : "@" + username;
    }

    private void updateDirectHeader() {
        peerName.setText(activeConversationId == 0 ? "Chưa chọn hội thoại"
                : findPeer(activeConversationId).map(row -> "@" + row.username()).orElse("Hội thoại #" + activeConversationId));
        renderStatus();
    }

    /** Called by search/history screens to scroll to a message outside the page. */
    public void jumpToMessage(long messageId) {
        long version = conversationVersion;
        presenter.jumpToMessage(messageId).whenComplete((index, error) -> Platform.runLater(() -> {
            if (closed || version != conversationVersion) return;
            if (error != null || index == null || index < 0) {
                conversationStatus.setText("Tin nhắn không còn hiển thị hoặc không tải được. Hãy tìm lại.");
            } else {
                // A pushed message/history refresh may have moved the index before this UI task.
                for (int current = 0; current < items.size(); current++) {
                    if (Objects.equals(items.get(current).messageId(), messageId)) {
                        messageList.scrollTo(current);
                        messageList.getSelectionModel().clearAndSelect(current);
                        messageList.requestFocus();
                        break;
                    }
                }
            }
        }));
    }

    @FXML private void showSearch() {
        conversationTools.getSelectionModel().select(searchTab);
        searchInput.requestFocus();
    }

    private void resetSearch() {
        searchVersion++;
        searchTerm = null;
        searchConversation = null;
        searchCrypto = null;
        searchCursor = null;
        searchLoading = false;
        searchFailed = false;
        searchMore.setDisable(true);
        searchMatches.clear();
        searchStatus.setText("");
        renderSearchUnlock();
    }

    static boolean validSearchTerm(String term) {
        return term != null && !term.isBlank() && term.length() <= MAX_SEARCH_TERM_LENGTH;
    }

    void searchAllMessages(String term) {
        searchInput.setText(term);
        showSearch();
        startSearch(term, null);
    }

    @FXML private void searchMessages() {
        if (searchButton.isDisabled()) return;
        startSearch(searchInput.getText(), activeGroup == null ? null : activeConversationId);
    }

    private void startSearch(String term, Long groupConversation) {
        resetSearch();
        if (!validSearchTerm(term)) {
            searchStatus.setText("Nhập nội dung cần tìm (tối đa " + MAX_SEARCH_TERM_LENGTH + " ký tự).");
            return;
        }
        searchConversation = groupConversation;
        searchTerm = term;
        searchCrypto = groupConversation == null ? UserSession.instance().crypto() : null;
        renderSearchUnlock();
        loadSearchPage();
    }

    private void renderSearchUnlock() {
        show(unlockSearchButton, searchTerm != null && searchConversation == null && searchCrypto == null
                && groupRows.stream().anyMatch(GroupService.Group::encrypted));
    }

    @FXML private void unlockSearch() {
        long version = searchVersion;
        unlockSearchButton.setDisable(true);
        if (groupUnlock == null || groupUnlock.isDone()) groupUnlock = CryptoUi.unlock();
        groupUnlock.whenCompleteAsync((identity, error) -> {
            if (closed) return;
            unlockSearchButton.setDisable(false);
            if (version != searchVersion) return;
            if (error == null) startSearch(searchTerm, null);
            else searchStatus.setText(CryptoUi.message(error));
        }, Platform::runLater);
    }

    private Optional<GroupService.Group> findGroup(long conversationId) {
        return groupRows.stream().filter(group -> group.conversationId() == conversationId).findFirst();
    }

    private String searchContext(long conversationId) {
        return findGroup(conversationId).map(GroupService.Group::groupName)
                .or(() -> findPeer(conversationId).map(peer -> "@" + peer.username()))
                .orElse("#" + conversationId);
    }

    @FXML private void filterSearchResults() {
        var usernames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        UserSession.instance().current().map(AuthResult::username).ifPresent(usernames::add);
        if (searchConversation != null || (searchTerm == null && activeGroup != null)) {
            usernames.addAll(groupSenderNames.values());
        } else {
            directRows.forEach(row -> usernames.add(row.username()));
        }
        searchMatches.stream().map(this::searchSenderUsername).filter(name -> !name.isBlank()).forEach(usernames::add);
        var username = new ComboBox<>(FXCollections.observableArrayList(usernames));
        username.getItems().addFirst("");
        username.setEditable(true);
        username.setPromptText("Tất cả người gửi");
        username.setValue(searchFilter.username());
        var from = new DatePicker(searchFilter.from());
        var to = new DatePicker(searchFilter.to());
        var error = new Label();
        error.setWrapText(true);
        var fields = new GridPane(10, 10);
        fields.addRow(0, searchFieldLabel("Tên người gửi", username), username);
        fields.addRow(1, searchFieldLabel("Từ ngày", from), from);
        fields.addRow(2, searchFieldLabel("Đến ngày", to), to);
        fields.add(error, 0, 3, 2, 1);

        var dialog = new Dialog<SearchFilter>();
        dialog.initOwner(searchInput.getScene().getWindow());
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("Lọc kết quả tìm kiếm");
        var apply = new ButtonType("Áp dụng", ButtonData.OK_DONE);
        var clear = new ButtonType("Xóa bộ lọc", ButtonData.OTHER);
        var pane = dialog.getDialogPane();
        pane.setContent(fields);
        pane.getButtonTypes().addAll(apply, clear, new ButtonType("Hủy", ButtonData.CANCEL_CLOSE));
        UserDialogs.style(dialog);
        pane.lookupButton(apply).addEventFilter(ActionEvent.ACTION, event -> {
            try {
                from.commitValue();
                to.commitValue();
                if (from.getValue() == null || to.getValue() == null || !from.getValue().isAfter(to.getValue())) return;
                error.setText("Ngày bắt đầu phải trước hoặc bằng ngày kết thúc.");
            } catch (java.time.DateTimeException exception) {
                error.setText("Nhập ngày hợp lệ.");
            }
            event.consume();
        });
        dialog.setResultConverter(choice -> {
            if (choice == clear) return new SearchFilter("", null, null);
            if (choice != apply) return null;
            return new SearchFilter(username.getEditor().getText().strip().replaceFirst("^@", ""),
                    from.getValue(), to.getValue());
        });
        dialog.showAndWait().ifPresent(filter -> {
            searchFilter = filter;
            refreshSearchSenders();
        });
    }

    private static Label searchFieldLabel(String text, Node field) {
        var label = new Label(text);
        label.setLabelFor(field);
        return label;
    }

    @FXML private void sortSearchResults() {
        var dialog = new ChoiceDialog<>(searchOrder, SearchOrder.values());
        dialog.initOwner(searchInput.getScene().getWindow());
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("Sắp xếp kết quả tìm kiếm");
        dialog.setHeaderText(null);
        dialog.setContentText("Thứ tự thời gian");
        UserDialogs.style(dialog);
        dialog.showAndWait().ifPresent(order -> {
            searchOrder = order;
            sortedSearchMatches.setComparator(order == SearchOrder.OLDEST ? SEARCH_BY_TIME : SEARCH_BY_TIME.reversed());
        });
    }

    private String searchSenderUsername(ChatMessageView row) {
        if (row.senderId() == openedUserId) {
            return UserSession.instance().current().map(AuthResult::username).orElse("");
        }
        if (!row.senderUsername().isBlank()) return row.senderUsername();
        if (searchConversation != null) return groupSenderNames.getOrDefault(row.senderId(), "");
        return findPeer(row.conversationId()).filter(peer -> peer.peerId() == row.senderId())
                .map(ChatService.Conversation::username).orElse("");
    }

    private void refreshSearchSenders() {
        SearchFilter filter = searchFilter;
        filteredSearchMatches.setPredicate(row -> {
            if (!filter.username().isEmpty() && !filter.username().equalsIgnoreCase(searchSenderUsername(row))) {
                return false;
            }
            LocalDate date = row.createdAt().atZone(SEARCH_ZONE).toLocalDate();
            return (filter.from() == null || !date.isBefore(filter.from()))
                    && (filter.to() == null || !date.isAfter(filter.to()));
        });
        searchResults.refresh();
        updateSearchCount();
    }

    private void updateSearchCount() {
        if (searchTerm != null && !searchLoading && !searchFailed) {
            searchStatus.setText(sortedSearchMatches.size() + " kết quả");
        }
    }

    @FXML private void loadSearchPage() {
        if (searchTerm == null || searchLoading || (searchConversation != null && searchButton.isDisabled())) return;
        long version = searchVersion;
        searchLoading = true;
        searchFailed = false;
        searchMore.setDisable(true);
        searchStatus.setText("Đang tìm…");
        if (searchConversation != null) {
            searchGroupHistory(version, searchCursor, searchTerm.toLowerCase(Locale.ROOT), new ArrayList<>());
            return;
        }
        searchGlobalPage(version, searchCursor);
    }

    private void searchGlobalPage(long version, Long before) {
        gateway.searchGlobally(searchTerm, before, SEARCH_PAGE_SIZE, searchCrypto).whenCompleteAsync((page, error) -> {
            if (closed || version != searchVersion) return;
            if (error != null) {
                showSearchError(error);
                return;
            }
            if (page.matches().isEmpty() && page.cursor() != null) {
                searchGlobalPage(version, page.cursor());
                return;
            }
            displaySearchResults(page.matches(), page.cursor(), page.cursor() != null);
        }, Platform::runLater);
    }

    private void searchGroupHistory(long version, Long before, String term, List<ChatMessageView> matches) {
        ChatGateway history = encryptedGateway == null ? gateway : encryptedGateway;
        history.history(searchConversation, before, SEARCH_PAGE_SIZE).whenCompleteAsync((rows, error) -> {
            if (closed || version != searchVersion) return;
            if (error != null) {
                showSearchError(error);
                return;
            }
            if (rows.isEmpty()) {
                displaySearchResults(matches, before, false);
                return;
            }
            for (var message : rows.reversed()) {
                if (message.messageId() != null && message.readable()
                        && message.text().toLowerCase(Locale.ROOT).contains(term)) {
                    matches.add(message);
                    if (matches.size() == SEARCH_PAGE_SIZE) {
                        displaySearchResults(matches, message.messageId(), true);
                        return;
                    }
                }
            }
            Long next = rows.getFirst().messageId();
            if (next == null || next.equals(before)) {
                showSearchError(new IllegalStateException("Không thể tiếp tục tìm kiếm trong lịch sử nhóm."));
                return;
            }
            // History responses may be shortened to fit the wire frame, so only an empty page ends the scan.
            searchGroupHistory(version, next, term, matches);
        }, Platform::runLater);
    }

    private void showSearchError(Throwable error) {
        searchLoading = false;
        searchFailed = true;
        searchStatus.setText(AuthFailure.message(error));
        searchMore.setDisable(false);
    }

    private void displaySearchResults(List<ChatMessageView> rows, Long next, boolean more) {
        searchMatches.addAll(rows);
        searchCursor = next;
        searchMore.setDisable(!more);
        searchLoading = false;
        updateSearchCount();
    }

    @FXML private void openSearchResult() {
        var row = searchResults.getSelectionModel().getSelectedItem();
        if (row == null || row.messageId() == null) return;
        if (row.conversationId() == activeConversationId) {
            if (activeGroup != null && presenter.conversationId() == 0) pendingGroupJump = row.messageId();
            else jumpToMessage(row.messageId());
            return;
        }
        var group = findGroup(row.conversationId());
        if (group.isPresent()) {
            openGroup(group.get(), row.messageId());
        } else if (groups == null || findPeer(row.conversationId()).isPresent()) {
            openConversation(row.conversationId());
            jumpToMessage(row.messageId());
        } else {
            long version = conversationVersion;
            long search = searchVersion;
            groups.findGroup(row.conversationId()).whenCompleteAsync((result, error) -> {
                if (closed || version != conversationVersion || search != searchVersion
                        || !row.equals(searchResults.getSelectionModel().getSelectedItem())) return;
                if (error != null) searchStatus.setText(AuthFailure.message(error));
                else if (result.isPresent()) openGroup(result.get(), row.messageId());
                else {
                    openConversation(row.conversationId());
                    jumpToMessage(row.messageId());
                }
            }, Platform::runLater);
        }
    }

    @FXML private void hideSelected() {
        var ids = messageList.getSelectionModel().getSelectedItems().stream()
                .map(ChatMessageView::messageId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty() || ids.size()>100) { conversationStatus.setText("Chọn từ 1 đến 100 tin (Ctrl/Shift để chọn nhiều)."); return; }
        mutateHistory(false,ids);
    }

    @FXML private void clearHistory() { mutateHistory(true, List.of()); }

    private void mutateHistory(boolean clear, List<Long> ids) {
        long conversation = presenter.conversationId();
        if (activeGroup != null || mutationBusy || conversation<=0) return;
        long version = conversationVersion;
        if (presenter.messages().stream().anyMatch(row -> row.state()!=ChatMessageView.DeliveryState.SENT)) {
            conversationStatus.setText("Hãy gửi lại hoặc chờ các tin đang gửi trước khi xóa lịch sử."); return;
        }
        var dialog = new Alert(Alert.AlertType.CONFIRMATION,
                clear ? "Xóa toàn bộ lịch sử của bạn? Người còn lại vẫn thấy bản sao của họ."
                      : "Ẩn " + ids.size() + " tin khỏi lịch sử của bạn? Người còn lại vẫn thấy các tin này.",
                ButtonType.OK, ButtonType.CANCEL);
        UserDialogs.styleDanger(dialog);
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        if (closed || version != conversationVersion) return;
        mutationBusy = true;
        renderStatus();
        var future = clear ? gateway.clear(conversation) : gateway.hide(conversation,ids);
        future.whenComplete((ignored,error) -> Platform.runLater(() -> {
            mutationBusy = false;
            if (closed) return;
            renderStatus();
            if (version != conversationVersion) return;
            if (error != null) { conversationStatus.setText(AuthFailure.message(error)); return; }
            resetSearch();
            searchStatus.setText("Lịch sử đã thay đổi; hãy tìm lại.");
            if (presenter.conversationId() == conversation) {
                items.clear();
                presenter.openConversation(conversation);
            }
        }));
    }

    /** Detach socket listeners when the account changes or the app closes. */
    public void close() {
        if (closed) return;
        closed = true;
        if (profilePopup != null) {
            profilePopup.close();
        }
        if (spamReportPopup != null) {
            spamReportPopup.close();
        }
        for (var subscription : subscriptions) { try { subscription.close(); } catch (Exception ignored) { } }
        subscriptions.clear();
        if (sessionListener != null) {
            UserSession.instance().removeListener(sessionListener);
            sessionListener = null;
        }
        detachConversation();
        groupSettingsController.close();
        gateway.close();
    }

    private void onSessionChanged(Optional<AuthResult> session) {
        long nextUserId = session.map(AuthResult::userId).orElse(0L);
        if (nextUserId != openedUserId) {
            close();
            items.clear();
            resetSearch();
        }
    }

    private void onPresenterEvent(Event event, String message) {
        if (closed) return;
        switch (event) {
            case MESSAGES -> replaceMessages(false);
            case HISTORY -> replaceMessages(true);
            case STATE -> renderStatus();
            case ERROR -> { replaceMessages(false); renderStatus(); }
            default -> { }
        }
    }

    private void replaceMessages(boolean olderHistory) {
        int previousSize = items.size();
        ChatMessageView firstVisibleAnchor = olderHistory && !items.isEmpty() ? items.getFirst() : null;
        var messages = presenter.messages();
        if (activeGroup != null) updateGroupSenders(messages);
        var selection = messageList.getSelectionModel();
        var selectedIds = new HashSet<Long>();
        for (var selected : selection.getSelectedItems()) {
            if (selected.messageId() != null) selectedIds.add(selected.messageId());
        }
        selection.clearSelection();
        items.setAll(messages);
        if (!selectedIds.isEmpty()) {
            for (int index = 0; index < items.size(); index++) {
                if (selectedIds.contains(items.get(index).messageId())) selection.select(index);
            }
        }
        if (presenter.state() == ConversationPresenter.State.ERROR && conversationStatus != null) {
            conversationStatus.setText(presenter.error());
        }
        if (firstVisibleAnchor != null) {
            int anchorIndex = items.indexOf(firstVisibleAnchor);
            if (anchorIndex >= 0) messageList.scrollTo(anchorIndex);
        } else if (items.size() > previousSize) {
            messageList.scrollTo(items.size() - 1);
        }
    }

    private void updateGroupSenders(List<ChatMessageView> messages) {
        for (var message : messages) {
            if (!message.senderUsername().isBlank()) {
                groupSenderNames.put(message.senderId(), message.senderUsername());
            }
        }
        boolean refreshRoster = false;
        for (var message : messages) {
            long sender = message.senderId();
            if (sender > 0 && sender != openedUserId && !groupSenderNames.containsKey(sender)
                    && checkedGroupSenders.add(sender)) {
                refreshRoster = true;
            }
        }
        if (refreshRoster) groupSettingsController.loadMembers();
    }

    private void renderMode() {
        boolean group = activeGroup != null;
        show(directActions, !group);
        show(viewProfileButton, !group);
        show(blockUserButton, !group);
        if (group) {
            if (!conversationTools.getTabs().contains(membersTab)) conversationTools.getTabs().addFirst(membersTab);
            conversationTools.getSelectionModel().select(membersTab);
        } else {
            conversationTools.getTabs().remove(membersTab);
            conversationTools.getSelectionModel().select(searchTab);
        }
        renderStatus();
    }

    private static void show(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private void renderStatus() {
        if (conversationStatus == null || closed) return;
        String status = switch (presenter.state()) {
            case IDLE -> "Chưa mở hội thoại.";
            case LOADING -> "Đang tải tin nhắn…";
            case READY -> presenter.error() == null ? "Sẵn sàng" : presenter.error();
            case ERROR -> presenter.error();
        };
        boolean group = activeGroup != null;
        boolean encrypted = group && activeGroup.encrypted();
        conversationStatus.setText(groupStatus == null ? status : groupStatus);
        boolean historyAvailable = presenter.conversationId() > 0;
        boolean searchLocked = group && !historyAvailable;
        searchInput.setDisable(searchLocked);
        searchButton.setDisable(searchLocked);
        boolean canSend = historyAvailable && presenter.state() != ConversationPresenter.State.LOADING
                && (group ? !members.isEmpty() && (!encrypted || groupKeyReady) : !mutationBusy);
        sendButton.setDisable(!canSend);
        messageInput.setDisable(!canSend);
        loadOlderButton.setDisable(!historyAvailable);
        var peer = findPeer(activeConversationId);
        viewProfileButton.setDisable(peer.isEmpty());
        reportSpamButton.setDisable(group ? reportableMembers().isEmpty() : peer.isEmpty());
        blockUserButton.setDisable(group || peer.isEmpty() || blockingUser);
        show(unlockGroupButton, encrypted && !members.isEmpty() && encryptedGateway == null);
        unlockGroupButton.setDisable(unlockingGroup);
    }

    @FXML
    private void openGroups() {
        navigate(UserRoute.GROUPS, messageList);
    }

    @FXML
    private void openProfile() {
        if (closed || profilePopup != null || messageList.getScene() == null
                || messageList.getScene().getWindow() == null) {
            return;
        }

        long conversationId = activeConversationId;
        if (conversationId <= 0) {
            conversationStatus.setText("Hãy chọn một hội thoại để xem hồ sơ.");
            return;
        }

        var peer = findPeer(conversationId);
        if (peer.isEmpty()) {
            conversationStatus.setText("Không tìm thấy người bên kia hội thoại. Hãy làm mới danh sách hội thoại.");
            return;
        }

        try {
            var loader = UserNavigator.createLoader(UserRoute.PROFILE.getFxmlPath());
            var scene = new Scene(loader.load(), 460, 460);
            scene.getStylesheets().setAll(messageList.getScene().getStylesheets());

            Stage popup = new Stage();
            popup.initOwner(messageList.getScene().getWindow());
            popup.initModality(Modality.WINDOW_MODAL);
            popup.setTitle("Hồ sơ @" + peer.get().username());
            popup.setScene(scene);
            popup.setOnHidden(event -> profilePopup = null);

            ProfileController controller = loader.getController();
            controller.onShowFriend(peer.get().peerId());
            profilePopup = popup;
            popup.show();
        } catch (IOException exception) {
            conversationStatus.setText("Không mở được hồ sơ: " + exception.getMessage());
        }
    }

    @FXML
    private void reportSpam() {
        if (closed || spamReportPopup != null || messageList.getScene() == null
                || messageList.getScene().getWindow() == null) {
            return;
        }

        boolean group = activeGroup != null;
        var users = group ? reportableMembers() : findPeer(activeConversationId)
                .map(ChatService.Conversation::username).filter(username -> !username.isBlank()).stream().toList();
        if (users.isEmpty()) return;

        try {
            var loader = UserNavigator.createLoader(UserRoute.SPAM_REPORT.getFxmlPath());
            ScrollPane form = loader.load();
            form.setPrefViewportWidth(500);

            Stage popup = new Stage();
            popup.initOwner(messageList.getScene().getWindow());
            popup.initModality(Modality.WINDOW_MODAL);
            popup.setTitle("Báo cáo spam");
            popup.setScene(new Scene(form));
            popup.setOnHidden(event -> {
                spamReportPopup = null;
                spamReportForm = null;
            });

            SpamReportController controller = loader.getController();
            if (group) controller.onShowForGroup(users);
            else controller.onShowForUser(users.getFirst());
            spamReportForm = controller;
            spamReportPopup = popup;
            popup.show();
        } catch (IOException exception) {
            conversationStatus.setText("Không mở được biểu mẫu báo cáo spam: " + exception.getMessage());
        }
    }

    @FXML
    private void blockUser() {
        var peer = findPeer(activeConversationId);
        if (closed || activeGroup != null || blockingUser || peer.isEmpty()
                || messageList.getScene() == null || messageList.getScene().getWindow() == null) return;
        var target = peer.orElseThrow();
        var confirmation = new Alert(Alert.AlertType.CONFIRMATION,
                "Hai bạn sẽ không thể nhắn tin riêng. Nếu đang là bạn bè, quan hệ bạn bè sẽ bị hủy.",
                ButtonType.OK, ButtonType.CANCEL);
        confirmation.setTitle("Chặn người dùng");
        confirmation.setHeaderText("Chặn @" + target.username() + "?");
        confirmation.initOwner(messageList.getScene().getWindow());
        UserDialogs.styleDanger(confirmation);
        if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK
                || closed || activeConversationId != target.conversationId()) return;

        blockingUser = true;
        renderStatus();
        blocks.blockUser(target.peerId()).whenCompleteAsync((ignored, failure) -> {
            blockingUser = false;
            if (closed) return;
            boolean targetOpen = activeConversationId == target.conversationId();
            if (failure != null) {
                renderStatus();
                if (targetOpen) conversationStatus.setText(AuthFailure.message(failure));
                return;
            }

            directRows = directRows.stream().filter(row -> row.peerId() != target.peerId()).toList();
            if (targetOpen) {
                switchConversation(0, null);
                resetSearch();
                updateDirectHeader();
                conversationStatus.setText("Đã chặn @" + target.username() + ".");
            } else {
                renderConversations();
                renderStatus();
            }
            refreshDirectConversations();
        }, Platform::runLater);
    }

    private List<String> reportableMembers() {
        return members.stream().filter(member -> member.userId() != openedUserId)
                .map(GroupService.Member::username).toList();
    }

    private Optional<ChatService.Conversation> findPeer(long conversationId) {
        return directRows.stream()
                .filter(row -> row.conversationId() == conversationId && row.peerId() > 0)
                .findFirst();
    }

    private void navigate(UserRoute route, Node source) {
        if (shellNavigation != null) { shellNavigation.accept(route); return; }
        if (source == null || source.getScene() == null) {
            return;
        }
        try {
            var window = source.getScene().getWindow();
            if (window instanceof Stage stage) {
                UserNavigator.show(stage, route);
            }
        } catch (IOException exception) {
            if (conversationStatus != null) {
                conversationStatus.setText("Không mở được màn hình: " + exception.getMessage());
            }
        }
    }
}
