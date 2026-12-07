package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.service.FriendRequestService;
import com.chatapp.user.service.FriendRequestService.Incoming;
import com.chatapp.user.session.UserSession;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;

public final class FriendRequestsController implements AutoCloseable {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm");

    @FXML private TextField filterField;
    @FXML private TableView<Incoming> requestsTable;
    @FXML private TableColumn<Incoming, String> usernameColumn;
    @FXML private TableColumn<Incoming, String> fullNameColumn;
    @FXML private TableColumn<Incoming, String> dateColumn;
    @FXML private Label statusLabel;
    @FXML private Button acceptButton;
    @FXML private Button rejectButton;

    private final ObservableList<Incoming> source = FXCollections.observableArrayList();
    private FriendRequestService requests;
    private AutoCloseable subscription;
    private long loadVersion;
    private boolean responding;
    private boolean closed;

    @FXML private void initialize() {
        usernameColumn.setCellValueFactory(row -> new ReadOnlyStringWrapper("@" + row.getValue().username()));
        fullNameColumn.setCellValueFactory(row -> new ReadOnlyStringWrapper(row.getValue().fullName()));
        dateColumn.setCellValueFactory(row -> new ReadOnlyStringWrapper(DATE.format(
                row.getValue().createdAt().atZoneSameInstant(ZoneId.systemDefault()))));
        var filtered = new FilteredList<>(source);
        requestsTable.setItems(filtered);
        filterField.textProperty().addListener((observable, previous, value) -> {
            String query = value.strip().toLowerCase(Locale.ROOT);
            filtered.setPredicate(row -> row.username().toLowerCase(Locale.ROOT).contains(query)
                    || row.fullName().toLowerCase(Locale.ROOT).contains(query));
        });
        requestsTable.getSelectionModel().selectedItemProperty().addListener(
                (observable, previous, selected) -> updateButtons());
        updateButtons();
    }

    public void onShow() {
        var transport = UserSession.instance().transport();
        if (transport == null) {
            statusLabel.setText("Phiên đăng nhập không còn hiệu lực.");
            return;
        }
        requests = new FriendRequestService(transport);
        subscription = FriendRequestService.watch(transport, () -> Platform.runLater(this::handleRefresh), () -> {});
    }

    @FXML private void handleRefresh() {
        refresh(null);
    }

    private void refresh(String actionMessage) {
        if (closed || requests == null) return;
        long version = ++loadVersion;
        statusLabel.setText("Đang tải lời mời…");
        requests.listIncoming().whenCompleteAsync((rows, failure) -> {
            if (closed || version != loadVersion) return;
            if (failure == null) source.setAll(rows);
            statusLabel.setText(actionMessage != null ? actionMessage
                    : failure == null ? "" : AuthFailure.message(failure));
        }, Platform::runLater);
    }

    @FXML private void handleAccept() { respond(true); }

    @FXML private void handleReject() { respond(false); }

    private void respond(boolean accept) {
        var selected = requestsTable.getSelectionModel().getSelectedItem();
        if (closed || requests == null || selected == null || responding) return;
        responding = true;
        updateButtons();
        requests.respond(selected.requestId(), accept).whenCompleteAsync((ignored, failure) -> {
            if (closed) return;
            responding = false;
            if (failure == null) source.remove(selected);
            updateButtons();
            refresh(failure == null ? null : AuthFailure.message(failure));
        }, Platform::runLater);
    }

    private void updateButtons() {
        boolean disabled = responding || requestsTable.getSelectionModel().isEmpty();
        acceptButton.setDisable(disabled);
        rejectButton.setDisable(disabled);
    }

    @Override public void close() throws Exception {
        closed = true;
        if (subscription != null) subscription.close();
    }
}
