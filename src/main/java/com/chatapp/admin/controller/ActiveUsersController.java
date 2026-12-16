package com.chatapp.admin.controller;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javafx.application.Platform;

import com.chatapp.admin.component.SortableTableView;
import com.chatapp.admin.dto.ActivityStatRow;
import com.chatapp.admin.dto.UserRow;
import com.chatapp.admin.service.StatisticsService;

import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

public class ActiveUsersController {

    private static final String DEFAULT = "Mặc định";
    private static final String NAME = "Họ tên";
    private static final String CREATED = "Ngày tạo";
    private static final String ASC = "Tăng dần";
    private static final String DESC = "Giảm dần";
    private static final String EQUAL = "Bằng";
    private static final String LESS_THAN = "Nhỏ hơn";
    private static final String GREATER_THAN = "Lớn hơn";
    private static final DateTimeFormatter DATE_TIME_FORMAT =
        DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm");

    @FXML private TextField keywordField;
    @FXML private DatePicker fromDatePicker;
    @FXML private DatePicker toDatePicker;
    @FXML private ComboBox<String> sortFilter;
    @FXML private ComboBox<String> directionFilter;
    @FXML private ComboBox<String> comparisonFilter;
    @FXML private TextField metricValueField;
    @FXML private Label filterWarningLabel;
    @FXML private Label resultCountLabel;
    @FXML private SortableTableView<ActivityStatRow> activeUsersTable;
    @FXML private TableColumn<ActivityStatRow, UserRow> userColumn;
    @FXML private TableColumn<ActivityStatRow, Long> opensColumn;
    @FXML private TableColumn<ActivityStatRow, Long> peopleColumn;
    @FXML private TableColumn<ActivityStatRow, Long> groupsColumn;
    @FXML private TableColumn<ActivityStatRow, Long> activityColumn;
    @FXML private TableColumn<ActivityStatRow, LocalDateTime> createdColumn;
    @FXML private TableColumn<ActivityStatRow, LocalDateTime> lastActivityColumn;

    private StatisticsService service;
    private long loadSequence;

    @FXML
    private void initialize() {
        sortFilter.setItems(FXCollections.observableArrayList(NAME, CREATED));
        directionFilter.setItems(FXCollections.observableArrayList(ASC, DESC));
        comparisonFilter.setItems(FXCollections.observableArrayList(EQUAL, LESS_THAN, GREATER_THAN));
        sortFilter.setPromptText(DEFAULT);
        directionFilter.setPromptText(DEFAULT);
        comparisonFilter.setValue(GREATER_THAN);
        configureColumns();
        activeUsersTable.getColumns().forEach(column -> column.setSortable(false));
        showRows(List.of(), "Chưa tải dữ liệu.");
    }

    public void load(StatisticsService service) {
        this.service = service;
        applyFilters();
    }

