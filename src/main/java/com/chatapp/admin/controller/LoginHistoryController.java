package com.chatapp.admin.controller;

import com.chatapp.admin.service.UserManagementService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import com.chatapp.admin.component.DatePickerStyler;
import com.chatapp.admin.component.SortableTableView;

import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TextField;

public class LoginHistoryController {

    private static final DateTimeFormatter DATE_TIME_FORMAT =
        DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm:ss");

    @FXML private javafx.scene.control.Button previous, next;
    private static final int PAGE_SIZE = com.chatapp.common.network.DomainRequest.ADMIN_PAGE_SIZE;
    private int offset, revision;
    private boolean ascending;
    @FXML private void reverseTime(){ ascending=!ascending; applyFilters(); }
    @FXML private void previousPage(){ offset=Math.max(0,offset-PAGE_SIZE); load(); }
    @FXML private void nextPage(){ offset+=PAGE_SIZE; load(); }

    @FXML
    private TextField keywordField;

    @FXML
    private DatePicker fromDatePicker;

    @FXML
    private DatePicker toDatePicker;

    @FXML
    private Label filterWarningLabel;

    @FXML
    private SortableTableView<LoginHistoryRow> loginHistoryTable;

    @FXML
    private TableColumn<LoginHistoryRow, LocalDateTime> timeColumn;

    @FXML
    private TableColumn<LoginHistoryRow, String> usernameColumn;

    @FXML
    private TableColumn<LoginHistoryRow, String> fullNameColumn;

    @FXML
    private TableColumn<LoginHistoryRow, String> deviceColumn;

    @FXML
    private TableColumn<LoginHistoryRow, String> ipColumn;

    @FXML
    private TableColumn<LoginHistoryRow, String> resultColumn;

    @FXML
    private Label resultCountLabel;

    @FXML
    private void initialize() {
        configureTable();
        DatePickerStyler.installCalendarIcon(fromDatePicker);
        DatePickerStyler.installCalendarIcon(toDatePicker);
        fromDatePicker.setValue(null);
        toDatePicker.setValue(null);
        hideWarning();
        previous.setDisable(true);
        next.setDisable(true);
        if (UserManagementService.getInstance().isConnected()) applyFilters();
    }

    @FXML
    private void applyFilters() { offset=0; load(); }

    private void load() {
        LocalDate fromDate = fromDatePicker.getValue();
        LocalDate toDate = toDatePicker.getValue();

        if (fromDate != null
            && toDate != null
            && fromDate.isAfter(toDate)) {
            filterWarningLabel.setText(
                "Từ ngày không được lớn hơn đến ngày."
            );
            filterWarningLabel.setVisible(true);
            filterWarningLabel.setManaged(true);
            return;
        }

        hideWarning();
        String keyword = keywordField.getText()
            .trim()
            .toLowerCase(Locale.ROOT);

        int version=++revision;
        var zone=java.time.ZoneId.systemDefault();
        var p=com.chatapp.common.network.Protocol.object().put("offset",offset).put("ascending",ascending).put("keyword",keyword);
        if(fromDate!=null) p.put("from",fromDate.atStartOfDay(zone).toInstant().toString());
        if(toDate!=null) p.put("to",toDate.plusDays(1).atStartOfDay(zone).toInstant().toString());
        previous.setDisable(offset==0);
        next.setDisable(true);
        UserManagementService.getInstance().request("LOGIN_HISTORY",p,result->{
            if(version!=revision) return;
            var items=result.path("items");
            long total=items.path(0).path("total").asLong();
            loginHistoryTable.getItems().clear();
            items.forEach(n->loginHistoryTable.getItems().add(new LoginHistoryRow(
                UserManagementService.time(n.path("occurred_at")),n.path("username_snapshot").asText(),
                n.path("full_name_snapshot").asText(),n.path("user_agent").asText("—"),
                n.path("ip_address").asText("—"),UserManagementService.label(n))));
            next.setDisable(offset+items.size()>=total);
            resultCountLabel.setText("Trang "+(offset/PAGE_SIZE+1)+" · "+total+" lượt · "+(ascending?"Cũ nhất trước":"Mới nhất trước"));
        });
    }

    @FXML
    private void resetFilters() {
        ascending=false;
        keywordField.clear();
        fromDatePicker.setValue(null);
        toDatePicker.setValue(null);
        applyFilters();
    }

    private void configureTable() {
        timeColumn.setCellValueFactory(
            data -> new ReadOnlyObjectWrapper<>(data.getValue().time())
        );
        timeColumn.setCellFactory(column ->
            new TableCell<>() {
                @Override
                protected void updateItem(
                    LocalDateTime time,
                    boolean empty
                ) {
                    super.updateItem(time, empty);
                    setText(empty || time == null
                        ? null
                        : time.format(DATE_TIME_FORMAT));
                }
            }
        );
        usernameColumn.setCellValueFactory(
            data -> new ReadOnlyStringWrapper(
                "@" + data.getValue().username()
            )
        );
        fullNameColumn.setCellValueFactory(
            data -> new ReadOnlyStringWrapper(
                data.getValue().fullName()
            )
        );
        deviceColumn.setCellValueFactory(
            data -> new ReadOnlyStringWrapper(
                data.getValue().device()
            )
        );
        ipColumn.setCellValueFactory(
            data -> new ReadOnlyStringWrapper(
                data.getValue().ipAddress()
            )
        );
        resultColumn.setCellValueFactory(
            data -> new ReadOnlyStringWrapper(
                data.getValue().result()
            )
        );
        resultColumn.setCellFactory(column ->
            new TableCell<>() {
                @Override
                protected void updateItem(
                    String result,
                    boolean empty
                ) {
                    super.updateItem(result, empty);
                    if (empty || result == null) {
                        setGraphic(null);
                        return;
                    }
                    Label badge = new Label(result);
                    badge.getStyleClass().addAll(
                        "table-status-badge",
                        "Thành công".equals(result)
                            ? "table-status-active"
                            : "table-status-locked"
                    );
                    setGraphic(badge);
                }
            }
        );
    }

    private boolean matchesKeyword(
        LoginHistoryRow row,
        String keyword
    ) {
        return keyword.isEmpty()
            || row.username().toLowerCase(Locale.ROOT)
                .contains(keyword)
            || row.fullName().toLowerCase(Locale.ROOT)
                .contains(keyword);
    }

    private boolean matchesDate(
        LoginHistoryRow row,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        LocalDate date = row.time().toLocalDate();
        boolean afterFrom = fromDate == null
            || !date.isBefore(fromDate);
        boolean beforeTo = toDate == null
            || !date.isAfter(toDate);
        return afterFrom && beforeTo;
    }

    private void hideWarning() {
        filterWarningLabel.setText("");
        filterWarningLabel.setVisible(false);
        filterWarningLabel.setManaged(false);
    }

    private record LoginHistoryRow(
        LocalDateTime time,
        String username,
        String fullName,
        String device,
        String ipAddress,
        String result
    ) {
    }
}
