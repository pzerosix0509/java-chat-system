package com.chatapp.admin.controller;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

import org.kordamp.ikonli.javafx.FontIcon;

import com.chatapp.admin.component.DatePickerStyler;
import com.chatapp.admin.component.SortableTableView;
import com.chatapp.admin.dto.SpamReportRow;
import com.chatapp.admin.dto.SpamReportRow.Status;
import com.chatapp.admin.service.SpamReportService;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

public class SpamReportsController {

    private static final DateTimeFormatter DATE_TIME_FORMAT =
        DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm");

    private SpamReportService reportService;
    private SpamReportService.Filters applied = SpamReportService.Filters.DEFAULT;
    private int generation;

    @FXML
    private TextField keywordField;

    @FXML
    private DatePicker fromDatePicker;

    @FXML
    private DatePicker toDatePicker;

    @FXML
    private ComboBox<String> statusFilter;

    @FXML
    private ComboBox<String> sortFilter;

    @FXML
    private Label filterWarningLabel;

    @FXML
    private SortableTableView<SpamReportRow> reportsTable;

    @FXML
    private TableColumn<SpamReportRow, LocalDateTime> timeColumn;

    @FXML
    private TableColumn<SpamReportRow, SpamReportRow> reporterColumn;

    @FXML
    private TableColumn<SpamReportRow, SpamReportRow> accusedColumn;

    @FXML
    private TableColumn<SpamReportRow, String> reasonColumn;

    @FXML
    private TableColumn<SpamReportRow, Status> statusColumn;

    @FXML
    private TableColumn<SpamReportRow, SpamReportRow> detailColumn;

    private Consumer<SpamReportRow> viewReportHandler = report -> {
    };

    @FXML
    private void initialize() {
        DatePickerStyler.installCalendarIcon(fromDatePicker);
        DatePickerStyler.installCalendarIcon(toDatePicker);
        configureFilters();
        configureTable();
        reportsTable.setPlaceholder(new Label("Chưa tải báo cáo."));
    }

    public void load(SpamReportService service, SpamReportService.Filters filters) {
        reportService = service;
        applied = filters;
        keywordField.setText(filters.keyword());
        fromDatePicker.setValue(filters.from());
        toDatePicker.setValue(filters.to());
        statusFilter.setValue(filters.status().isEmpty() ? "Tất cả" : Status.valueOf(filters.status()).getLabel());
        sortFilter.setValue(switch (filters.sort()) {
            case "OLDEST" -> "Cũ nhất";
            case "USERNAME" -> "Tên đăng nhập người bị báo cáo";
            default -> "Mới nhất";
        });
        refreshReports();
    }

    public SpamReportService.Filters appliedFilters() {
        return applied;
    }

    public void setViewReportHandler(
        Consumer<SpamReportRow> viewReportHandler
    ) {
        this.viewReportHandler = viewReportHandler != null
            ? viewReportHandler
            : report -> {
            };
    }

    @FXML
    private void applyFilters() {
        LocalDate from = fromDatePicker.getValue();
        LocalDate to = toDatePicker.getValue();
        if (from != null && to != null && from.isAfter(to)) {
            filterWarningLabel.setText(
                "Từ ngày không được lớn hơn đến ngày."
            );
            filterWarningLabel.setVisible(true);
            filterWarningLabel.setManaged(true);
            return;
        }
        String status = java.util.Arrays.stream(Status.values())
            .filter(item -> item.getLabel().equals(statusFilter.getValue()))
            .map(Enum::name).findFirst().orElse("");
        String sort = switch (sortFilter.getValue()) {
            case "Cũ nhất" -> "OLDEST";
            case "Tên đăng nhập người bị báo cáo" -> "USERNAME";
            default -> "NEWEST";
        };
        applied = new SpamReportService.Filters(keywordField.getText().strip(), from, to, status, sort);
        refreshReports();
    }

    @FXML
    private void resetFilters() {
        keywordField.clear();
        fromDatePicker.setValue(null);
        toDatePicker.setValue(null);
        statusFilter.getSelectionModel().selectFirst();
        sortFilter.setValue("Mới nhất");
        applied = SpamReportService.Filters.DEFAULT;
        refreshReports();
    }