    private void configureColumns() {
        userColumn.setCellValueFactory(cell ->
            new ReadOnlyObjectWrapper<>(cell.getValue().user())
        );
        userColumn.setCellFactory(column -> createUserCell());
        opensColumn.setCellValueFactory(cell ->
            new ReadOnlyObjectWrapper<>(cell.getValue().appOpenCount())
        );
        peopleColumn.setCellValueFactory(cell ->
            new ReadOnlyObjectWrapper<>(cell.getValue().peopleChattedCount())
        );
        groupsColumn.setCellValueFactory(cell ->
            new ReadOnlyObjectWrapper<>(cell.getValue().groupsChattedCount())
        );
        opensColumn.setCellFactory(column -> metricCell());
        peopleColumn.setCellFactory(column -> metricCell());
        groupsColumn.setCellFactory(column -> metricCell());
        lastActivityColumn.setCellValueFactory(cell ->
            new ReadOnlyObjectWrapper<>(cell.getValue().lastActivityAt())
        );
        activityColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().activityCount()));
        activityColumn.setCellFactory(column -> metricCell());
        createdColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().user().getCreatedAt()));
        createdColumn.setCellFactory(column -> dateCell());
        lastActivityColumn.setCellFactory(column -> dateCell());
    }

    private TableCell<ActivityStatRow, LocalDateTime> dateCell() {
        return new TableCell<>() {
            @Override
            protected void updateItem(LocalDateTime value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty || value == null ? null : DATE_TIME_FORMAT.format(value));
            }
        };
    }

    @FXML
    private void applyFilters() {
        if (service == null) return;
        long sequence = ++loadSequence;
        LocalDate from = fromDatePicker.getValue();
        LocalDate to = toDatePicker.getValue();
        if (from != null && to != null && from.isAfter(to)) {
            showRows(List.of(), "Khoảng thời gian không hợp lệ.");
            showWarning("Ngày bắt đầu không được sau ngày kết thúc.");
            return;
        }
        Long count;
        try {
            String input = metricValueField.getText().strip();
            count = input.isEmpty() ? null : Long.valueOf(input);
            if (count != null && count < 0) throw new NumberFormatException();
        } catch (NumberFormatException exception) {
            showRows(List.of(), "Bộ lọc không hợp lệ.");
            showWarning("Tổng hoạt động phải là số nguyên không âm.");
            return;
        }

        String comparison = switch (comparisonFilter.getValue()) {
            case EQUAL -> "EQ";
            case LESS_THAN -> "LT";
            default -> "GT";
        };
        String sortBy = NAME.equals(sortFilter.getValue()) ? "NAME" : "CREATED";
        String direction = ASC.equals(directionFilter.getValue())
            || (directionFilter.getValue() == null && "NAME".equals(sortBy)) ? "ASC" : "DESC";
        hideWarning();
        showRows(List.of(), "Đang tải thống kê…");
        service.activity(keywordField.getText(), from, to, comparison, count, sortBy, direction)
            .whenComplete((rows, error) -> Platform.runLater(() -> {
                if (sequence != loadSequence || activeUsersTable.getScene() == null) return;
                if (error != null) {
                    showRows(List.of(), "Tải thất bại.");
                    showWarning(StatisticsService.errorMessage(error));
                    return;
                }
                showRows(rows, rows.isEmpty() ? "Không có người dùng phù hợp."
                    : "Hiển thị " + rows.size() + " người dùng có hoạt động");
            }));
    }

    @FXML
    private void resetFilters() {
        keywordField.clear();
        fromDatePicker.setValue(null);
        toDatePicker.setValue(null);
        sortFilter.setValue(null);
        directionFilter.setValue(null);
        comparisonFilter.setValue(GREATER_THAN);
        metricValueField.clear();
        applyFilters();
    }

    private void showRows(List<ActivityStatRow> rows, String message) {
        activeUsersTable.setItems(FXCollections.observableArrayList(rows));
        activeUsersTable.setPlaceholder(new Label(message));
        resultCountLabel.setText(message);
    }

    private TableCell<ActivityStatRow, UserRow> createUserCell() {
        return new TableCell<>() {
            @Override
            protected void updateItem(UserRow user, boolean empty) {
                super.updateItem(user, empty);
                if (empty || user == null) {
                    setGraphic(null);
                    return;
                }
                Label avatar = new Label(user.getInitials());
                avatar.getStyleClass().add("table-user-avatar");
                Label name = new Label(user.getFullName());
                name.getStyleClass().add("table-user-name");
                Label username = new Label("@" + user.getUsername());
                username.getStyleClass().add("table-user-username");
                HBox content = new HBox(
                    9, avatar, new VBox(2, name, username)
                );
                content.setAlignment(Pos.CENTER_LEFT);
                setText(null);
                setGraphic(content);
            }
        };
    }

    private TableCell<ActivityStatRow, Long> metricCell() {
        return new TableCell<>() {
            @Override
            protected void updateItem(Long value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty || value == null ? null : value.toString());
                setAlignment(Pos.CENTER_LEFT);
                getStyleClass().remove("stat-number-cell");
                if (!empty && value != null) {
                    getStyleClass().add("stat-number-cell");
                }
            }
        };
    }

    private void showWarning(String message) {
        filterWarningLabel.setText(message);
        filterWarningLabel.setManaged(true);
        filterWarningLabel.setVisible(true);
    }

    private void hideWarning() {
        filterWarningLabel.setManaged(false);
        filterWarningLabel.setVisible(false);
    }
}
