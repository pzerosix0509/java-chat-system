package com.chatapp.user.controller;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.auth.AuthResult;
import com.chatapp.user.service.SearchService;
import com.chatapp.user.service.BlockService;
import com.chatapp.user.session.UserSession;
import com.chatapp.user.UserApp;
import java.util.concurrent.CompletionException;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Alert;

/** JavaFX screen for searching users through the authenticated session. */
public class SearchUsersController {
    private static final int PAGE_SIZE = 27;

    @FXML private TextField searchField;
    @FXML private Button searchButton;
    @FXML private Button clearButton;
    @FXML private Button previousPageButton;
    @FXML private Button nextPageButton;
    @FXML private Button blockButton;
    @FXML private Label statusLabel;
    @FXML private Label pageLabel;
    @FXML private TableView<SearchService.UserResult> usersTable;
    @FXML private TableColumn<SearchService.UserResult, String> usernameColumn;
    @FXML private TableColumn<SearchService.UserResult, String> fullNameColumn;

    private final UserSession session = UserSession.instance();
    private SearchService search;
    private BlockService blocks;
    private String keyword = "";
    private int page;
    private long requestVersion;
    private boolean hasNext;

    @FXML
    private void initialize() {
        usernameColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper("@" + cell.getValue().username()));
        fullNameColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().fullName()));
        previousPageButton.setDisable(true);
        nextPageButton.setDisable(true);
        blockButton.setDisable(true);
        pageLabel.setText("");
        usersTable.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) ->
                blockButton.setDisable(newValue == null));
    }

    /** Called by MainLayoutController after this route is loaded. */
    public void onShow() {
        HeartbeatTask transport = session.transport();
        if (transport == null) {
            search = null;
            statusLabel.setText("Phiên đăng nhập không còn hiệu lực.");
            return;
        }
        search = new SearchService(transport);
        blocks = UserApp.instance() == null
                ? new BlockService(transport)
                : UserApp.instance().blockService();
        statusLabel.setText("");
        searchField.requestFocus();
    }

    @FXML
    private void handleSearch() {
        String value = searchField.getText() == null ? "" : searchField.getText().strip();
        if (value.isEmpty()) {
            statusLabel.setText("Vui lòng nhập tên đăng nhập hoặc họ tên.");
            return;
        }
        keyword = value;
        page = 0;
        requestPage();
    }

    @FXML
    private void handleClear() {
        requestVersion++;
        keyword = "";
        page = 0;
        searchField.clear();
        usersTable.setItems(FXCollections.observableArrayList());
        statusLabel.setText("");
        pageLabel.setText("");
        previousPageButton.setDisable(true);
        nextPageButton.setDisable(true);
    }

    @FXML
    private void handlePreviousPage() {
        if (page > 0 && search != null) {
            page--;
            requestPage();
        }
    }

    @FXML
    private void handleNextPage() {
        if (hasNext && search != null) {
            page++;
            requestPage();
        }
    }

    @FXML
    private void handleBlock() {
        SearchService.UserResult selected = usersTable.getSelectionModel().getSelectedItem();
        if (selected == null || blocks == null) return;

        Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
        confirmation.setTitle("Block người dùng");
        confirmation.setHeaderText("Block @" + selected.username() + "?");
        confirmation.setContentText("Người dùng này sẽ không còn xuất hiện trong kết quả tìm kiếm của bạn.");
        confirmation.showAndWait().filter(button -> button == javafx.scene.control.ButtonType.OK).ifPresent(button -> {
            blockButton.setDisable(true);
            statusLabel.setText("Đang block…");
            blocks.blockUser(selected.userId()).whenCompleteAsync((ignored, failure) -> {
                if (failure != null) {
                    blockButton.setDisable(false);
                    statusLabel.setText(AuthFailure.message(failure));
                    return;
                }
                requestPage();
            }, Platform::runLater);
        });
    }

    private void requestPage() {
        if (search == null) {
            onShow();
            if (search == null) return;
        }

        long version = ++requestVersion;
        setLoading(true);
        search.searchUsers(keyword, page, PAGE_SIZE).whenCompleteAsync((result, failure) -> {
            if (version != requestVersion) return;
            setLoading(false);
            if (failure != null) {
                Throwable cause = unwrap(failure);
                if (cause instanceof AuthFailure authFailure
                        && "INVALID_SESSION".equals(authFailure.code())) {
                    session.clear();
                    return;
                }
                statusLabel.setText(AuthFailure.message(failure));
                return;
            }

            usersTable.setItems(FXCollections.observableArrayList(result.users()));
            blockButton.setDisable(usersTable.getSelectionModel().getSelectedItem() == null);
            hasNext = result.hasNext();
            pageLabel.setText("Trang " + (result.page() + 1)
                    + " · " + result.users().size() + "/" + result.total());
            statusLabel.setText(result.users().isEmpty() ? "Không tìm thấy người dùng." : "");
            previousPageButton.setDisable(result.page() == 0);
            nextPageButton.setDisable(!result.hasNext());
        }, Platform::runLater);
    }

    private void setLoading(boolean loading) {
        searchButton.setDisable(loading);
        clearButton.setDisable(loading);
        previousPageButton.setDisable(loading || page == 0);
        nextPageButton.setDisable(loading || !hasNext);
        statusLabel.setText(loading ? "Đang tìm kiếm…" : statusLabel.getText());
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