    private void configureFilters() {
        statusFilter.getItems().setAll(
            "Tất cả",
            Status.OPEN.getLabel(),
            Status.REVIEWED.getLabel(),
            Status.ACTIONED.getLabel(),
            Status.DISMISSED.getLabel()
        );
        sortFilter.getItems().setAll(
            "Mới nhất",
            "Cũ nhất",
            "Tên đăng nhập người bị báo cáo"
        );
        statusFilter.getSelectionModel().selectFirst();
        sortFilter.setValue("Mới nhất");
        hideWarning();
    }

    private void configureTable() {
        timeColumn.setCellValueFactory(
            data -> new ReadOnlyObjectWrapper<>(data.getValue().getCreatedAt())
        );
        timeColumn.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(LocalDateTime time, boolean empty) {
                super.updateItem(time, empty);
                setText(empty || time == null
                    ? null
                    : time.format(DATE_TIME_FORMAT));
            }
        });

        reporterColumn.setCellValueFactory(
            data -> new ReadOnlyObjectWrapper<>(data.getValue())
        );
        reporterColumn.setCellFactory(column -> createUserCell(true));
        accusedColumn.setCellValueFactory(
            data -> new ReadOnlyObjectWrapper<>(data.getValue())
        );
        accusedColumn.setCellFactory(column -> createUserCell(false));

        reasonColumn.setCellValueFactory(data ->
            new ReadOnlyStringWrapper(data.getValue().getReasonSummary())
        );
        statusColumn.setCellValueFactory(data ->
            new ReadOnlyObjectWrapper<>(data.getValue().getStatus())
        );
        statusColumn.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(Status status, boolean empty) {
                super.updateItem(status, empty);
                if (empty || status == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Label badge = new Label(status.getLabel());
                badge.getStyleClass().addAll(
                    "spam-status-badge",
                    status.style()
                );
                setGraphic(badge);
            }
        });
        detailColumn.setCellValueFactory(
            data -> new ReadOnlyObjectWrapper<>(data.getValue())
        );
        detailColumn.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(SpamReportRow report, boolean empty) {
                super.updateItem(report, empty);
                if (empty || report == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Button button = new Button("Xem chi tiết");
                button.setGraphic(new FontIcon("fas-eye"));
                button.getStyleClass().addAll(
                    "table-action-button",
                    "user-list-action-detail"
                );
                button.setOnAction(
                    event -> viewReportHandler.accept(report)
                );
                setGraphic(button);
            }
        });
    }

    private TableCell<SpamReportRow, SpamReportRow> createUserCell(
        boolean reporter
    ) {
        return new TableCell<>() {
            @Override
            protected void updateItem(SpamReportRow report, boolean empty) {
                super.updateItem(report, empty);
                if (empty || report == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                var user = reporter
                    ? report.getReporter()
                    : report.getAccused();
                Label avatar = new Label(user.getInitials());
                avatar.getStyleClass().add("table-user-avatar");
                Label name = new Label(user.getFullName());
                name.getStyleClass().add("table-user-name");
                Label username = new Label("@" + user.getUsername());
                username.getStyleClass().add("table-user-username");
                HBox content = new HBox(
                    8,
                    avatar,
                    new VBox(2, name, username)
                );
                content.setAlignment(Pos.CENTER_LEFT);
                setGraphic(content);
            }
        };
    }

    @FXML
    private void refreshReports() {
        if (reportService == null) return;
        int version = ++generation;
        var filters = applied;
        hideWarning();
        reportsTable.getItems().clear();
        reportsTable.setPlaceholder(new Label("Đang tải báo cáo…"));
        reportService.list(filters).whenCompleteAsync((reports, error) -> {
            if (version != generation) return;
            if (error != null) {
                filterWarningLabel.setText(SpamReportService.errorMessage(error));
                filterWarningLabel.setVisible(true);
                filterWarningLabel.setManaged(true);
                reportsTable.setPlaceholder(new Label("Không tải được báo cáo."));
                return;
            }
            reportsTable.getSortOrder().clear();
            reportsTable.setItems(FXCollections.observableArrayList(reports));
            reportsTable.setPlaceholder(new Label(filters.keyword().isEmpty() && filters.from() == null
                && filters.to() == null && filters.status().isEmpty()
                ? "Chưa có báo cáo spam." : "Không có báo cáo phù hợp bộ lọc."));
        }, Platform::runLater);
    }

    private void hideWarning() {
        filterWarningLabel.setText("");
        filterWarningLabel.setVisible(false);
        filterWarningLabel.setManaged(false);
    }
}
